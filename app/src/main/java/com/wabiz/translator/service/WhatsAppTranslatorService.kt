package com.wabiz.translator.service

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
import com.wabiz.translator.TranslatorApplication
import com.wabiz.translator.call.CallTranslatorOverlay
import com.wabiz.translator.data.BubbleOverlayItem
import com.wabiz.translator.data.EngineType
import com.wabiz.translator.data.OverlayDisplayMode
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
    private lateinit var callOverlay: CallTranslatorOverlay

    private var scanDebounceJob: Job? = null
    private var scrollSettleJob: Job? = null
    private var settingsObserverJob: Job? = null
    private var licenseObserverJob: Job? = null
    private var licenseHeartbeatJob: Job? = null

    private var lastParsedScreen: ParsedChatScreen? = null
    private var chatRevision = 0L
    private var lastContactName: String? = null
    private var peekingOriginal: Boolean = false
    private var isScrolling: Boolean = false
    private var floatingWindowBlockingBubbles: Boolean = false
    private var callDismissedForCurrentCall: Boolean = false
    private var wasInCallScreen: Boolean = false

    // Backup of original Chinese text before 1-tap outgoing translation (allows 1-tap revert)
    private var lastOriginalOutgoingText: String? = null
    private var lastTranslatedOutgoingText: String? = null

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
        activeInstance = this
        _isRunning.value = true
        KeepAliveService.start(this)

        bubbleOverlayManager = BubbleOverlayManager(this)
        callOverlay = CallTranslatorOverlay(
            context = this,
            app = app,
            onClosed = {
                if (wasInCallScreen) {
                    callDismissedForCurrentCall = true
                }
            },
            onExpandedVisibilityChanged = { updateFloatingBlockingState() }
        )
        replyOverlay = ReplyAssistantOverlay(
            context = this,
            onTranslateInputClick = { handleOutgoingTranslationClick() },
            onRevertOriginalClick = { handleRevertOutgoingClick() },
            onTogglePeekOriginalClick = { handleTogglePeekOriginal() },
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
            onToggleDisplayMode = {
                app.settingsRepository.update { s ->
                    val next = if (s.overlayDisplayMode == OverlayDisplayMode.IN_PLACE_COVER) {
                        OverlayDisplayMode.BELOW_BUBBLE
                    } else {
                        OverlayDisplayMode.IN_PLACE_COVER
                    }
                    s.copy(overlayDisplayMode = next)
                }
                peekingOriginal = false
                refreshCurrentScreenOverlay()
                replyOverlay.showToast("已切换：${app.settingsRepository.current.overlayDisplayMode.displayName}")
            },
            onOpenCallTranslator = {
                openCallTranslatorInternal(lastContactName)
            },
            onToggleEnabled = {
                val nextEnabled = !app.settingsRepository.current.enabled
                app.settingsRepository.update { it.copy(enabled = nextEnabled) }
                if (!nextEnabled) {
                    bubbleOverlayManager.hide()
                } else {
                    peekingOriginal = false
                    scheduleScreenScan(delayMs = 50L)
                }
                refreshCurrentScreenOverlay()
            },
            onMenuVisibilityChanged = { updateFloatingBlockingState() }
        )

        serviceScope.launch {
            app.translationCache.generation.collect {
                bubbleStates.clear()
                if (lastParsedScreen != null) scheduleScreenScan(100L)
            }
        }
        settingsObserverJob = serviceScope.launch {
            app.settingsRepository.settings.collect {
                if (lastParsedScreen != null) scheduleScreenScan(100L)
            }
        }

        // Enforce real-time license state: immediately hide all overlays & stop call audio if revoked/kicked
        licenseObserverJob = serviceScope.launch {
            app.licenseManager.state.collect { state ->
                if (!state.isUsable) {
                    hideAllOverlays()
                    if (::callOverlay.isInitialized && callOverlay.isShowing) {
                        callOverlay.hideAndStop()
                    }
                    if (state.statusMessage.isNotBlank() &&
                        state.status != com.wabiz.translator.license.LicenseStatus.UNACTIVATED
                    ) {
                        replyOverlay.showToast(state.statusMessage)
                    }
                }
            }
        }

        // Periodic single-device heartbeat while service is alive
        licenseHeartbeatJob = serviceScope.launch {
            while (true) {
                if (app.licenseManager.isUsableNow) {
                    app.licenseManager.verifyHeartbeat(force = false)
                }
                delay(90_000L)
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
            if (isSystemUiOrIme(activePackage)) {
                // Re-scan shortly after keyboard opens or closes so the floating pill tracks the composer smoothly
                if (lastParsedScreen?.isInChatScreen == true) {
                    scheduleScreenScan(delayMs = 220L)
                }
            } else if (activePackage != packageName) {
                hideAllOverlays()
            }
            return
        }



        if (event.eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED) {
            // Immediately hide stale translation badges while user is actively scrolling
            // so bubbles never wobble or float across wrong messages.
            isScrolling = true
            scanDebounceJob?.cancel()
            bubbleOverlayManager.hideForScroll()
            scrollSettleJob?.cancel()
            scrollSettleJob = serviceScope.launch {
                delay(160L)
                isScrolling = false
                scanActiveWhatsAppScreen(animateFadeIn = true)
            }
            return
        }

        // Ignore intermediate content churn while finger is actively scrolling
        if (isScrolling) return

        val delayMs = when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> 90L
            else -> 120L
        }
        scheduleScreenScan(delayMs)
    }

    override fun onInterrupt() {
        hideAllOverlays()
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        if (activeInstance === this) activeInstance = null
        _isRunning.value = false
        KeepAliveService.stop(this)
        if (::callOverlay.isInitialized) callOverlay.hideAndStop()
        if (::bubbleOverlayManager.isInitialized && ::replyOverlay.isInitialized) hideAllOverlays()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (activeInstance === this) activeInstance = null
        _isRunning.value = false
        KeepAliveService.stop(this)
        scanDebounceJob?.cancel()
        scrollSettleJob?.cancel()
        settingsObserverJob?.cancel()
        licenseObserverJob?.cancel()
        licenseHeartbeatJob?.cancel()
        if (::bubbleOverlayManager.isInitialized) bubbleOverlayManager.destroy()
        if (::replyOverlay.isInitialized) replyOverlay.destroy()
        if (::callOverlay.isInitialized) callOverlay.destroy()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun scheduleScreenScan(delayMs: Long, animateFadeIn: Boolean = false) {
        // Coalesce continuous content events without indefinitely postponing the scan.
        if (delayMs >= 120L && scanDebounceJob?.isActive == true) return
        scanDebounceJob?.cancel()
        scanDebounceJob = serviceScope.launch {
            delay(delayMs)
            scanActiveWhatsAppScreen(animateFadeIn = animateFadeIn)
        }
    }

    private fun scanActiveWhatsAppScreen(animateFadeIn: Boolean = false) {
        if (isScrolling || activeInstance !== this) return
        if (!app.licenseManager.isUsableNow) {
            hideAllOverlays()
            if (::callOverlay.isInitialized && callOverlay.isShowing) {
                callOverlay.hideAndStop()
            }
            return
        }
        // Trigger rate-limited online check when actively using WhatsApp so kicked devices stop promptly
        serviceScope.launch { app.licenseManager.verifyHeartbeat(force = false) }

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

        val inCall = nodeParser.isInCallScreen(root, pkg)
        if (inCall) {
            wasInCallScreen = true
            hideAllOverlays()
            if (app.settingsRepository.current.enabled && !callDismissedForCurrentCall && !callOverlay.isShowing) {
                callOverlay.show(lastContactName)
            }
            return
        } else if (wasInCallScreen) {
            wasInCallScreen = false
            callDismissedForCurrentCall = false
        }

        val dm = resources.displayMetrics
        val parsed = nodeParser.parse(
            root = root,
            packageName = pkg,
            screenWidth = dm.widthPixels,
            screenHeight = dm.heightPixels,
            density = dm.density
        )
        if (lastParsedScreen?.packageName != pkg || lastParsedScreen?.contactName != parsed.contactName) {
            resetComposer()
        }
        lastParsedScreen = parsed

        if (!parsed.isInChatScreen) {
            peekingOriginal = false
            hideAllOverlays()
            return
        }

        // Reset "peek original" automatically when switching to another contact
        if (parsed.contactName != null && parsed.contactName != lastContactName) {
            lastContactName = parsed.contactName
            peekingOriginal = false
        }

        val settings = app.settingsRepository.current

        if (lastTranslatedOutgoingText != null && parsed.inputText != lastTranslatedOutgoingText) {
            lastOriginalOutgoingText = null
            lastTranslatedOutgoingText = null
        }

        val resolvedTargetLang = app.settingsRepository.resolveReplyTargetLanguage(parsed.contactName)
        replyOverlay.showOrUpdate(
            inputBounds = parsed.inputBounds,
            resolvedTargetLang = resolvedTargetLang,
            settings = settings,
            canRevert = lastOriginalOutgoingText != null && parsed.inputText.isNotEmpty(),
            peekingOriginal = peekingOriginal
        )

        if (!settings.enabled || peekingOriginal || floatingWindowBlockingBubbles || isScrolling) {
            bubbleOverlayManager.hide()
            return
        }

        val targetMessages = parsed.messages.filter { msg ->
            !settings.onlyTranslateIncoming || msg.isIncoming
        }

        if (bubbleStates.size > 400) {
            bubbleStates.clear()
        }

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
                    contactName = parsed.contactName.takeIf { msg.isIncoming }
                )
            }
        }

        renderBubbleOverlays(parsed, animateFadeIn = animateFadeIn)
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
            if (bubbleStates[stateKey]?.isLoading != true) return@launch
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
        if (activeInstance !== this || !app.licenseManager.isUsableNow || isScrolling) return
        val parsed = lastParsedScreen ?: return
        if (!parsed.isInChatScreen) return
        val root = rootInActiveWindow ?: return
        if (root.packageName?.toString() != parsed.packageName ||
            activeContact(root, parsed.packageName) != parsed.contactName) return

        val settings = app.settingsRepository.current
        val resolvedTargetLang = app.settingsRepository.resolveReplyTargetLanguage(parsed.contactName)
        replyOverlay.showOrUpdate(
            inputBounds = parsed.inputBounds,
            resolvedTargetLang = resolvedTargetLang,
            settings = settings,
            canRevert = lastOriginalOutgoingText != null && parsed.inputText.isNotEmpty(),
            peekingOriginal = peekingOriginal
        )
        renderBubbleOverlays(parsed, animateFadeIn = false)
    }

    private fun renderBubbleOverlays(parsed: ParsedChatScreen, animateFadeIn: Boolean = false) {
        val settings = app.settingsRepository.current
        if (!settings.enabled || peekingOriginal || floatingWindowBlockingBubbles || isScrolling) {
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
            settings = settings,
            animateFadeIn = animateFadeIn
        )
    }

    private fun updateFloatingBlockingState() {
        val menuOpen = ::replyOverlay.isInitialized && replyOverlay.isQuickMenuOpen
        val callOpen = ::callOverlay.isInitialized && callOverlay.isExpandedShowing
        val nowBlocked = menuOpen || callOpen
        if (floatingWindowBlockingBubbles == nowBlocked) return
        floatingWindowBlockingBubbles = nowBlocked
        if (nowBlocked) {
            bubbleOverlayManager.hide()
        } else if (lastParsedScreen?.isInChatScreen == true) {
            val activePkg = rootInActiveWindow?.packageName?.toString().orEmpty()
            if (isTargetWhatsAppPackage(activePkg)) {
                scheduleScreenScan(delayMs = 30L, animateFadeIn = true)
            }
        }
    }

    private fun handleTogglePeekOriginal() {
        val settings = app.settingsRepository.current
        if (!settings.enabled) {
            app.settingsRepository.update { it.copy(enabled = true) }
            peekingOriginal = false
            scheduleScreenScan(delayMs = 50L)
            return
        }
        peekingOriginal = !peekingOriginal
        if (peekingOriginal) {
            bubbleOverlayManager.hide()
        } else {
            scheduleScreenScan(delayMs = 30L)
        }
        refreshCurrentScreenOverlay()
    }

    private fun handleOutgoingTranslationClick() {
        if (!app.licenseManager.isUsableNow) {
            hideAllOverlays()
            replyOverlay.showToast("授权未激活或已下线，请打开 App 重新激活")
            return
        }
        val root = rootInActiveWindow ?: run {
            replyOverlay.showToast("未检测到 WhatsApp 聊天窗口")
            return
        }
        val pkg = root.packageName?.toString()
            ?.takeIf { isTargetWhatsAppPackage(it) }
            ?: return

        val screenHeight = resources.displayMetrics.heightPixels
        val inputText = nodeParser.getComposerText(root, pkg, screenHeight)
        if (inputText.isBlank()) {
            replyOverlay.showToast("请先在输入框输入中文消息")
            return
        }

        val revision = chatRevision
        val contactName = activeContact(root, pkg)
        if (contactName.isNullOrBlank() || contactName != lastParsedScreen?.contactName) {
            replyOverlay.showToast("暂时无法确认当前联系人，请稍后重试")
            return
        }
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
                    val latestRoot = rootInActiveWindow ?: return@fold
                    if (revision != chatRevision || !app.licenseManager.isUsableNow ||
                        latestRoot.packageName?.toString() != pkg || latestRoot.windowId != root.windowId ||
                        activeContact(latestRoot, pkg) != contactName ||
                        nodeParser.getComposerText(latestRoot, pkg, screenHeight) != inputText) {
                        replyOverlay.showToast("聊天或草稿已变化，已保留当前输入")
                        return@fold
                    }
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
        if (!app.licenseManager.isUsableNow) return
        val original = lastOriginalOutgoingText ?: return
        val root = rootInActiveWindow ?: return
        val pkg = root.packageName?.toString()
            ?.takeIf { isTargetWhatsAppPackage(it) }
            ?: return
        if (lastParsedScreen?.packageName != pkg || lastParsedScreen?.contactName == null ||
            activeContact(root, pkg) != lastParsedScreen?.contactName ||
            nodeParser.getComposerText(root, pkg, resources.displayMetrics.heightPixels) != lastTranslatedOutgoingText) return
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

    private fun activeContact(root: android.view.accessibility.AccessibilityNodeInfo, pkg: String): String? {
        val dm = resources.displayMetrics
        return nodeParser.findContactName(root, pkg, dm.widthPixels, dm.heightPixels)
    }

    private fun resetComposer() {
        chatRevision++
        lastOriginalOutgoingText = null
        lastTranslatedOutgoingText = null
        peekingOriginal = false
    }

    private fun hideAllOverlays() {
        resetComposer()
        lastParsedScreen = null
        bubbleOverlayManager.hide()
        replyOverlay.hide()
    }

    private fun buildBubbleStateKey(text: String, engine: EngineType, nativeLang: String): String {
        val cfg = app.settingsRepository.current
        return "${app.translationCache.generation.value}|${cfg.llmBaseUrl}|${cfg.llmModel}|${engine.name}|$nativeLang|${text.trim()}"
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

    private fun openCallTranslatorInternal(contactName: String?) {
        if (!app.licenseManager.isUsableNow) {
            replyOverlay.showToast("授权未激活或已下线，无法使用通话翻译")
            return
        }
        if (::callOverlay.isInitialized) {
            callOverlay.show(contactName)
        }
    }

    companion object {
        const val WHATSAPP_BUSINESS_PACKAGE = "com.whatsapp.w4b"
        const val WHATSAPP_REGULAR_PACKAGE = "com.whatsapp"

        private var activeInstance: WhatsAppTranslatorService? = null

        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

        fun openCallTranslator(): Boolean {
            val instance = activeInstance ?: return false
            instance.serviceScope.launch {
                instance.openCallTranslatorInternal(instance.lastContactName)
            }
            return true
        }
    }
}
