package com.wabiz.translator.service

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
import com.wabiz.translator.TranslatorApplication
import com.wabiz.translator.data.BubbleOverlayItem
import com.wabiz.translator.data.EngineType
import com.wabiz.translator.data.ParsedChatScreen
import com.wabiz.translator.data.SupportedLanguages
import com.wabiz.translator.overlay.BubbleOverlayManager
import com.wabiz.translator.overlay.ReplyAssistantOverlay
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

class WhatsAppTranslatorService : AccessibilityService() {

    private val app: TranslatorApplication
        get() = application as TranslatorApplication

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val nodeParser = WhatsAppNodeParser()

    private lateinit var bubbleOverlayManager: BubbleOverlayManager
    private lateinit var replyOverlay: ReplyAssistantOverlay

    private var scanDebounceJob: Job? = null
    private var settingsObserverJob: Job? = null

    private var lastParsedScreen: ParsedChatScreen? = null
    private var lastActiveWhatsAppPackage: String = WHATSAPP_BUSINESS_PACKAGE

    // Backup of original Chinese text before 1-tap outgoing translation (allows 1-tap revert)
    private var lastOriginalOutgoingText: String? = null
    private var lastTranslatedOutgoingText: String? = null

    // Per-bubble live translation state keyed by normalized message text
    private data class BubbleUiState(
        val translatedText: String? = null,
        val sourceLangLabel: String? = null,
        val isLoading: Boolean = false,
        val errorText: String? = null,
        val skipTranslation: Boolean = false
    )

    private val bubbleStates = ConcurrentHashMap<String, BubbleUiState>()

    override fun onServiceConnected() {
        super.onServiceConnected()
        _isRunning.value = true

        bubbleOverlayManager = BubbleOverlayManager(this)
        replyOverlay = ReplyAssistantOverlay(
            context = this,
            onTranslateInputClick = { handleOutgoingTranslationClick() },
            onRevertOriginalClick = { handleRevertOutgoingClick() },
            onSelectTargetLanguage = { langCode ->
                app.settingsRepository.update { it.copy(replyTargetLanguage = langCode) }
                refreshCurrentScreenOverlay()
                replyOverlay.showToast("回复语言已切换为：${SupportedLanguages.displayNameFor(langCode)}")
            },
            onToggleEngine = {
                app.settingsRepository.update { s ->
                    val next = if (s.engineType == EngineType.ML_KIT) {
                        EngineType.LLM_API
                    } else {
                        EngineType.ML_KIT
                    }
                    s.copy(engineType = next)
                }
                bubbleStates.clear()
                scheduleScreenScan(delayMs = 50L)
                replyOverlay.showToast("已切换为：${app.settingsRepository.current.engineType.displayName}")
            },
            onToggleEnabled = {
                val nextEnabled = !app.settingsRepository.current.enabled
                app.settingsRepository.update { it.copy(enabled = nextEnabled) }
                if (!nextEnabled) {
                    bubbleOverlayManager.hide()
                } else {
                    scheduleScreenScan(delayMs = 50L)
                }
                refreshCurrentScreenOverlay()
            }
        )

        settingsObserverJob = serviceScope.launch {
            app.settingsRepository.settings.collect {
                // Re-render overlays immediately if user tweaks theme, font size, alpha, or engine
                refreshCurrentScreenOverlay()
            }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val activeRoot = rootInActiveWindow
        val activePackage = activeRoot?.packageName?.toString()
            ?: event.packageName?.toString()
            ?: return

        if (!isTargetWhatsAppPackage(activePackage)) {
            // Keep overlays visible if system keyboard/IME or our own overlay triggered the event
            if (activePackage != packageName && !isSystemUiOrIme(activePackage)) {
                hideAllOverlays()
            }
            return
        }

        lastActiveWhatsAppPackage = activePackage

        val delayMs = when (event.eventType) {
            AccessibilityEvent.TYPE_VIEW_SCROLLED -> 70L
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> 100L
            else -> 150L
        }
        scheduleScreenScan(delayMs)
    }

    override fun onInterrupt() {
        hideAllOverlays()
    }

    override fun onDestroy() {
        _isRunning.value = false
        scanDebounceJob?.cancel()
        settingsObserverJob?.cancel()
        if (::bubbleOverlayManager.isInitialized) bubbleOverlayManager.destroy()
        if (::replyOverlay.isInitialized) replyOverlay.destroy()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun scheduleScreenScan(delayMs: Long) {
        scanDebounceJob?.cancel()
        scanDebounceJob = serviceScope.launch {
            delay(delayMs)
            scanActiveWhatsAppScreen()
        }
    }

    private fun scanActiveWhatsAppScreen() {
        val root = rootInActiveWindow ?: run {
            hideAllOverlays()
            return
        }
        val pkg = root.packageName?.toString().orEmpty()
        if (!isTargetWhatsAppPackage(pkg)) {
            if (pkg != packageName && !isSystemUiOrIme(pkg)) {
                hideAllOverlays()
            }
            return
        }

        val dm = resources.displayMetrics
        val parsed = nodeParser.parse(
            root = root,
            packageName = pkg,
            screenWidth = dm.widthPixels,
            screenHeight = dm.heightPixels,
            density = dm.density
        )
        lastParsedScreen = parsed

        if (!parsed.isInChatScreen) {
            hideAllOverlays()
            return
        }

        val settings = app.settingsRepository.current

        // Clear revert button if user already sent the message or manually changed the input text
        if (lastTranslatedOutgoingText != null && parsed.inputText != lastTranslatedOutgoingText) {
            lastOriginalOutgoingText = null
            lastTranslatedOutgoingText = null
        }

        // Show bidirectional reply assistant button
        val resolvedTargetLang = app.settingsRepository.resolveReplyTargetLanguage(parsed.contactName)
        replyOverlay.showOrUpdate(
            inputBounds = parsed.inputBounds,
            resolvedTargetLang = resolvedTargetLang,
            settings = settings,
            canRevert = lastOriginalOutgoingText != null && parsed.inputText.isNotEmpty()
        )

        if (!settings.enabled) {
            bubbleOverlayManager.hide()
            return
        }

        val targetMessages = parsed.messages.filter { msg ->
            !settings.onlyTranslateIncoming || msg.isIncoming
        }

        if (bubbleStates.size > 400) {
            bubbleStates.clear()
        }

        // Trigger async translations for any message not yet processed
        for (msg in targetMessages) {
            val stateKey = buildBubbleStateKey(msg.text, settings.engineType, settings.nativeLanguage)
            val existing = bubbleStates[stateKey]
            if (existing == null) {
                if (!app.languageDetector.isTranslatableText(msg.text)) {
                    bubbleStates[stateKey] = BubbleUiState(skipTranslation = true)
                    continue
                }
                bubbleStates[stateKey] = BubbleUiState(isLoading = true)
                translateBubbleAsync(
                    stateKey = stateKey,
                    originalText = msg.text,
                    contactName = parsed.contactName
                )
            }
        }

        renderBubbleOverlays(parsed)
    }

    private fun translateBubbleAsync(
        stateKey: String,
        originalText: String,
        contactName: String?
    ) {
        serviceScope.launch {
            val result = app.translationManager.translateIncoming(
                text = originalText,
                contactName = contactName
            )
            result.fold(
                onSuccess = { translation ->
                    if (translation == null) {
                        bubbleStates[stateKey] = BubbleUiState(skipTranslation = true)
                    } else {
                        bubbleStates[stateKey] = BubbleUiState(
                            translatedText = translation.translatedText,
                            sourceLangLabel = SupportedLanguages.shortLabelFor(translation.detectedSourceLang),
                            isLoading = false
                        )
                    }
                },
                onFailure = { error ->
                    bubbleStates[stateKey] = BubbleUiState(
                        isLoading = false,
                        errorText = error.message?.take(48) ?: "翻译失败"
                    )
                }
            )
            refreshCurrentScreenOverlay()
        }
    }

    private fun refreshCurrentScreenOverlay() {
        val parsed = lastParsedScreen ?: return
        if (!parsed.isInChatScreen) return

        val settings = app.settingsRepository.current
        val resolvedTargetLang = app.settingsRepository.resolveReplyTargetLanguage(parsed.contactName)
        replyOverlay.showOrUpdate(
            inputBounds = parsed.inputBounds,
            resolvedTargetLang = resolvedTargetLang,
            settings = settings,
            canRevert = lastOriginalOutgoingText != null && parsed.inputText.isNotEmpty()
        )
        renderBubbleOverlays(parsed)
    }

    private fun renderBubbleOverlays(parsed: ParsedChatScreen) {
        val settings = app.settingsRepository.current
        if (!settings.enabled) {
            bubbleOverlayManager.hide()
            return
        }

        val dm = resources.displayMetrics
        val items = parsed.messages
            .filter { !settings.onlyTranslateIncoming || it.isIncoming }
            .mapNotNull { msg ->
                val stateKey = buildBubbleStateKey(msg.text, settings.engineType, settings.nativeLanguage)
                val state = bubbleStates[stateKey] ?: return@mapNotNull null
                if (state.skipTranslation) return@mapNotNull null

                BubbleOverlayItem(
                    messageId = msg.id,
                    originalText = msg.text,
                    translatedText = state.translatedText,
                    isLoading = state.isLoading,
                    errorText = state.errorText,
                    sourceLangLabel = state.sourceLangLabel,
                    bounds = msg.bounds,
                    isIncoming = msg.isIncoming
                )
            }

        bubbleOverlayManager.render(
            items = items,
            viewportTop = parsed.chatViewportTop,
            viewportBottom = parsed.chatViewportBottom,
            screenWidth = dm.widthPixels,
            settings = settings
        )
    }

    private fun handleOutgoingTranslationClick() {
        val root = rootInActiveWindow ?: run {
            replyOverlay.showToast("未检测到 WhatsApp 聊天窗口")
            return
        }
        val pkg = root.packageName?.toString()
            ?.takeIf { isTargetWhatsAppPackage(it) }
            ?: lastActiveWhatsAppPackage

        val screenHeight = resources.displayMetrics.heightPixels
        val inputText = nodeParser.getComposerText(root, pkg, screenHeight)
        if (inputText.isBlank()) {
            replyOverlay.showToast("请先在输入框输入中文消息")
            return
        }

        val contactName = lastParsedScreen?.contactName
        val targetLang = app.settingsRepository.resolveReplyTargetLanguage(contactName)

        replyOverlay.setTranslatingState(true)
        serviceScope.launch {
            val result = app.translationManager.translateOutgoing(
                text = inputText,
                targetLang = targetLang
            )
            replyOverlay.setTranslatingState(false)

            result.fold(
                onSuccess = { translation ->
                    val latestRoot = rootInActiveWindow ?: root
                    val filled = nodeParser.setComposerText(
                        root = latestRoot,
                        packageName = pkg,
                        screenHeight = screenHeight,
                        newText = translation.translatedText
                    )
                    if (filled) {
                        lastOriginalOutgoingText = inputText
                        lastTranslatedOutgoingText = translation.translatedText
                        replyOverlay.setCanRevert(true)
                    } else {
                        replyOverlay.showToast("写入输入框失败，请点击输入框后重试")
                    }
                },
                onFailure = { error ->
                    replyOverlay.showToast(error.message ?: "翻译失败")
                }
            )
        }
    }

    private fun handleRevertOutgoingClick() {
        val original = lastOriginalOutgoingText ?: return
        val root = rootInActiveWindow ?: return
        val pkg = root.packageName?.toString()
            ?.takeIf { isTargetWhatsAppPackage(it) }
            ?: lastActiveWhatsAppPackage
        val filled = nodeParser.setComposerText(
            root = root,
            packageName = pkg,
            screenHeight = resources.displayMetrics.heightPixels,
            newText = original
        )
        if (filled) {
            lastOriginalOutgoingText = null
            lastTranslatedOutgoingText = null
            replyOverlay.setCanRevert(false)
        }
    }

    private fun hideAllOverlays() {
        bubbleOverlayManager.hide()
        replyOverlay.hide()
    }

    private fun buildBubbleStateKey(text: String, engine: EngineType, nativeLang: String): String {
        return "${engine.name}|$nativeLang|${text.trim()}"
    }

    private fun isTargetWhatsAppPackage(pkg: String): Boolean {
        if (pkg == WHATSAPP_BUSINESS_PACKAGE) return true
        return app.settingsRepository.current.supportRegularWhatsApp && pkg == WHATSAPP_REGULAR_PACKAGE
    }

    private fun isSystemUiOrIme(pkg: String): Boolean {
        val lower = pkg.lowercase()
        return lower == "com.android.systemui" ||
            lower.contains("inputmethod") ||
            lower.contains("keyboard") ||
            lower.contains("sogou") ||
            lower.contains("baidu.input") ||
            lower.contains("iflytek") ||
            lower.contains("gboard")
    }

    companion object {
        const val WHATSAPP_BUSINESS_PACKAGE = "com.whatsapp.w4b"
        const val WHATSAPP_REGULAR_PACKAGE = "com.whatsapp"

        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()
    }
}
