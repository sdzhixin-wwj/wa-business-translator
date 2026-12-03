package com.wabiz.translator.translation

import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateRemoteModel
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import com.wabiz.translator.data.SupportedLanguages
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext

class MlKitTranslationEngine {

    private val modelManager = RemoteModelManager.getInstance()
    private val translatorCache = mutableMapOf<String, Translator>()
    private val cacheMutex = Mutex()

    suspend fun translate(
        text: String,
        sourceLangCode: String,
        targetLangCode: String,
        allowMobileData: Boolean
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val srcMl = SupportedLanguages.toMlKitCode(sourceLangCode)
                ?: throw IllegalArgumentException("离线引擎暂不支持源语言: $sourceLangCode")
            val dstMl = SupportedLanguages.toMlKitCode(targetLangCode)
                ?: throw IllegalArgumentException("离线引擎暂不支持目标语言: $targetLangCode")

            if (srcMl == dstMl) return@runCatching text

            val translator = getOrCreateTranslator(srcMl, dstMl)
            val conditions = DownloadConditions.Builder().apply {
                if (!allowMobileData) requireWifi()
            }.build()

            translator.downloadModelIfNeeded(conditions).await()
            translator.translate(text).await().trim()
        }
    }

    private suspend fun getOrCreateTranslator(srcMl: String, dstMl: String): Translator {
        val key = "$srcMl->$dstMl"
        return cacheMutex.withLock {
            translatorCache.getOrPut(key) {
                val options = TranslatorOptions.Builder()
                    .setSourceLanguage(srcMl)
                    .setTargetLanguage(dstMl)
                    .build()
                Translation.getClient(options)
            }
        }
    }

    suspend fun getDownloadedLanguageCodes(): Set<String> = withContext(Dispatchers.IO) {
        runCatching {
            val models = modelManager.getDownloadedModels(TranslateRemoteModel::class.java).await()
            models.map { it.language }.toSet()
        }.getOrDefault(emptySet())
    }

    suspend fun downloadLanguageModel(langCode: String, allowMobileData: Boolean): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val mlCode = SupportedLanguages.toMlKitCode(langCode)
                    ?: throw IllegalArgumentException("不支持该语言的离线模型: $langCode")
                val model = TranslateRemoteModel.Builder(mlCode).build()
                val conditions = DownloadConditions.Builder().apply {
                    if (!allowMobileData) requireWifi()
                }.build()
                modelManager.download(model, conditions).await()
                Unit
            }
        }

    suspend fun deleteLanguageModel(langCode: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val mlCode = SupportedLanguages.toMlKitCode(langCode)
                    ?: throw IllegalArgumentException("不支持该语言的离线模型: $langCode")
                val model = TranslateRemoteModel.Builder(mlCode).build()
                modelManager.deleteDownloadedModel(model).await()
                Unit
            }
        }

    fun closeAll() {
        translatorCache.values.forEach { runCatching { it.close() } }
        translatorCache.clear()
    }
}
