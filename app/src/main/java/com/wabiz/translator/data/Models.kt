package com.wabiz.translator.data

import android.graphics.Rect
import com.google.mlkit.nl.translate.TranslateLanguage

enum class EngineType(val displayName: String, val shortLabel: String) {
    ML_KIT("免费离线翻译 (ML Kit)", "离线"),
    LLM_API("大模型 API (商务增强)", "大模型")
}

enum class OverlayTheme(val displayName: String) {
    WHATSAPP_LIGHT("清新浅绿（贴合浅色模式）"),
    DARK_GLASS("深色磨砂（高对比/深色模式）")
}

enum class OverlayDisplayMode(val displayName: String) {
    IN_PLACE_COVER("原位覆盖气泡（推荐，不挡相邻对话）"),
    BELOW_BUBBLE("气泡下方贴合（同时显示原文）")
}

enum class ReplyTone(val displayName: String, val promptInstruction: String) {
    BUSINESS_POLITE(
        "专业礼貌商务",
        "Use a polite, warm, and professional business tone suitable for WhatsApp Business customer communication."
    ),
    NATURAL_FRIENDLY(
        "自然友好口语",
        "Use a natural, friendly, conversational tone suitable for daily WhatsApp chat with clients."
    ),
    CONCISE_DIRECT(
        "简洁高效直接",
        "Keep the translation concise, clear, and direct while remaining courteous."
    )
}

data class LanguageOption(
    val code: String,
    val displayName: String,
    val shortCode: String,
    val englishName: String,
    val mlKitCode: String? = code
)

object SupportedLanguages {
    const val AUTO_FOLLOW_CONTACT = "auto"

    val nativeLanguages = listOf(
        LanguageOption("zh", "简体中文", "中", "Simplified Chinese", TranslateLanguage.CHINESE),
        LanguageOption("zh-TW", "繁體中文", "繁", "Traditional Chinese", TranslateLanguage.CHINESE),
        LanguageOption("en", "English", "EN", "English", TranslateLanguage.ENGLISH)
    )

    val foreignLanguages = listOf(
        LanguageOption("en", "英语 (English)", "EN", "English", TranslateLanguage.ENGLISH),
        LanguageOption("es", "西班牙语 (Español)", "ES", "Spanish", TranslateLanguage.SPANISH),
        LanguageOption("fr", "法语 (Français)", "FR", "French", TranslateLanguage.FRENCH),
        LanguageOption("de", "德语 (Deutsch)", "DE", "German", TranslateLanguage.GERMAN),
        LanguageOption("pt", "葡萄牙语 (Português)", "PT", "Portuguese", TranslateLanguage.PORTUGUESE),
        LanguageOption("ar", "阿拉伯语 (العربية)", "AR", "Arabic", TranslateLanguage.ARABIC),
        LanguageOption("ru", "俄语 (Русский)", "RU", "Russian", TranslateLanguage.RUSSIAN),
        LanguageOption("ja", "日语 (日本語)", "JA", "Japanese", TranslateLanguage.JAPANESE),
        LanguageOption("ko", "韩语 (한국어)", "KO", "Korean", TranslateLanguage.KOREAN),
        LanguageOption("vi", "越南语 (Tiếng Việt)", "VI", "Vietnamese", TranslateLanguage.VIETNAMESE),
        LanguageOption("th", "泰语 (ไทย)", "TH", "Thai", TranslateLanguage.THAI),
        LanguageOption("id", "印尼语 (Bahasa Indonesia)", "ID", "Indonesian", TranslateLanguage.INDONESIAN),
        LanguageOption("hi", "印地语 (हिन्दी)", "HI", "Hindi", TranslateLanguage.HINDI),
        LanguageOption("it", "意大利语 (Italiano)", "IT", "Italian", TranslateLanguage.ITALIAN),
        LanguageOption("tr", "土耳其语 (Türkçe)", "TR", "Turkish", TranslateLanguage.TURKISH),
        LanguageOption("nl", "荷兰语 (Nederlands)", "NL", "Dutch", TranslateLanguage.DUTCH),
        LanguageOption("pl", "波兰语 (Polski)", "PL", "Polish", TranslateLanguage.POLISH),
        LanguageOption("ms", "马来语 (Bahasa Melayu)", "MS", "Malay", TranslateLanguage.MALAY)
    )

    val allLanguages: List<LanguageOption> =
        (nativeLanguages + foreignLanguages).distinctBy { it.code }

    fun findByCode(code: String?): LanguageOption? {
        if (code.isNullOrBlank()) return null
        val normalized = normalizeCode(code)
        return allLanguages.firstOrNull { it.code.equals(normalized, ignoreCase = true) }
            ?: allLanguages.firstOrNull { it.mlKitCode.equals(normalized, ignoreCase = true) }
    }

    fun normalizeCode(raw: String): String {
        val lower = raw.trim().lowercase()
        return when {
            lower == "zh-hant" || lower == "zh-tw" || lower == "zh-hk" -> "zh-TW"
            lower.startsWith("zh") -> "zh"
            lower.contains("-") -> lower.substringBefore("-")
            else -> lower
        }
    }

    fun toMlKitCode(code: String): String? {
        val normalized = normalizeCode(code)
        if (normalized == "zh" || normalized == "zh-TW") return TranslateLanguage.CHINESE
        return TranslateLanguage.fromLanguageTag(normalized)
    }

    fun displayNameFor(code: String): String {
        if (code == AUTO_FOLLOW_CONTACT) return "自动跟随当前客户语言"
        return findByCode(code)?.displayName ?: code.uppercase()
    }

    fun shortLabelFor(code: String): String {
        if (code == AUTO_FOLLOW_CONTACT) return "自动"
        return findByCode(code)?.shortCode ?: code.uppercase().take(2)
    }

    fun englishNameFor(code: String): String {
        return findByCode(code)?.englishName ?: code
    }
}

data class LlmPreset(
    val id: String,
    val name: String,
    val baseUrl: String,
    val defaultModel: String,
    val hint: String
)

object LlmPresets {
    val list = listOf(
        LlmPreset(
            id = "deepseek",
            name = "DeepSeek",
            baseUrl = "https://api.deepseek.com/v1",
            defaultModel = "deepseek-chat",
            hint = "性价比极高，外贸中英/多语互译非常自然"
        ),
        LlmPreset(
            id = "openai",
            name = "OpenAI",
            baseUrl = "https://api.openai.com/v1",
            defaultModel = "gpt-4o-mini",
            hint = "速度快，多语言商务表达准确"
        ),
        LlmPreset(
            id = "gemini",
            name = "Gemini",
            baseUrl = "https://generativelanguage.googleapis.com/v1beta/openai",
            defaultModel = "gemini-3.5-flash-lite",
            hint = "Google 官方 OpenAI 兼容接口，响应快"
        ),
        LlmPreset(
            id = "qwen",
            name = "通义千问",
            baseUrl = "https://dashscope.aliyuncs.com/compatible-mode/v1",
            defaultModel = "qwen-turbo",
            hint = "国内直连稳定，无需额外代理"
        ),
        LlmPreset(
            id = "custom",
            name = "自定义兼容接口",
            baseUrl = "",
            defaultModel = "",
            hint = "支持 OpenRouter、中转站或本地部署兼容 API"
        )
    )
}

data class TranslatorSettings(
    val enabled: Boolean = true,
    val engineType: EngineType = EngineType.ML_KIT,
    val nativeLanguage: String = "zh",
    val replyTargetLanguage: String = SupportedLanguages.AUTO_FOLLOW_CONTACT,
    val fallbackReplyLanguage: String = "en",
    val onlyTranslateIncoming: Boolean = true,
    val supportRegularWhatsApp: Boolean = false,
    val allowMobileDataModelDownload: Boolean = true,
    val fallbackToOfflineOnLlmError: Boolean = true,
    val overlayTheme: OverlayTheme = OverlayTheme.WHATSAPP_LIGHT,
    val overlayDisplayMode: OverlayDisplayMode = OverlayDisplayMode.IN_PLACE_COVER,
    val overlayFontSizeSp: Float = 13.0f,
    val overlayAlpha: Float = 0.96f,
    // LLM settings
    val llmPresetId: String = "deepseek",
    val llmBaseUrl: String = "https://api.deepseek.com/v1",
    val llmApiKey: String = "",
    val llmModel: String = "deepseek-chat",
    val replyTone: ReplyTone = ReplyTone.BUSINESS_POLITE
)

data class ChatMessageNode(
    val id: String,
    val text: String,
    val bounds: Rect,
    val isIncoming: Boolean
)

data class ParsedChatScreen(
    val packageName: String,
    val isInChatScreen: Boolean,
    val contactName: String?,
    val chatViewportTop: Int,
    val chatViewportBottom: Int,
    val inputBounds: Rect?,
    val inputText: String,
    val messages: List<ChatMessageNode>
)

data class BubbleOverlayItem(
    val messageId: String,
    val originalText: String,
    val translatedText: String?,
    val isLoading: Boolean,
    val errorText: String?,
    val sourceLangLabel: String?,
    val bounds: Rect,
    val isIncoming: Boolean
)

data class TranslationResult(
    val translatedText: String,
    val detectedSourceLang: String,
    val engineUsed: EngineType,
    val fromCache: Boolean = false
)
