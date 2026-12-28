package com.wabiz.translator.call

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

/**
 * Fallback single-utterance Android SpeechRecognizer used when Gemini API Key is not configured
 * (e.g. when user is on offline ML Kit or DeepSeek/OpenAI text-only API).
 */
class SystemSpeechFallback(private val context: Context) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null

    fun isAvailable(): Boolean = SpeechRecognizer.isRecognitionAvailable(context)

    fun startSingleRecognition(
        languageTag: String,
        onResult: (String) -> Unit,
        onError: (String) -> Unit
    ) {
        mainHandler.post {
            releaseRecognizer()
            if (!SpeechRecognizer.isRecognitionAvailable(context)) {
                onError("系统未安装语音识别服务，建议在「翻译引擎」配置 Gemini 密钥以启用音频直译")
                return@post
            }

            val sr = runCatching { SpeechRecognizer.createSpeechRecognizer(context) }.getOrElse {
                onError("系统语音识别服务不可用")
                return@post
            }
            recognizer = sr
            sr.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) = Unit
                override fun onBeginningOfSpeech() = Unit
                override fun onRmsChanged(rmsdB: Float) = Unit
                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onEndOfSpeech() = Unit
                override fun onEvent(eventType: Int, params: Bundle?) = Unit
                override fun onPartialResults(partialResults: Bundle?) = Unit

                override fun onResults(results: Bundle?) {
                    if (recognizer !== sr) return
                    releaseRecognizer()
                    val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    val text = matches?.firstOrNull()?.trim().orEmpty()
                    if (text.isNotEmpty()) {
                        onResult(text)
                    } else {
                        onError("未听清语音内容")
                    }
                }

                override fun onError(error: Int) {
                    if (recognizer !== sr) return
                    releaseRecognizer()
                    val msg = when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH -> "未识别到清晰语音"
                        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "说话超时"
                        SpeechRecognizer.ERROR_AUDIO -> "麦克风被占用或无声音"
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "缺少录音权限"
                        else -> "系统语音识别错误($error)"
                    }
                    onError(msg)
                }
            })

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(
                    RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                    RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
                )
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, mapRecognizerLocale(languageTag))
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            }
            runCatching { sr.startListening(intent) }
                .onFailure {
                    releaseRecognizer()
                    onError("启动系统语音识别失败：${it.message}")
                }
        }
    }

    fun stop() {
        mainHandler.removeCallbacksAndMessages(null)
        if (Looper.myLooper() == Looper.getMainLooper()) releaseRecognizer()
        else mainHandler.post { releaseRecognizer() }
    }

    private fun releaseRecognizer() {
        val previous = recognizer ?: return
        recognizer = null
        runCatching { previous.cancel() }
        runCatching { previous.destroy() }
    }

    private fun mapRecognizerLocale(code: String): String {
        return when (code.lowercase()) {
            "zh" -> "zh-CN"
            "zh-tw" -> "zh-TW"
            "en" -> "en-US"
            "es" -> "es-ES"
            "fr" -> "fr-FR"
            "de" -> "de-DE"
            "pt" -> "pt-BR"
            "ar" -> "ar-SA"
            "ru" -> "ru-RU"
            "ja" -> "ja-JP"
            "ko" -> "ko-KR"
            "vi" -> "vi-VN"
            "th" -> "th-TH"
            "id" -> "id-ID"
            "ms" -> "ms-MY"
            else -> code
        }
    }
}
