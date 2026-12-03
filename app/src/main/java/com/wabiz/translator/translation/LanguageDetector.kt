package com.wabiz.translator.translation

import com.google.mlkit.nl.languageid.LanguageIdentification
import com.google.mlkit.nl.languageid.LanguageIdentificationOptions
import com.wabiz.translator.data.SupportedLanguages
import kotlinx.coroutines.tasks.await

class LanguageDetector {

    private val identifier = LanguageIdentification.getClient(
        LanguageIdentificationOptions.Builder()
            .setConfidenceThreshold(0.35f)
            .build()
    )

    suspend fun detectLanguage(text: String): String {
        val cleaned = text.trim()
        if (cleaned.isEmpty()) return "und"

        // Fast script check for non-Latin scripts to make detection instantaneous & accurate on short strings
        detectByUnicodeScript(cleaned)?.let { return it }

        val mlResult = runCatching {
            identifier.identifyLanguage(cleaned).await()
        }.getOrNull()

        if (!mlResult.isNullOrBlank() && mlResult != "und") {
            return SupportedLanguages.normalizeCode(mlResult)
        }

        // Fallback for short Latin strings like "MOQ 500?", "OK thx", "Price?"
        val hasLatinLetters = cleaned.any { it in 'a'..'z' || it in 'A'..'Z' }
        return if (hasLatinLetters) "en" else "und"
    }

    fun isTranslatableText(text: String): Boolean {
        val trimmed = text.trim()
        if (trimmed.length < 2) return false
        if (URL_ONLY_REGEX.matches(trimmed)) return false
        if (PHONE_OR_NUMBER_ONLY_REGEX.matches(trimmed)) return false
        // Require at least 2 letter/ideograph characters (skip pure emoji/punctuation/digits)
        val letterCount = trimmed.count { Character.isLetter(it) }
        return letterCount >= 2
    }

    fun isSameLanguage(detectedCode: String, targetCode: String): Boolean {
        val a = SupportedLanguages.normalizeCode(detectedCode)
        val b = SupportedLanguages.normalizeCode(targetCode)
        if (a == b) return true
        // Treat Simplified & Traditional Chinese as same family when receiving into Chinese
        if ((a == "zh" || a == "zh-TW") && (b == "zh" || b == "zh-TW")) return true
        return false
    }

    private fun detectByUnicodeScript(text: String): String? {
        var cjk = 0
        var jpKana = 0
        var hangul = 0
        var arabic = 0
        var cyrillic = 0
        var thai = 0
        var devanagari = 0
        var letters = 0

        for (ch in text) {
            if (!Character.isLetter(ch)) continue
            letters++
            val block = Character.UnicodeBlock.of(ch)
            when {
                block == Character.UnicodeBlock.HIRAGANA ||
                    block == Character.UnicodeBlock.KATAKANA -> jpKana++
                block == Character.UnicodeBlock.HANGUL_SYLLABLES ||
                    block == Character.UnicodeBlock.HANGUL_JAMO -> hangul++
                block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS ||
                    block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A ||
                    block == Character.UnicodeBlock.CJK_COMPATIBILITY_IDEOGRAPHS -> cjk++
                block == Character.UnicodeBlock.ARABIC -> arabic++
                block == Character.UnicodeBlock.CYRILLIC -> cyrillic++
                block == Character.UnicodeBlock.THAI -> thai++
                block == Character.UnicodeBlock.DEVANAGARI -> devanagari++
            }
        }

        if (letters == 0) return null
        return when {
            jpKana >= 2 -> "ja"
            hangul >= 2 && hangul * 3 >= letters -> "ko"
            cjk >= 2 && cjk * 3 >= letters -> "zh"
            arabic >= 2 && arabic * 3 >= letters -> "ar"
            cyrillic >= 2 && cyrillic * 3 >= letters -> "ru"
            thai >= 2 && thai * 3 >= letters -> "th"
            devanagari >= 2 && devanagari * 3 >= letters -> "hi"
            else -> null
        }
    }

    companion object {
        private val URL_ONLY_REGEX = Regex("^(https?://|www\\.)\\S+$", RegexOption.IGNORE_CASE)
        private val PHONE_OR_NUMBER_ONLY_REGEX = Regex("^[\\d\\s+\\-().,:/$€£¥%#]+$")
    }
}
