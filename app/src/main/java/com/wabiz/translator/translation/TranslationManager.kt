package com.wabiz.translator.translation

import com.wabiz.translator.data.EngineType
import com.wabiz.translator.data.SettingsRepository
import com.wabiz.translator.data.TranslationCache
import com.wabiz.translator.data.TranslationResult
import com.wabiz.translator.data.TranslatorSettings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

class TranslationManager(
    private val settingsRepository: SettingsRepository,
    private val cache: TranslationCache,
    private val languageDetector: LanguageDetector,
    private val mlKitEngine: MlKitTranslationEngine,
    private val llmEngine: LlmTranslationEngine
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val inFlight = ConcurrentHashMap<String, CompletableDeferred<Result<TranslationResult>>>()

    /**
     * Translates an incoming chat bubble into the user's native language.
     * Returns Result.success(null) if the text does not need translation (e.g. already native language or pure numbers).
     */
    suspend fun translateIncoming(
        text: String,
        contactName: String? = null
    ): Result<TranslationResult?> {
        val cleaned = text.trim()
        if (!languageDetector.isTranslatableText(cleaned)) {
            return Result.success(null)
        }

        val settings = settingsRepository.current
        val targetLang = settings.nativeLanguage
        val detectedLang = languageDetector.detectLanguage(cleaned)

        if (detectedLang == "und" || languageDetector.isSameLanguage(detectedLang, targetLang)) {
            return Result.success(null)
        }

        // Remember this contact's foreign language for automatic outgoing reply translation
        settingsRepository.rememberContactLanguage(contactName, detectedLang)

        return executeCachedTranslation(
            text = cleaned,
            sourceLang = detectedLang,
            targetLang = targetLang,
            settings = settings,
            isOutgoing = false
        ).map { it }
    }

    /**
     * Translates the user's outgoing message (typically Chinese) into the customer's language.
     */
    suspend fun translateOutgoing(
        text: String,
        targetLang: String
    ): Result<TranslationResult> {
        val cleaned = text.trim()
        if (cleaned.isEmpty()) {
            return Result.failure(IllegalArgumentException("输入框为空，请先输入要翻译的内容"))
        }

        val settings = settingsRepository.current
        val detectedLang = languageDetector.detectLanguage(cleaned)
            .takeIf { it != "und" } ?: settings.nativeLanguage

        if (languageDetector.isSameLanguage(detectedLang, targetLang)) {
            return Result.success(
                TranslationResult(
                    translatedText = cleaned,
                    detectedSourceLang = detectedLang,
                    engineUsed = settings.engineType,
                    fromCache = true
                )
            )
        }

        return executeCachedTranslation(
            text = cleaned,
            sourceLang = detectedLang,
            targetLang = targetLang,
            settings = settings,
            isOutgoing = true
        )
    }

    private suspend fun executeCachedTranslation(
        text: String,
        sourceLang: String,
        targetLang: String,
        settings: TranslatorSettings,
        isOutgoing: Boolean
    ): Result<TranslationResult> {
        val generation = cache.generation.value
        val cacheKey = cache.buildKey(
            sourceText = if (settings.engineType == EngineType.LLM_API) "${settings.llmBaseUrl}|${settings.llmModel}|$text" else text,
            targetLang = targetLang,
            engineType = settings.engineType,
            tone = if (isOutgoing && settings.engineType == EngineType.LLM_API) settings.replyTone else null,
            isOutgoing = isOutgoing
        )

        cache.get(cacheKey)?.let { cached ->
            return Result.success(
                TranslationResult(
                    translatedText = cached.translatedText,
                    detectedSourceLang = cached.detectedSourceLang,
                    engineUsed = cached.engineUsed,
                    fromCache = true
                )
            )
        }

        // Deduplicate concurrent identical requests while user scrolls
        val flightKey = "$generation:$cacheKey"
        val existing = inFlight[flightKey]
        if (existing != null) {
            return existing.await()
        }

        val deferred = CompletableDeferred<Result<TranslationResult>>()
        val raceWinner = inFlight.putIfAbsent(flightKey, deferred)
        if (raceWinner != null) {
            return raceWinner.await()
        }

        scope.launch {
            try {
                val result = runEngineWithFallback(
                    text = text,
                    sourceLang = sourceLang,
                    targetLang = targetLang,
                    settings = settings,
                    isOutgoing = isOutgoing
                )
                result.onSuccess { res ->
                    if (res.engineUsed == settings.engineType) cache.put(
                        cacheKey,
                        TranslationCache.CachedEntry(
                            translatedText = res.translatedText,
                            detectedSourceLang = res.detectedSourceLang,
                            engineUsed = res.engineUsed
                        ), generation
                    )
                }
                deferred.complete(result)
            } catch (t: Throwable) {
                deferred.complete(Result.failure(t))
            } finally {
                inFlight.remove(flightKey, deferred)
            }
        }

        return deferred.await()
    }

    private suspend fun runEngineWithFallback(
        text: String,
        sourceLang: String,
        targetLang: String,
        settings: TranslatorSettings,
        isOutgoing: Boolean
    ): Result<TranslationResult> {
        return when (settings.engineType) {
            EngineType.ML_KIT -> {
                mlKitEngine.translate(
                    text = text,
                    sourceLangCode = sourceLang,
                    targetLangCode = targetLang,
                    allowMobileData = settings.allowMobileDataModelDownload
                ).map { translated ->
                    TranslationResult(
                        translatedText = translated,
                        detectedSourceLang = sourceLang,
                        engineUsed = EngineType.ML_KIT
                    )
                }
            }

            EngineType.LLM_API -> {
                val llmRes = llmEngine.translate(
                    text = text,
                    targetLangCode = targetLang,
                    settings = settings,
                    isOutgoing = isOutgoing
                )
                if (llmRes.isSuccess) {
                    llmRes.map { translated ->
                        TranslationResult(
                            translatedText = translated,
                            detectedSourceLang = sourceLang,
                            engineUsed = EngineType.LLM_API
                        )
                    }
                } else if (settings.fallbackToOfflineOnLlmError) {
                    val offlineRes = mlKitEngine.translate(
                        text = text,
                        sourceLangCode = sourceLang,
                        targetLangCode = targetLang,
                        allowMobileData = settings.allowMobileDataModelDownload
                    )
                    if (offlineRes.isSuccess) {
                        offlineRes.map { translated ->
                            TranslationResult(
                                translatedText = translated,
                                detectedSourceLang = sourceLang,
                                engineUsed = EngineType.ML_KIT
                            )
                        }
                    } else {
                        Result.failure(llmRes.exceptionOrNull() ?: Exception("翻译失败"))
                    }
                } else {
                    Result.failure(llmRes.exceptionOrNull() ?: Exception("大模型翻译失败"))
                }
            }
        }
    }
}
