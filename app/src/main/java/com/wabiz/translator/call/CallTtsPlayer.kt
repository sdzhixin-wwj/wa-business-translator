package com.wabiz.translator.call

import android.content.Context
import android.media.AudioAttributes
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale
import java.util.UUID

/**
 * Plays translated foreign replies aloud over the phone speaker using Android TextToSpeech,
 * notifying the recorder so VAD pauses during playback and never creates an echo loop.
 */
class CallTtsPlayer(
    context: Context,
    private val onSpeakingStateChanged: (Boolean) -> Unit
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null
    private var isReady = false

    init {
        tts = TextToSpeech(context.applicationContext) { status ->
            isReady = (status == TextToSpeech.SUCCESS)
            if (isReady) {
                tts?.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                tts?.setSpeechRate(0.96f)
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {
                        mainHandler.post { onSpeakingStateChanged(true) }
                    }

                    override fun onDone(utteranceId: String?) {
                        // Brief tail cooldown so residual speaker echo dissipates before resuming mic
                        mainHandler.postDelayed({ onSpeakingStateChanged(false) }, 380L)
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        mainHandler.post { onSpeakingStateChanged(false) }
                    }

                    override fun onError(utteranceId: String?, errorCode: Int) {
                        mainHandler.post { onSpeakingStateChanged(false) }
                    }
                })
            }
        }
    }

    fun speak(text: String, langCode: String): Boolean {
        val engine = tts ?: return false
        if (!isReady || text.isBlank()) return false

        val locale = mapToLocale(langCode)
        val availability = engine.setLanguage(locale)
        if (availability == TextToSpeech.LANG_MISSING_DATA ||
            availability == TextToSpeech.LANG_NOT_SUPPORTED
        ) {
            engine.setLanguage(Locale.US)
        }

        onSpeakingStateChanged(true)
        val utteranceId = UUID.randomUUID().toString()
        val result = engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
        if (result != TextToSpeech.SUCCESS) {
            onSpeakingStateChanged(false)
            return false
        }
        return true
    }

    fun stop() {
        runCatching { tts?.stop() }
        onSpeakingStateChanged(false)
    }

    fun shutdown() {
        runCatching {
            tts?.stop()
            tts?.shutdown()
        }
        tts = null
        isReady = false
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
