package com.wabiz.translator.call

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale
import java.util.UUID

/**
 * Plays translated foreign replies aloud over the phone speaker using Android TextToSpeech.
 * - Handles Android 11+ TTS engine discovery and automatic fallback across installed engines
 * - Queues pending speech if tapped during engine warm-up and speaks automatically once ready
 * - Gracefully supports Chinese ROM bilingual engines (HyperOS / ColorOS / OriginOS / HarmonyOS)
 * - Notifies recorder so VAD pauses during playback and never creates an echo loop
 */
class CallTtsPlayer(
    context: Context,
    private val onSpeakingStateChanged: (Boolean) -> Unit
) {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())

    private var tts: TextToSpeech? = null
    private var attempt = 0L
    private var speakingId: String? = null
    private var isReady = false
    private var isInitializing = false
    private var initFailedReason: String? = null

    private var fallbackEngines: MutableList<String> = mutableListOf()
    private var pendingSpeak: Pair<String, String>? = null

    init {
        initEngine(enginePackage = null, populateFallbacks = true)
    }

    private fun initEngine(enginePackage: String?, populateFallbacks: Boolean) {
        if (populateFallbacks) {
            fallbackEngines = discoverInstalledTtsEngines().toMutableList()
        }
        isInitializing = true
        isReady = false
        initFailedReason = null

        runCatching { tts?.shutdown() }
        tts = null

        val currentAttempt = ++attempt
        val listener = TextToSpeech.OnInitListener { status ->
            mainHandler.post {
                if (attempt != currentAttempt || !isInitializing) return@post
                if (status == TextToSpeech.SUCCESS && tts != null) {
                    isReady = true
                    isInitializing = false
                    initFailedReason = null
                    configureEngine(tts!!)

                    // Flush any queued speech request that arrived during warm-up
                    val queued = pendingSpeak
                    pendingSpeak = null
                    if (queued != null) {
                        speakInternal(queued.first, queued.second)
                    }
                } else {
                    // Try next installed TTS engine on the device before giving up
                    val nextEngine = fallbackEngines.removeFirstOrNull()
                    if (nextEngine != null) {
                        initEngine(enginePackage = nextEngine, populateFallbacks = false)
                    } else {
                        isReady = false
                        isInitializing = false
                        pendingSpeak = null
                        initFailedReason = "未检测到可用的系统语音合成(TTS)引擎，请在手机「设置 → 无障碍/语言 → 文字转语音」中启用语音引擎"
                    }
                }
            }
        }

        mainHandler.postDelayed({
            if (currentAttempt == attempt && isInitializing) listener.onInit(TextToSpeech.ERROR)
        }, 8000L)
        tts = try {
            if (enginePackage.isNullOrBlank()) {
                TextToSpeech(appContext, listener)
            } else {
                TextToSpeech(appContext, listener, enginePackage)
            }
        } catch (e: Exception) {
            isInitializing = false
            isReady = false
            initFailedReason = "语音合成初始化异常：${e.message ?: "请检查系统文字转语音设置"}"
            null
        }
    }

    private fun discoverInstalledTtsEngines(): List<String> {
        return runCatching {
            val intent = Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE)
            val resolved = appContext.packageManager.queryIntentServices(intent, 0)
            resolved.mapNotNull { it.serviceInfo?.packageName }.distinct()
        }.getOrDefault(emptyList())
    }

    private fun configureEngine(engine: TextToSpeech) {
        engine.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
        )
        engine.setSpeechRate(0.96f)
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                mainHandler.post { if (speakingId == utteranceId) onSpeakingStateChanged(true) }
            }

            override fun onDone(utteranceId: String?) {
                mainHandler.postDelayed({ if (speakingId == utteranceId) onSpeakingStateChanged(false) }, 380L)
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                mainHandler.post { if (speakingId == utteranceId) onSpeakingStateChanged(false) }
            }

            override fun onError(utteranceId: String?, errorCode: Int) {
                mainHandler.post { if (speakingId == utteranceId) onSpeakingStateChanged(false) }
            }
        })
    }

    /**
     * Speaks the text aloud. Returns null on success/queued, or a user-facing hint string if unavailable.
     */
    fun speakOrGetError(text: String, langCode: String): String? {
        if (text.isBlank()) return "没有可朗读的译文"

        if (isReady && tts != null) {
            val ok = speakInternal(text, langCode)
            return if (ok) null else "播报失败，请检查手机媒体音量及系统文字转语音设置"
        }

        // Queue and trigger (re-)initialization if needed so the user doesn't get stuck
        pendingSpeak = text to langCode
        if (!isInitializing) {
            initEngine(enginePackage = null, populateFallbacks = true)
            return initFailedReason ?: "正在唤醒系统语音引擎，马上播报..."
        }
        return "语音引擎唤醒中，马上自动播报..."
    }

    private fun speakInternal(text: String, langCode: String): Boolean {
        val engine = tts ?: return false
        val primaryLocale = mapToLocale(langCode)
        val res = engine.setLanguage(primaryLocale)
        if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
            // Try English fallback; if Chinese ROM bilingual engine still returns unsupported,
            // keep its default voice because most Chinese ROM engines read English aloud smoothly anyway.
            val enRes = engine.setLanguage(Locale.US)
            if (enRes == TextToSpeech.LANG_MISSING_DATA || enRes == TextToSpeech.LANG_NOT_SUPPORTED) {
                engine.setLanguage(Locale.ENGLISH)
            }
        }

        onSpeakingStateChanged(true)
        val utteranceId = UUID.randomUUID().toString()
        speakingId = utteranceId
        val result = engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
        if (result != TextToSpeech.SUCCESS) {
            onSpeakingStateChanged(false)
            return false
        }
        return true
    }

    fun stop() {
        speakingId = null
        pendingSpeak = null
        runCatching { tts?.stop() }
        onSpeakingStateChanged(false)
    }

    fun shutdown() {
        ++attempt
        speakingId = null
        mainHandler.removeCallbacksAndMessages(null)
        pendingSpeak = null
        runCatching {
            tts?.stop()
            tts?.shutdown()
        }
        tts = null
        isReady = false
        isInitializing = false
    }

    private fun mapToLocale(code: String): Locale {
        return when (code.lowercase()) {
            "en" -> Locale.US
            "es" -> Locale("es", "ES")
            "fr" -> Locale.FRANCE
            "de" -> Locale.GERMANY
            "pt" -> Locale("pt", "BR")
            "ar" -> Locale("ar")
            "ru" -> Locale("ru", "RU")
            "ja" -> Locale.JAPAN
            "ko" -> Locale.KOREA
            "vi" -> Locale("vi", "VN")
            "th" -> Locale("th", "TH")
            "id" -> Locale("in", "ID")
            "hi" -> Locale("hi", "IN")
            "it" -> Locale.ITALY
            "tr" -> Locale("tr", "TR")
            "nl" -> Locale("nl", "NL")
            "pl" -> Locale("pl", "PL")
            "ms" -> Locale("ms", "MY")
            "zh-tw" -> Locale.TRADITIONAL_CHINESE
            "zh" -> Locale.SIMPLIFIED_CHINESE
            else -> Locale.forLanguageTag(code)
        }
    }
}
