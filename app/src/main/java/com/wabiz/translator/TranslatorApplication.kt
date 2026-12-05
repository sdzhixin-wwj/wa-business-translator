package com.wabiz.translator

import android.app.Application
import com.wabiz.translator.data.SettingsRepository
import com.wabiz.translator.data.TranslationCache
import com.wabiz.translator.license.LicenseManager
import com.wabiz.translator.translation.LanguageDetector
import com.wabiz.translator.translation.LlmTranslationEngine
import com.wabiz.translator.translation.MlKitTranslationEngine
import com.wabiz.translator.translation.TranslationManager

class TranslatorApplication : Application() {

    lateinit var licenseManager: LicenseManager
        private set

    lateinit var settingsRepository: SettingsRepository
        private set

    lateinit var translationCache: TranslationCache
        private set

    lateinit var languageDetector: LanguageDetector
        private set

    lateinit var mlKitEngine: MlKitTranslationEngine
        private set

    lateinit var llmEngine: LlmTranslationEngine
        private set

    lateinit var translationManager: TranslationManager
        private set

    override fun onCreate() {
        super.onCreate()
        licenseManager = LicenseManager(this)
        settingsRepository = SettingsRepository(this)
        translationCache = TranslationCache(this)
        languageDetector = LanguageDetector()
        mlKitEngine = MlKitTranslationEngine()
        llmEngine = LlmTranslationEngine()
        translationManager = TranslationManager(
            settingsRepository = settingsRepository,
            cache = translationCache,
            languageDetector = languageDetector,
            mlKitEngine = mlKitEngine,
            llmEngine = llmEngine
        )
    }
}
