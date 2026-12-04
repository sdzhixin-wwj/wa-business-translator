package com.wabiz.translator.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class SettingsRepository(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val contactLangPrefs: SharedPreferences =
        context.getSharedPreferences(CONTACT_LANG_PREFS, Context.MODE_PRIVATE)

    private val _settings = MutableStateFlow(loadSettings())
    val settings: StateFlow<TranslatorSettings> = _settings.asStateFlow()

    val current: TranslatorSettings
        get() = _settings.value

    private fun loadSettings(): TranslatorSettings {
        val engineName = prefs.getString(KEY_ENGINE, EngineType.ML_KIT.name) ?: EngineType.ML_KIT.name
        val themeName = prefs.getString(KEY_OVERLAY_THEME, OverlayTheme.WHATSAPP_LIGHT.name)
            ?: OverlayTheme.WHATSAPP_LIGHT.name
        val displayModeName = prefs.getString(
            KEY_OVERLAY_DISPLAY_MODE,
            OverlayDisplayMode.IN_PLACE_COVER.name
        ) ?: OverlayDisplayMode.IN_PLACE_COVER.name
        val toneName = prefs.getString(KEY_REPLY_TONE, ReplyTone.BUSINESS_POLITE.name)
            ?: ReplyTone.BUSINESS_POLITE.name

        return TranslatorSettings(
            enabled = prefs.getBoolean(KEY_ENABLED, true),
            engineType = runCatching { EngineType.valueOf(engineName) }.getOrDefault(EngineType.ML_KIT),
            nativeLanguage = prefs.getString(KEY_NATIVE_LANG, "zh") ?: "zh",
            replyTargetLanguage = prefs.getString(
                KEY_REPLY_TARGET_LANG,
                SupportedLanguages.AUTO_FOLLOW_CONTACT
            ) ?: SupportedLanguages.AUTO_FOLLOW_CONTACT,
            fallbackReplyLanguage = prefs.getString(KEY_FALLBACK_REPLY_LANG, "en") ?: "en",
            onlyTranslateIncoming = prefs.getBoolean(KEY_ONLY_INCOMING, true),
            supportRegularWhatsApp = prefs.getBoolean(KEY_SUPPORT_REGULAR_WA, false),
            allowMobileDataModelDownload = prefs.getBoolean(KEY_ALLOW_MOBILE_DOWNLOAD, true),
            fallbackToOfflineOnLlmError = prefs.getBoolean(KEY_FALLBACK_TO_OFFLINE, true),
            overlayTheme = runCatching { OverlayTheme.valueOf(themeName) }
                .getOrDefault(OverlayTheme.WHATSAPP_LIGHT),
            overlayDisplayMode = runCatching { OverlayDisplayMode.valueOf(displayModeName) }
                .getOrDefault(OverlayDisplayMode.IN_PLACE_COVER),
            overlayFontSizeSp = prefs.getFloat(KEY_OVERLAY_FONT_SIZE, 13.0f).coerceIn(10f, 18f),
            overlayAlpha = prefs.getFloat(KEY_OVERLAY_ALPHA, 0.88f).coerceIn(0.55f, 1.0f),
            llmPresetId = prefs.getString(KEY_LLM_PRESET, "deepseek") ?: "deepseek",
            llmBaseUrl = prefs.getString(KEY_LLM_BASE_URL, "https://api.deepseek.com/v1")
                ?: "https://api.deepseek.com/v1",
            llmApiKey = prefs.getString(KEY_LLM_API_KEY, "") ?: "",
            llmModel = prefs.getString(KEY_LLM_MODEL, "deepseek-chat") ?: "deepseek-chat",
            replyTone = runCatching { ReplyTone.valueOf(toneName) }
                .getOrDefault(ReplyTone.BUSINESS_POLITE)
        )
    }

    fun update(transform: (TranslatorSettings) -> TranslatorSettings) {
        val updated = transform(_settings.value)
        _settings.value = updated
        persist(updated)
    }

    private fun persist(s: TranslatorSettings) {
        prefs.edit()
            .putBoolean(KEY_ENABLED, s.enabled)
            .putString(KEY_ENGINE, s.engineType.name)
            .putString(KEY_NATIVE_LANG, s.nativeLanguage)
            .putString(KEY_REPLY_TARGET_LANG, s.replyTargetLanguage)
            .putString(KEY_FALLBACK_REPLY_LANG, s.fallbackReplyLanguage)
            .putBoolean(KEY_ONLY_INCOMING, s.onlyTranslateIncoming)
            .putBoolean(KEY_SUPPORT_REGULAR_WA, s.supportRegularWhatsApp)
            .putBoolean(KEY_ALLOW_MOBILE_DOWNLOAD, s.allowMobileDataModelDownload)
            .putBoolean(KEY_FALLBACK_TO_OFFLINE, s.fallbackToOfflineOnLlmError)
            .putString(KEY_OVERLAY_THEME, s.overlayTheme.name)
            .putString(KEY_OVERLAY_DISPLAY_MODE, s.overlayDisplayMode.name)
            .putFloat(KEY_OVERLAY_FONT_SIZE, s.overlayFontSizeSp)
            .putFloat(KEY_OVERLAY_ALPHA, s.overlayAlpha)
            .putString(KEY_LLM_PRESET, s.llmPresetId)
            .putString(KEY_LLM_BASE_URL, s.llmBaseUrl)
            .putString(KEY_LLM_API_KEY, s.llmApiKey)
            .putString(KEY_LLM_MODEL, s.llmModel)
            .putString(KEY_REPLY_TONE, s.replyTone.name)
            .apply()
    }

    fun rememberContactLanguage(contactName: String?, langCode: String) {
        if (contactName.isNullOrBlank()) return
        val normalized = SupportedLanguages.normalizeCode(langCode)
        if (normalized == SupportedLanguages.normalizeCode(current.nativeLanguage)) return
        contactLangPrefs.edit().putString(contactName.trim(), normalized).apply()
    }

    fun getContactLanguage(contactName: String?): String? {
        if (contactName.isNullOrBlank()) return null
        return contactLangPrefs.getString(contactName.trim(), null)
    }

    fun resolveReplyTargetLanguage(contactName: String?): String {
        val s = current
        return if (s.replyTargetLanguage == SupportedLanguages.AUTO_FOLLOW_CONTACT) {
            getContactLanguage(contactName) ?: s.fallbackReplyLanguage
        } else {
            s.replyTargetLanguage
        }
    }

    companion object {
        private const val PREFS_NAME = "wa_biz_translator_settings"
        private const val CONTACT_LANG_PREFS = "wa_biz_contact_languages"

        private const val KEY_ENABLED = "enabled"
        private const val KEY_ENGINE = "engine_type"
        private const val KEY_NATIVE_LANG = "native_language"
        private const val KEY_REPLY_TARGET_LANG = "reply_target_language"
        private const val KEY_FALLBACK_REPLY_LANG = "fallback_reply_language"
        private const val KEY_ONLY_INCOMING = "only_translate_incoming"
        private const val KEY_SUPPORT_REGULAR_WA = "support_regular_wa"
        private const val KEY_ALLOW_MOBILE_DOWNLOAD = "allow_mobile_download"
        private const val KEY_FALLBACK_TO_OFFLINE = "fallback_to_offline"
        private const val KEY_OVERLAY_THEME = "overlay_theme"
        private const val KEY_OVERLAY_DISPLAY_MODE = "overlay_display_mode"
        private const val KEY_OVERLAY_FONT_SIZE = "overlay_font_size"
        private const val KEY_OVERLAY_ALPHA = "overlay_alpha"
        private const val KEY_LLM_PRESET = "llm_preset"
        private const val KEY_LLM_BASE_URL = "llm_base_url"
        private const val KEY_LLM_API_KEY = "llm_api_key"
        private const val KEY_LLM_MODEL = "llm_model"
        private const val KEY_REPLY_TONE = "reply_tone"
    }
}
