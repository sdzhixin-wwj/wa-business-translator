package com.wabiz.translator.license

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.provider.Settings
import com.wabiz.translator.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

enum class LicenseStatus {
    UNACTIVATED,
    ACTIVE,
    KICKED,
    EXPIRED,
    DISABLED
}

data class LicenseState(
    val status: LicenseStatus = LicenseStatus.UNACTIVATED,
    val serverUrl: String = "",
    val licenseKey: String = "",
    val sessionToken: String = "",
    val expiresAt: Long? = null,
    val note: String = "",
    val statusMessage: String = "",
    val lastVerifiedAt: Long = 0L
) {
    val isUsable: Boolean
        get() {
            if (status != LicenseStatus.ACTIVE || licenseKey.isBlank() || sessionToken.isBlank()) {
                return false
            }
            if (expiresAt != null && expiresAt <= System.currentTimeMillis()) {
                return false
            }
            return true
        }

    fun maskedKey(): String {
        if (licenseKey.length <= 8) return licenseKey
        return "${licenseKey.take(5)}****-****-${licenseKey.takeLast(4)}"
    }
}

/**
 * Manages license activation, single-device session token storage, and periodic online heartbeats
 * against the Cloudflare Workers + D1 license server.
 */
class LicenseManager(context: Context) {

    private val appContext = context.applicationContext
    private val prefs: SharedPreferences =
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val client = OkHttpClient.Builder()
        .callTimeout(25, TimeUnit.SECONDS)
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(12, TimeUnit.SECONDS)
        .build()

    private val _state = MutableStateFlow(loadPersistedState())
    val state: StateFlow<LicenseState> = _state.asStateFlow()

    val current: LicenseState
        get() = _state.value

    val isUsableNow: Boolean
        get() {
            val s = _state.value
            if (s.status == LicenseStatus.ACTIVE && s.expiresAt != null && s.expiresAt <= System.currentTimeMillis()) {
                markRevoked(LicenseStatus.EXPIRED, "授权密钥已到期，请联系管理员续期")
                return false
            }
            return s.isUsable
        }

    val isServerUrlLocked: Boolean
        get() = DEFAULT_SERVER_URL.isNotBlank()

    @Volatile
    private var consecutiveNetworkFailures = 0

    @Volatile
    private var lastHeartbeatAttemptMs = 0L

    private fun loadPersistedState(): LicenseState {
        val savedServer = prefs.getString(KEY_SERVER_URL, "").orEmpty()
        val effectiveServer = DEFAULT_SERVER_URL.ifBlank { savedServer }
        val key = prefs.getString(KEY_LICENSE_KEY, "").orEmpty()
        val token = prefs.getString(KEY_SESSION_TOKEN, "").orEmpty()
        val expRaw = prefs.getLong(KEY_EXPIRES_AT, -1L)
        val expiresAt = if (expRaw > 0L) expRaw else null
        val note = prefs.getString(KEY_NOTE, "").orEmpty()
        val savedStatus = prefs.getString(KEY_STATUS, LicenseStatus.UNACTIVATED.name)
            ?: LicenseStatus.UNACTIVATED.name
        val statusMsg = prefs.getString(KEY_STATUS_MSG, "").orEmpty()
        val lastVerified = prefs.getLong(KEY_LAST_VERIFIED, 0L)

        var parsedStatus = runCatching { LicenseStatus.valueOf(savedStatus) }
            .getOrDefault(LicenseStatus.UNACTIVATED)

        if (parsedStatus == LicenseStatus.ACTIVE && (key.isBlank() || token.isBlank())) {
            parsedStatus = LicenseStatus.UNACTIVATED
        }
        if (parsedStatus == LicenseStatus.ACTIVE && expiresAt != null && expiresAt <= System.currentTimeMillis()) {
            parsedStatus = LicenseStatus.EXPIRED
        }

        return LicenseState(
            status = parsedStatus,
            serverUrl = effectiveServer,
            licenseKey = key,
            sessionToken = token,
            expiresAt = expiresAt,
            note = note,
            statusMessage = statusMsg,
            lastVerifiedAt = lastVerified
        )
    }

    private fun persistState(newState: LicenseState) {
        _state.value = newState
        prefs.edit()
            .putString(KEY_SERVER_URL, newState.serverUrl)
            .putString(KEY_LICENSE_KEY, newState.licenseKey)
            .putString(KEY_SESSION_TOKEN, newState.sessionToken)
            .putLong(KEY_EXPIRES_AT, newState.expiresAt ?: -1L)
            .putString(KEY_NOTE, newState.note)
            .putString(KEY_STATUS, newState.status.name)
            .putString(KEY_STATUS_MSG, newState.statusMessage)
            .putLong(KEY_LAST_VERIFIED, newState.lastVerifiedAt)
            .apply()
    }

    private val requests = Mutex()

    private suspend fun <T> serialized(block: () -> T): T =
        withContext(Dispatchers.IO) { requests.withLock { block() } }

    suspend fun activate(
        rawServerUrl: String,
        rawLicenseKey: String
    ): Result<LicenseState> = serialized {
        runCatching {
            val serverUrl = normalizeServerUrl(DEFAULT_SERVER_URL.ifBlank { rawServerUrl })
            if (serverUrl.isBlank()) {
                throw IllegalArgumentException("请先填写授权服务器地址 (Worker URL)")
            }
            val licenseKey = rawLicenseKey.trim().uppercase()
            if (licenseKey.isBlank()) {
                throw IllegalArgumentException("请输入管理员发放的授权密钥")
            }

            val payload = JSONObject().apply {
                put("licenseKey", licenseKey)
                put("deviceId", getDeviceId())
                put("deviceModel", getDeviceModel())
                put("appVersion", BuildConfig.VERSION_NAME)
            }

            val responseJson = postJson("$serverUrl/api/client/activate", payload)
            val ok = responseJson.optBoolean("ok", false)
            if (!ok) {
                val msg = responseJson.optString("message").ifBlank { "激活失败，请检查密钥" }
                throw IOException(msg)
            }

            val sessionToken = responseJson.optString("sessionToken").trim()
            if (sessionToken.isBlank()) {
                throw IOException("服务器未返回会话凭证")
            }

            val expiresAt = if (responseJson.isNull("expiresAt")) {
                null
            } else {
                responseJson.optLong("expiresAt", -1L).takeIf { it > 0L }
            }
            val note = responseJson.optString("note", "")
            val kickedPrev = responseJson.optBoolean("kickedPreviousDevice", false)

            consecutiveNetworkFailures = 0
            val activeState = LicenseState(
                status = LicenseStatus.ACTIVE,
                serverUrl = serverUrl,
                licenseKey = licenseKey,
                sessionToken = sessionToken,
                expiresAt = expiresAt,
                note = note,
                statusMessage = if (kickedPrev) "激活成功（已将原登录设备自动下线）" else "授权激活成功",
                lastVerifiedAt = System.currentTimeMillis()
            )
            persistState(activeState)
            activeState
        }
    }

    /**
     * Verifies this device still holds the active single-device session for its license key.
     * Returns true if still valid, false if kicked/expired/disabled/unactivated.
     */
    suspend fun verifyHeartbeat(force: Boolean = false): Boolean = serialized {
        val cur = _state.value
        if (cur.status != LicenseStatus.ACTIVE || cur.licenseKey.isBlank() || cur.sessionToken.isBlank()) {
            return@serialized false
        }

        val now = System.currentTimeMillis()
        if (cur.expiresAt != null && cur.expiresAt <= now) {
            markRevoked(LicenseStatus.EXPIRED, "授权密钥已到期，请联系管理员续期")
            return@serialized false
        }

        val elapsed = android.os.SystemClock.elapsedRealtime()
        if (!force && lastHeartbeatAttemptMs != 0L && elapsed - lastHeartbeatAttemptMs < MIN_HEARTBEAT_INTERVAL_MS) {
            return@serialized true
        }
        lastHeartbeatAttemptMs = elapsed

        val serverUrl = normalizeServerUrl(DEFAULT_SERVER_URL.ifBlank { cur.serverUrl })
        if (serverUrl.isBlank()) return@serialized false

        val payload = JSONObject().apply {
            put("licenseKey", cur.licenseKey)
            put("sessionToken", cur.sessionToken)
            put("deviceId", getDeviceId())
            put("deviceModel", getDeviceModel())
        }

        try {
            val responseJson = postJson("$serverUrl/api/client/heartbeat", payload)
            val ok = responseJson.optBoolean("ok", false)
            if (ok) {
                consecutiveNetworkFailures = 0
                val expiresAt = if (responseJson.isNull("expiresAt")) {
                    null
                } else {
                    responseJson.optLong("expiresAt", -1L).takeIf { it > 0L }
                }
                val note = responseJson.optString("note", cur.note)
                persistState(
                    cur.copy(
                        expiresAt = expiresAt,
                        note = note,
                        statusMessage = "在线授权正常",
                        lastVerifiedAt = System.currentTimeMillis()
                    )
                )
                return@serialized true
            }

            val code = responseJson.optString("code", "").uppercase()
            val message = responseJson.optString("message").ifBlank { "授权验证未通过，请重新激活" }
            val nextStatus = when (code) {
                "KICKED" -> LicenseStatus.KICKED
                "EXPIRED" -> LicenseStatus.EXPIRED
                "DISABLED" -> LicenseStatus.DISABLED
                else -> LicenseStatus.UNACTIVATED
            }
            markRevoked(nextStatus, message)
            return@serialized false
        } catch (_: Exception) {
            // Grace period for brief network drops (e.g. elevator / Wi-Fi switching),
            // but block permanent offline bypass after 3 consecutive failed heartbeats.
            consecutiveNetworkFailures++
            if (consecutiveNetworkFailures >= MAX_NETWORK_FAILURES) {
                markRevoked(
                    LicenseStatus.UNACTIVATED,
                    "长时间无法连接授权服务器，请检查网络/代理后重新验证"
                )
                return@serialized false
            }
            return@serialized true
        }
    }

    suspend fun logout() = serialized {
        val cur = _state.value
        val serverUrl = normalizeServerUrl(DEFAULT_SERVER_URL.ifBlank { cur.serverUrl })
        consecutiveNetworkFailures = 0
        persistState(
            LicenseState(
                status = LicenseStatus.UNACTIVATED,
                serverUrl = serverUrl,
                licenseKey = cur.licenseKey,
                sessionToken = "",
                expiresAt = null,
                note = "",
                statusMessage = "已退出本机授权",
                lastVerifiedAt = 0L
            )
        )
        if (serverUrl.isNotBlank() && cur.licenseKey.isNotBlank() && cur.sessionToken.isNotBlank()) {
            runCatching {
                val payload = JSONObject().apply {
                    put("licenseKey", cur.licenseKey)
                    put("sessionToken", cur.sessionToken)
                }
                postJson("$serverUrl/api/client/logout", payload)
            }
        }
    }

    private fun markRevoked(newStatus: LicenseStatus, message: String) {
        val cur = _state.value
        persistState(
            cur.copy(
                status = newStatus,
                sessionToken = "",
                statusMessage = message
            )
        )
    }

    private fun postJson(url: String, payload: JSONObject): JSONObject {
        val req = Request.Builder()
            .url(url)
            .header("Content-Type", "application/json")
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()

        client.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (resp.code >= 500 || resp.code == 429 || resp.code == 408) {
                throw IOException("授权服务暂时不可用 (HTTP ${resp.code})")
            }
            val data = runCatching { JSONObject(raw) }.getOrNull()
            if (data == null || !data.has("ok") || (!resp.isSuccessful && data.optBoolean("ok"))) {
                throw IOException("授权服务器返回异常 (HTTP ${resp.code})")
            }
            return data
        }
    }

    private fun normalizeServerUrl(raw: String): String {
        val trimmed = raw.trim().trimEnd('/')
        if (trimmed.isEmpty()) return ""
        return if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            trimmed
        } else {
            "https://$trimmed"
        }
    }

    @SuppressLint("HardwareIds")
    private fun getDeviceId(): String {
        val androidId = Settings.Secure.getString(
            appContext.contentResolver,
            Settings.Secure.ANDROID_ID
        ).orEmpty()
        val raw = "wabiz_dev_${androidId}_${Build.BRAND}_${Build.MODEL}"
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }.take(32)
    }

    private fun getDeviceModel(): String {
        val manufacturer = Build.MANUFACTURER.orEmpty().trim()
        val model = Build.MODEL.orEmpty().trim()
        return if (model.startsWith(manufacturer, ignoreCase = true)) {
            model
        } else {
            "$manufacturer $model".trim()
        }.ifBlank { "Android" }
    }

    companion object {
        /**
         * Once you deploy `license-server` to Cloudflare Workers, you can paste your
         * `https://wabiz-license-server.xxx.workers.dev` URL here so end-users only enter
         * their License Key without ever seeing a server URL field.
         */
        const val DEFAULT_SERVER_URL = "https://wabiz-license-server.sdzhixin.workers.dev"

        private const val PREFS_NAME = "wa_biz_license_prefs"
        private const val KEY_SERVER_URL = "server_url"
        private const val KEY_LICENSE_KEY = "license_key"
        private const val KEY_SESSION_TOKEN = "session_token"
        private const val KEY_EXPIRES_AT = "expires_at"
        private const val KEY_NOTE = "note"
        private const val KEY_STATUS = "status"
        private const val KEY_STATUS_MSG = "status_msg"
        private const val KEY_LAST_VERIFIED = "last_verified_at"

        private const val MIN_HEARTBEAT_INTERVAL_MS = 45_000L
        private const val MAX_NETWORK_FAILURES = 3

        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
