package com.wabiz.translator.call

import android.util.Base64
import com.wabiz.translator.data.SupportedLanguages
import com.wabiz.translator.data.TranslatorSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

data class CallAudioResult(
    val isNoise: Boolean,
    val detectedLanguage: String,
    val transcript: String,
    val translation: String
)

/**
 * Uses Google Gemini's native multimodal generateContent endpoint to transcribe AND translate
 * speakerphone WAV audio in a single low-latency request — ideal for heavy international accents.
 */
class GeminiAudioTranslator {

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .build()

    fun canUseGeminiAudio(settings: TranslatorSettings): Boolean {
        val key = settings.llmApiKey.trim()
        if (key.isEmpty()) return false
        return settings.llmPresetId == "gemini" ||
            settings.llmBaseUrl.contains("generativelanguage.googleapis.com", ignoreCase = true) ||
            key.startsWith("AIza")
    }

    suspend fun translateCustomerAudio(
        wavBytes: ByteArray,
        settings: TranslatorSettings
    ): Result<CallAudioResult> {
        val nativeName = SupportedLanguages.englishNameFor(settings.nativeLanguage)
        val prompt = """
            You are a real-time phone call interpreter for WhatsApp Business cross-border trade.
            Listen carefully to this phone speaker audio clip. Speakers may have Malaysian, Southeast Asian, Indian, Arabic, European, or American accents and there may be slight speakerphone echo.
            If the audio contains only silence, static, ambient noise, coughs, or unintelligible fragments with no meaningful speech, return:
            {"is_noise": true, "language": "und", "transcript": "", "translation": ""}
            Otherwise, transcribe the spoken sentence accurately and translate it into natural $nativeName.
            Return STRICT JSON only with keys:
            - "is_noise": boolean
            - "language": ISO-639-1 2-letter code of what was spoken (e.g. "en", "ms", "es", "zh", "ar")
            - "transcript": exact spoken text
            - "translation": natural $nativeName translation (if speaker already spoke $nativeName, still repeat the clean $nativeName text)
        """.trimIndent()

        return callGeminiAudioApi(wavBytes, prompt, settings)
    }

    suspend fun translateUserReplyAudio(
        wavBytes: ByteArray,
        targetForeignLangCode: String,
        settings: TranslatorSettings
    ): Result<CallAudioResult> {
        val targetName = SupportedLanguages.englishNameFor(targetForeignLangCode)
        val prompt = """
            You are a real-time phone call interpreter for WhatsApp Business.
            Listen to the user's spoken message (usually Chinese) and translate it into natural, clear spoken $targetName so the user can read it aloud or play it to their customer.
            ${settings.replyTone.promptInstruction}
            If the audio contains only silence or noise with no meaningful speech, return:
            {"is_noise": true, "language": "und", "transcript": "", "translation": ""}
            Otherwise return STRICT JSON only with keys:
            - "is_noise": boolean
            - "language": ISO-639-1 code of what user spoke (usually "zh")
            - "transcript": what the user said
            - "translation": natural spoken $targetName translation ready to speak on a phone call
        """.trimIndent()

        return callGeminiAudioApi(wavBytes, prompt, settings)
    }

    private suspend fun callGeminiAudioApi(
        wavBytes: ByteArray,
        prompt: String,
        settings: TranslatorSettings
    ): Result<CallAudioResult> = withContext(Dispatchers.IO) {
        runCatching {
            val apiKey = settings.llmApiKey.trim()
            if (apiKey.isEmpty()) {
                throw IllegalStateException("未配置 Gemini API Key")
            }

            val model = settings.llmModel.trim()
                .takeIf { it.startsWith("gemini", ignoreCase = true) }
                ?: "gemini-3.5-flash-lite"

            val url = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$apiKey"
            val audioB64 = Base64.encodeToString(wavBytes, Base64.NO_WRAP)

            val payload = JSONObject().apply {
                put("contents", JSONArray().apply {
                    put(JSONObject().apply {
                        put("parts", JSONArray().apply {
                            put(JSONObject().apply {
                                put("text", prompt)
                            })
                            put(JSONObject().apply {
                                put("inline_data", JSONObject().apply {
                                    put("mime_type", "audio/wav")
                                    put("data", audioB64)
                                })
                            })
                        })
                    })
                })
                put("generationConfig", JSONObject().apply {
                    put("temperature", 0.1)
                    put("responseMimeType", "application/json")
                })
            }

            val request = Request.Builder()
                .url(url)
                .header("Content-Type", "application/json")
                .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .build()

            client.newCall(request).execute().use { response ->
                val rawBody = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    val err = extractGeminiError(rawBody) ?: "HTTP ${response.code}"
                    throw IOException("音频直译失败: $err")
                }
                parseResponse(rawBody)
            }
        }
    }

    private fun parseResponse(rawBody: String): CallAudioResult {
        val root = JSONObject(rawBody)
        val candidates = root.optJSONArray("candidates")
            ?: throw IOException("Gemini 未返回音频解析结果")
        if (candidates.length() == 0) {
            return CallAudioResult(isNoise = true, detectedLanguage = "und", transcript = "", translation = "")
        }

        val parts = candidates.getJSONObject(0)
            .optJSONObject("content")
            ?.optJSONArray("parts")
            ?: return CallAudioResult(isNoise = true, detectedLanguage = "und", transcript = "", translation = "")

        val textBuilder = StringBuilder()
        for (i in 0 until parts.length()) {
            val partText = parts.getJSONObject(i).optString("text")
            if (partText.isNotBlank()) textBuilder.append(partText)
        }

        val cleanedJson = textBuilder.toString()
            .trim()
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()

        if (cleanedJson.isEmpty()) {
            return CallAudioResult(isNoise = true, detectedLanguage = "und", transcript = "", translation = "")
        }

        val obj = JSONObject(cleanedJson)
        val isNoise = obj.optBoolean("is_noise", false)
        val lang = SupportedLanguages.normalizeCode(obj.optString("language", "und"))
        val transcript = obj.optString("transcript", "").trim()
        val translation = obj.optString("translation", "").trim()

        if (isNoise || (transcript.isEmpty() && translation.isEmpty())) {
            return CallAudioResult(isNoise = true, detectedLanguage = "und", transcript = "", translation = "")
        }

        return CallAudioResult(
            isNoise = false,
            detectedLanguage = lang,
            transcript = transcript,
            translation = translation.ifEmpty { transcript }
        )
    }

    private fun extractGeminiError(rawBody: String): String? {
        return runCatching {
            val trimmed = rawBody.trim()
            val obj = if (trimmed.startsWith("[")) {
                JSONArray(trimmed).optJSONObject(0) ?: return null
            } else {
                JSONObject(trimmed)
            }
            obj.optJSONObject("error")?.optString("message")?.takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
