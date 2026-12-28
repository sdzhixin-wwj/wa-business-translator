package com.wabiz.translator.translation

import com.wabiz.translator.data.ReplyTone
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

class LlmTranslationEngine {

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()

    suspend fun translate(
        text: String,
        targetLangCode: String,
        settings: TranslatorSettings,
        isOutgoing: Boolean,
        replyTone: ReplyTone = settings.replyTone
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val apiKey = settings.llmApiKey.trim()
            if (apiKey.isEmpty()) {
                throw IllegalStateException("未配置大模型 API Key，请先在「引擎设置」中填写")
            }
            val endpoint = buildChatCompletionsUrl(settings.llmBaseUrl)
            val model = settings.llmModel.trim().ifEmpty { "deepseek-chat" }
            val targetName = SupportedLanguages.englishNameFor(targetLangCode)

            val systemPrompt = if (isOutgoing) {
                """
                You are an expert WhatsApp Business real-time translator for cross-border trade and customer service.
                Translate the user's message into $targetName.
                ${replyTone.promptInstruction}
                Preserve all numbers, prices, currencies, SKUs, dates, links, and emojis accurately.
                Output ONLY the final translated message without quotes, notes, or explanations.
                """.trimIndent()
            } else {
                """
                You are an expert WhatsApp Business real-time translator.
                Translate the customer's chat message into natural $targetName.
                Preserve all numbers, prices, quantities, SKUs, dates, links, and product terms accurately.
                Output ONLY the translated text without quotes, prefixes, or explanations.
                """.trimIndent()
            }

            val payload = JSONObject().apply {
                put("model", model)
                put("temperature", 0.2)
                put("messages", JSONArray().apply {
                    put(JSONObject().apply {
                        put("role", "system")
                        put("content", systemPrompt)
                    })
                    put(JSONObject().apply {
                        put("role", "user")
                        put("content", text)
                    })
                })
            }

            val request = Request.Builder()
                .url(endpoint)
                .header("Authorization", "Bearer $apiKey")
                .header("Content-Type", "application/json")
                .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .build()

            client.newCall(request).execute().use { response ->
                val rawBody = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    val errMsg = extractApiError(rawBody) ?: "HTTP ${response.code}"
                    throw IOException("API 请求失败: $errMsg")
                }
                parseCompletionContent(rawBody)
            }
        }
    }

    suspend fun testConnection(settings: TranslatorSettings): Result<String> {
        val startMs = System.currentTimeMillis()
        val result = translate(
            text = "Hello, what is your MOQ and lead time for 500 units?",
            targetLangCode = settings.nativeLanguage,
            settings = settings,
            isOutgoing = false
        )
        return result.map { translated ->
            val elapsed = System.currentTimeMillis() - startMs
            "连接成功（${elapsed}ms）\n测试译文：$translated"
        }
    }

    private fun buildChatCompletionsUrl(rawBaseUrl: String): String {
        val trimmed = rawBaseUrl.trim().trimEnd('/')
        if (trimmed.isEmpty()) {
            throw IllegalStateException("未配置大模型 Base URL")
        }
        return if (trimmed.endsWith("/chat/completions")) {
            trimmed
        } else {
            "$trimmed/chat/completions"
        }
    }

    private fun parseCompletionContent(rawJson: String): String {
        val root = JSONObject(rawJson)
        val choices = root.optJSONArray("choices")
            ?: throw IOException("API 返回格式异常：缺少 choices")
        if (choices.length() == 0) {
            throw IOException("API 返回空结果")
        }
        val first = choices.getJSONObject(0)
        when (first.optString("finish_reason")) {
            "length" -> throw IOException("模型输出达到长度限制，请分段翻译")
            "content_filter" -> throw IOException("模型未能返回完整译文")
        }
        val message = first.optJSONObject("message")
        val content = (message?.opt("content") as? String)
            ?: (first.opt("text") as? String).orEmpty()

        val cleaned = content
            .replace(THINK_TAG_REGEX, "")
            .trim()
            .removeSurrounding("\"")
            .trim()

        if (cleaned.isEmpty()) {
            throw IOException("模型返回了空译文")
        }
        return cleaned
    }

    private fun extractApiError(rawBody: String): String? {
        val trimmed = rawBody.trim()
        if (trimmed.isEmpty()) return null
        return runCatching {
            val obj = if (trimmed.startsWith("[")) {
                JSONArray(trimmed).optJSONObject(0) ?: return null
            } else {
                JSONObject(trimmed)
            }
            val errObj = obj.optJSONObject("error")
            errObj?.optString("message")?.takeIf { it.isNotBlank() }
                ?: obj.optString("message").takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val THINK_TAG_REGEX = Regex("<think>[\\s\\S]*?</think>", RegexOption.IGNORE_CASE)
    }
}
