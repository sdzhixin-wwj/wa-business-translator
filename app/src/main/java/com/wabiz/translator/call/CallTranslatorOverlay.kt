package com.wabiz.translator.call

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.wabiz.translator.TranslatorApplication
import com.wabiz.translator.data.SupportedLanguages
import com.wabiz.translator.util.PermissionUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * Draggable, collapsible bilingual real-time call interpreter floating window:
 * - Continuous speakerphone VAD listening -> Gemini direct audio translation (or STT fallback)
 * - Speak Chinese or type Chinese -> large foreign-language teleprompter + 1-tap TTS playback
 * - Automatic echo-loop suppression while TTS is playing aloud
 */
class CallTranslatorOverlay(
    private val context: Context,
    private val app: TranslatorApplication,
    private val onClosed: () -> Unit = {},
    private val onExpandedVisibilityChanged: (Boolean) -> Unit = {}
) {
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val density = context.resources.displayMetrics.density
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val audioTranslator = GeminiAudioTranslator()
    private val recorder = CallAudioRecorder(scope)
    private val systemStt = SystemSpeechFallback(context)
    private val ttsPlayer = CallTtsPlayer(context) { speaking ->
        recorder.isMutedForTts = speaking
        if (speaking) {
            updateStatus("🔊 正在播报外语（自动防回声静音中）...")
        } else if (isListeningCustomer) {
            updateStatus("🎧 正在免提监听对方说话...")
        }
    }

    private var rootFrame: FrameLayout? = null
    private var expandedPanel: LinearLayout? = null
    private var minimizedPill: TextView? = null
    private var statusTextView: TextView? = null
    private var levelFillView: View? = null
    private var langButton: TextView? = null
    private var autoSpeakChip: TextView? = null
    private var listenBtn: TextView? = null
    private var speakChineseBtn: TextView? = null
    private var typeToggleBtn: TextView? = null
    private var typingRow: LinearLayout? = null
    private var typingInput: EditText? = null
    private var subtitleScroll: ScrollView? = null
    private var subtitleList: LinearLayout? = null
    private var emptyHintView: TextView? = null
    private var windowParams: WindowManager.LayoutParams? = null

    private var isAttached = false
    private var isMinimized = false
    private var isListeningCustomer = false
    private var isRecordingChinese = false
    private var autoSpeakReplies = false
    private var activeContactName: String? = null
    private var targetForeignLang: String = "en"

    private val quickLangCycle = listOf("en", "ms", "es", "fr", "de", "pt", "ar", "ru", "ja", "ko", "vi", "th", "id")

    val isShowing: Boolean
        get() = isAttached && rootFrame?.visibility == View.VISIBLE

    val isExpandedShowing: Boolean
        get() = isShowing && !isMinimized

    fun show(contactName: String? = null) {
        activeContactName = contactName
        targetForeignLang = app.settingsRepository.resolveReplyTargetLanguage(contactName)
        ensureAttached()
        rootFrame?.visibility = View.VISIBLE
        setMinimized(false)
        refreshControlsUi()
        val modeHint = if (audioTranslator.canUseGeminiAudio(app.settingsRepository.current)) {
            "就绪（Gemini 音频直译 · 重口音增强）"
        } else {
            "就绪（系统语音识别模式，配置 Gemini Key 识别更准）"
        }
        updateStatus(modeHint)
    }

    private var subtitleRevision = 0L

    fun hideAndStop() {
        clearSubtitles()
        typingInput?.text?.clear()
        stopAllAudio()
        setTypingBarVisible(false)
        rootFrame?.visibility = View.GONE
        onExpandedVisibilityChanged(false)
    }

    fun destroy() {
        stopAllAudio()
        ttsPlayer.shutdown()
        systemStt.stop()
        if (isAttached && rootFrame != null) {
            runCatching { windowManager.removeViewImmediate(rootFrame) }
        }
        rootFrame = null
        windowParams = null
        isAttached = false
        scope.cancel()
    }

    private fun stopAllAudio() {
        isListeningCustomer = false
        isRecordingChinese = false
        recorder.stop()
        systemStt.stop()
        ttsPlayer.stop()
        refreshControlsUi()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun ensureAttached() {
        if (isAttached && rootFrame != null) return

        val overlayType = if (Settings.canDrawOverlays(context)) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        }

        val screenWidth = context.resources.displayMetrics.widthPixels
        val panelWidth = (screenWidth * 0.92f).toInt().coerceIn(dp(280), dp(420))

        val container = FrameLayout(context)

        // 1. Minimized floating bubble
        val mini = TextView(context).apply {
            text = "📞 同传"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(20).toFloat()
                setColor(Color.parseColor("#EE075E54"))
                setStroke(dp(1), Color.parseColor("#25D366"))
            }
            elevation = dp(6).toFloat()
            visibility = View.GONE
            setOnClickListener { setMinimized(false) }
        }
        container.addView(
            mini,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            )
        )
        minimizedPill = mini

        // 2. Expanded bilingual call panel
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(16).toFloat()
                setColor(Color.parseColor("#F0111C22"))
                setStroke(dp(1), Color.parseColor("#2E6D58"))
            }
            setPadding(dp(12), dp(10), dp(12), dp(10))
            elevation = dp(8).toFloat()
        }

        // Top drag header
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val titleTv = TextView(context).apply {
            text = "📞 实时通话翻译"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTypeface(typeface, Typeface.BOLD)
        }
        header.addView(
            titleTv,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )

        val langBtn = TextView(context).apply {
            text = "中⇄EN"
            setTextColor(Color.parseColor("#C8F7D6"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(dp(8), dp(4), dp(8), dp(4))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(10).toFloat()
                setColor(Color.parseColor("#283E46"))
            }
            setOnClickListener { cycleTargetLanguage() }
        }
        header.addView(
            langBtn,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { rightMargin = dp(6) }
        )
        langButton = langBtn

        val minBtn = createHeaderIconButton("—") { setMinimized(true) }
        header.addView(
            minBtn,
            LinearLayout.LayoutParams(dp(28), dp(28)).apply { rightMargin = dp(4) }
        )

        val closeBtn = createHeaderIconButton("✕") {
            hideAndStop()
            onClosed()
        }
        header.addView(closeBtn, LinearLayout.LayoutParams(dp(28), dp(28)))

        panel.addView(header)

        // Status + live mic audio level bar
        val statusTv = TextView(context).apply {
            text = "请打开免提通话后点击下方「听对方」"
            setTextColor(Color.parseColor("#9BC0B3"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setPadding(0, dp(4), 0, dp(4))
        }
        panel.addView(statusTv)
        statusTextView = statusTv

        val levelTrack = FrameLayout(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(2).toFloat()
                setColor(Color.parseColor("#23363E"))
            }
        }
        val levelFill = View(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(2).toFloat()
                setColor(Color.parseColor("#25D366"))
            }
        }
        levelTrack.addView(levelFill, FrameLayout.LayoutParams(dp(2), FrameLayout.LayoutParams.MATCH_PARENT))
        levelFillView = levelFill
        panel.addView(
            levelTrack,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(3)).apply {
                bottomMargin = dp(8)
            }
        )

        // Scrolling bilingual subtitle area
        val scrollView = ScrollView(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(10).toFloat()
                setColor(Color.parseColor("#CC0A1216"))
            }
            setPadding(dp(8), dp(6), dp(8), dp(6))
        }
        val listLayout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        val emptyHint = TextView(context).apply {
            text = "• 听对方：通话开「免提」后点「🎧 听对方」，自动断句出中文双语字幕。\n" +
                "• 回对方：点「🎙 说中文」或「⌨ 打字」，秒出大字外语提词，可照着念或点「🔊 朗读」外放给对方听。"
            setTextColor(Color.parseColor("#7D978E"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setLineSpacing(0f, 1.25f)
            setPadding(dp(4), dp(8), dp(4), dp(8))
        }
        listLayout.addView(emptyHint)
        emptyHintView = emptyHint
        subtitleList = listLayout
        scrollView.addView(listLayout)
        subtitleScroll = scrollView
        panel.addView(
            scrollView,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(196)).apply {
                bottomMargin = dp(8)
            }
        )

        // Secondary utility strip: Auto-speak toggle + Clear button
        val utilRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val autoChip = TextView(context).apply {
            text = "🔊 回复自动朗读：关"
            setTextColor(Color.parseColor("#A5BEB6"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setPadding(dp(8), dp(3), dp(8), dp(3))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(10).toFloat()
                setColor(Color.parseColor("#1D2E35"))
            }
            setOnClickListener {
                autoSpeakReplies = !autoSpeakReplies
                refreshControlsUi()
            }
        }
        utilRow.addView(autoChip)
        autoSpeakChip = autoChip

        utilRow.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))

        val clearBtn = TextView(context).apply {
            text = "清空字幕"
            setTextColor(Color.parseColor("#8CA69E"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setPadding(dp(8), dp(3), dp(4), dp(3))
            setOnClickListener { clearSubtitles() }
        }
        utilRow.addView(clearBtn)
        panel.addView(
            utilRow,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
        )

        // Collapsible quick typing bar (for typing Chinese when noisy / preferring text)
        val typeRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(10).toFloat()
                setColor(Color.parseColor("#1E2F36"))
                setStroke(dp(1), Color.parseColor("#355B50"))
            }
            setPadding(dp(8), dp(4), dp(6), dp(4))
        }
        val editText = EditText(context).apply {
            hint = "输入中文，秒生成外语提词..."
            setHintTextColor(Color.parseColor("#7D978E"))
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            background = null
            maxLines = 2
        }
        typeRow.addView(editText, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        typingInput = editText

        val sendTypeBtn = TextView(context).apply {
            text = "翻成外语"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(dp(10), dp(6), dp(10), dp(6))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(8).toFloat()
                setColor(Color.parseColor("#128C7E"))
            }
            setOnClickListener { submitTypedChineseReply() }
        }
        typeRow.addView(sendTypeBtn)
        typingRow = typeRow
        panel.addView(
            typeRow,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
        )

        // Bottom primary 3 action buttons
        val actionsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val listenButton = createActionButton("🎧 听对方", "#1E3A34") {
            toggleCustomerListening()
        }
        actionsRow.addView(
            listenButton,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.15f).apply {
                rightMargin = dp(6)
            }
        )
        listenBtn = listenButton

        val speakButton = createActionButton("🎙 说中文", "#193347") {
            toggleSpeakChineseReply()
        }
        actionsRow.addView(
            speakButton,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.15f).apply {
                rightMargin = dp(6)
            }
        )
        speakChineseBtn = speakButton

        val typeButton = createActionButton("⌨ 打字", "#263238") {
            val show = typingRow?.visibility != View.VISIBLE
            setTypingBarVisible(show)
        }
        actionsRow.addView(
            typeButton,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.8f)
        )
        typeToggleBtn = typeButton

        panel.addView(actionsRow)

        container.addView(
            panel,
            FrameLayout.LayoutParams(panelWidth, FrameLayout.LayoutParams.WRAP_CONTENT)
        )
        expandedPanel = panel

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            x = 0
            y = dp(76)
        }

        // Drag support on top header bar AND minimized bubble
        attachDragListener(header, container, params)
        attachDragListener(mini, container, params)

        runCatching {
            windowManager.addView(container, params)
            rootFrame = container
            windowParams = params
            isAttached = true
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachDragListener(
        handle: View,
        root: View,
        params: WindowManager.LayoutParams
    ) {
        var initialX = 0
        var initialY = 0
        var touchX = 0f
        var touchY = 0f
        var moved = false

        handle.setOnTouchListener { v, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    moved = false
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - touchX).toInt()
                    val dy = (event.rawY - touchY).toInt()
                    if (abs(dx) > dp(6) || abs(dy) > dp(6)) {
                        moved = true
                        params.x = initialX + dx
                        params.y = (initialY + dy).coerceAtLeast(dp(36))
                        runCatching { windowManager.updateViewLayout(root, params) }
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        v.performClick()
                    }
                    true
                }

                else -> false
            }
        }
    }

    private fun toggleCustomerListening() {
        if (!PermissionUtils.hasRecordAudioPermission(context)) {
            Toast.makeText(context, "请先在「WA商务实时翻译」控制台授予麦克风录音权限", Toast.LENGTH_LONG).show()
            updateStatus("缺少录音权限：请先回 App 控制台授权麦克风")
            return
        }

        if (isListeningCustomer) {
            isListeningCustomer = false
            if (!isRecordingChinese) {
                recorder.stop()
                systemStt.stop()
            }
            updateLevelBar(0f)
            updateStatus("已暂停监听对方")
            refreshControlsUi()
            return
        }

        val settings = app.settingsRepository.current
        if (audioTranslator.canUseGeminiAudio(settings)) {
            isListeningCustomer = true
            refreshControlsUi()
            updateStatus("🎧 正在免提监听对方说话（自动断句中）...")
            recorder.startVadListening(
                onLevelUpdate = { level -> scope.launch { updateLevelBar(level) } },
                onSegmentReady = { wavBytes -> handleCustomerAudioSegment(wavBytes) },
                onError = { msg -> scope.launch {
                    isListeningCustomer = false
                    isRecordingChinese = false
                    refreshControlsUi()
                    updateStatus("⚠ $msg")
                } }
            )
        } else {
            // Fallback: Android SpeechRecognizer single-turn listen
            isListeningCustomer = true
            refreshControlsUi()
            updateStatus("🎧 正在通过系统语音识别听取对方（${SupportedLanguages.shortLabelFor(targetForeignLang)}）...")
            systemStt.startSingleRecognition(
                languageTag = targetForeignLang,
                onResult = { spokenText ->
                    isListeningCustomer = false
                    refreshControlsUi()
                    translateCustomerFallbackText(spokenText)
                },
                onError = { err ->
                    isListeningCustomer = false
                    refreshControlsUi()
                    updateStatus("⚠ $err")
                }
            )
        }
    }

    private fun toggleSpeakChineseReply() {
        if (!PermissionUtils.hasRecordAudioPermission(context)) {
            Toast.makeText(context, "请先在「WA商务实时翻译」控制台授予麦克风录音权限", Toast.LENGTH_LONG).show()
            updateStatus("缺少录音权限：请先回 App 控制台授权麦克风")
            return
        }

        val settings = app.settingsRepository.current
        if (!audioTranslator.canUseGeminiAudio(settings)) {
            // System STT fallback for Chinese speech
            isRecordingChinese = true
            refreshControlsUi()
            updateStatus("🎙 请直接说中文（系统识别中）...")
            systemStt.startSingleRecognition(
                languageTag = settings.nativeLanguage,
                onResult = { chineseText ->
                    isRecordingChinese = false
                    refreshControlsUi()
                    translateChineseTextToReplyCard(chineseText)
                },
                onError = { err ->
                    isRecordingChinese = false
                    refreshControlsUi()
                    updateStatus("⚠ $err")
                }
            )
            return
        }

        if (!isRecordingChinese) {
            ttsPlayer.stop()
            isRecordingChinese = true
            refreshControlsUi()
            updateStatus("🎙 正在录你的中文，说完再点一次「⏹ 说完了」...")
            recorder.startManualCapture(
                onLevelUpdate = { level -> scope.launch { updateLevelBar(level) } },
                onError = { msg ->
                    scope.launch {
                        isRecordingChinese = false
                        refreshControlsUi()
                        updateStatus("⚠ $msg")
                    }
                }
            )
        } else {
            isRecordingChinese = false
            refreshControlsUi()
            val wav = recorder.finishManualCapture(keepVadListening = isListeningCustomer)
            if (wav == null) {
                updateStatus("说话时间太短，请再试一次")
                return
            }
            handleUserReplyAudioSegment(wav)
        }
    }

    private fun handleCustomerAudioSegment(wavBytes: ByteArray) {
        scope.launch {
            if (!isShowing || !app.licenseManager.isUsableNow) return@launch
            val revision = subtitleRevision
            val language = targetForeignLang
            updateStatus("⚡ 正在听译对方刚才的话...")
            val settings = app.settingsRepository.current
            val result = audioTranslator.translateCustomerAudio(wavBytes, settings)
            if (!isShowing || revision != subtitleRevision || !app.licenseManager.isUsableNow ||
                language != targetForeignLang) return@launch
            result.fold(
                onSuccess = { audioRes ->
                    if (!audioRes.isNoise) {
                        val lang = audioRes.detectedLanguage
                        if (lang != "und" && !app.languageDetector.isSameLanguage(lang, settings.nativeLanguage)) {
                            app.settingsRepository.rememberContactLanguage(activeContactName, lang)
                            if (settings.replyTargetLanguage == SupportedLanguages.AUTO_FOLLOW_CONTACT) {
                                targetForeignLang = lang
                                refreshControlsUi()
                            }
                        }
                        appendSubtitleCard(
                            isCustomer = true,
                            langLabel = SupportedLanguages.shortLabelFor(lang),
                            primaryText = audioRes.translation,
                            secondaryText = audioRes.transcript,
                            speakLangCode = null
                        )
                    }
                    if (isListeningCustomer) {
                        updateStatus("🎧 正在免提监听对方说话...")
                    }
                },
                onFailure = { err ->
                    updateStatus("⚠ ${err.message ?: "听译失败"}")
                }
            )
        }
    }

    private fun handleUserReplyAudioSegment(wavBytes: ByteArray) {
        scope.launch {
            if (!isShowing || !app.licenseManager.isUsableNow) return@launch
            val revision = subtitleRevision
            val language = targetForeignLang
            updateStatus("⚡ 正在把你的中文翻成 ${SupportedLanguages.shortLabelFor(targetForeignLang)}...")
            val settings = app.settingsRepository.current
            val result = audioTranslator.translateUserReplyAudio(
                wavBytes = wavBytes,
                targetForeignLangCode = targetForeignLang,
                settings = settings
            )
            if (!isShowing || revision != subtitleRevision || !app.licenseManager.isUsableNow ||
                language != targetForeignLang) return@launch
            result.fold(
                onSuccess = { audioRes ->
                    if (audioRes.isNoise) {
                        updateStatus("未听清刚才说的中文，请再试一次")
                    } else {
                        appendSubtitleCard(
                            isCustomer = false,
                            langLabel = SupportedLanguages.shortLabelFor(targetForeignLang),
                            primaryText = audioRes.translation,
                            secondaryText = "我说：${audioRes.transcript}",
                            speakLangCode = targetForeignLang
                        )
                        if (autoSpeakReplies) {
                            val errHint = ttsPlayer.speakOrGetError(audioRes.translation, targetForeignLang)
                            if (errHint != null) updateStatus(errHint)
                        } else {
                            updateStatus("已生成外语提词（可照着念或点 🔊 朗读）")
                        }
                    }
                },
                onFailure = { err ->
                    updateStatus("⚠ ${err.message ?: "翻译失败"}")
                }
            )
        }
    }

    private fun translateCustomerFallbackText(spokenText: String) {
        scope.launch {
            if (!isShowing || !app.licenseManager.isUsableNow) return@launch
            val revision = subtitleRevision
            val language = targetForeignLang
            updateStatus("⚡ 正在翻译...")
            val res = app.translationManager.translateIncoming(spokenText, activeContactName)
            if (!isShowing || revision != subtitleRevision || !app.licenseManager.isUsableNow ||
                language != targetForeignLang) return@launch
            res.fold(
                onSuccess = { tr ->
                    val translated = tr?.translatedText ?: spokenText
                    val srcLang = tr?.detectedSourceLang ?: targetForeignLang
                    appendSubtitleCard(
                        isCustomer = true,
                        langLabel = SupportedLanguages.shortLabelFor(srcLang),
                        primaryText = translated,
                        secondaryText = spokenText,
                        speakLangCode = null
                    )
                    updateStatus("翻译完成（点「🎧 听对方」继续识别下一句）")
                },
                onFailure = { err -> updateStatus("⚠ ${err.message}") }
            )
        }
    }

    private fun submitTypedChineseReply() {
        val text = typingInput?.text?.toString()?.trim().orEmpty()
        if (text.isEmpty()) return
        typingInput?.setText("")
        setTypingBarVisible(false)
        translateChineseTextToReplyCard(text)
    }

    private fun translateChineseTextToReplyCard(chineseText: String) {
        scope.launch {
            if (!isShowing || !app.licenseManager.isUsableNow) return@launch
            val revision = subtitleRevision
            val language = targetForeignLang
            updateStatus("⚡ 正在翻译回复...")
            val res = app.translationManager.translateOutgoing(chineseText, targetForeignLang)
            if (!isShowing || revision != subtitleRevision || !app.licenseManager.isUsableNow ||
                language != targetForeignLang) return@launch
            res.fold(
                onSuccess = { tr ->
                    appendSubtitleCard(
                        isCustomer = false,
                        langLabel = SupportedLanguages.shortLabelFor(targetForeignLang),
                        primaryText = tr.translatedText,
                        secondaryText = "我说：$chineseText",
                        speakLangCode = targetForeignLang
                    )
                    if (autoSpeakReplies) {
                        val errHint = ttsPlayer.speakOrGetError(tr.translatedText, targetForeignLang)
                        if (errHint != null) updateStatus(errHint)
                    } else {
                        updateStatus("已生成外语提词（可照着念或点 🔊 朗读）")
                    }
                },
                onFailure = { err -> updateStatus("⚠ ${err.message ?: "翻译失败"}") }
            )
        }
    }

    private fun appendSubtitleCard(
        isCustomer: Boolean,
        langLabel: String,
        primaryText: String,
        secondaryText: String,
        speakLangCode: String?
    ) {
        val list = subtitleList ?: return
        emptyHintView?.visibility = View.GONE

        // Keep latest 25 turns so the panel stays snappy
        if (list.childCount > 26) {
            list.removeViewAt(1)
        }

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(10).toFloat()
                setColor(
                    if (isCustomer) Color.parseColor("#182B26") else Color.parseColor("#142838")
                )
                setStroke(
                    dp(1),
                    if (isCustomer) Color.parseColor("#2A6852") else Color.parseColor("#29638A")
                )
            }
            setPadding(dp(10), dp(7), dp(10), dp(7))
        }

        if (secondaryText.isNotBlank()) {
            val secTv = TextView(context).apply {
                text = if (isCustomer) "[$langLabel] $secondaryText" else secondaryText
                setTextColor(Color.parseColor("#90ABB0"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            }
            card.addView(secTv)
        }

        val mainRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(3), 0, 0)
        }

        val mainTv = TextView(context).apply {
            text = primaryText
            setTextColor(if (isCustomer) Color.WHITE else Color.parseColor("#B9F6CA"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isCustomer) 15f else 16f)
            setTypeface(typeface, Typeface.BOLD)
            setLineSpacing(0f, 1.12f)
        }
        mainRow.addView(mainTv, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        if (!speakLangCode.isNullOrBlank()) {
            val speakBtn = TextView(context).apply {
                text = "🔊 朗读"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                setTypeface(typeface, Typeface.BOLD)
                setPadding(dp(8), dp(4), dp(8), dp(4))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(8).toFloat()
                    setColor(Color.parseColor("#128C7E"))
                }
                setOnClickListener {
                    val errHint = ttsPlayer.speakOrGetError(primaryText, speakLangCode)
                    if (errHint != null) {
                        Toast.makeText(context, errHint, Toast.LENGTH_LONG).show()
                        updateStatus(errHint)
                    }
                }
            }
            mainRow.addView(
                speakBtn,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { leftMargin = dp(8) }
            )
        }

        card.addView(mainRow)

        list.addView(
            card,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(6) }
        )

        subtitleScroll?.post { subtitleScroll?.fullScroll(View.FOCUS_DOWN) }
    }

    private fun clearSubtitles() {
        subtitleRevision++
        val list = subtitleList ?: return
        list.removeAllViews()
        emptyHintView?.let {
            it.visibility = View.VISIBLE
            list.addView(it)
        }
    }

    private fun setTypingBarVisible(visible: Boolean) {
        val row = typingRow ?: return
        val params = windowParams ?: return
        val root = rootFrame ?: return

        row.visibility = if (visible) View.VISIBLE else View.GONE
        if (visible) {
            params.flags = params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
            runCatching { windowManager.updateViewLayout(root, params) }
            typingInput?.requestFocus()
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            typingInput?.postDelayed({
                imm?.showSoftInput(typingInput, InputMethodManager.SHOW_IMPLICIT)
            }, 120L)
        } else {
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            typingInput?.windowToken?.let { imm?.hideSoftInputFromWindow(it, 0) }
            params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
            runCatching { windowManager.updateViewLayout(root, params) }
        }
    }

    private fun setMinimized(minimized: Boolean) {
        isMinimized = minimized
        if (minimized) {
            setTypingBarVisible(false)
        }
        expandedPanel?.visibility = if (minimized) View.GONE else View.VISIBLE
        minimizedPill?.visibility = if (minimized) View.VISIBLE else View.GONE
        minimizedPill?.text = if (isListeningCustomer) "📞 听译中" else "📞 同传"
        onExpandedVisibilityChanged(isShowing && !minimized)
    }

    private fun cycleTargetLanguage() {
        val idx = quickLangCycle.indexOf(targetForeignLang)
        targetForeignLang = quickLangCycle[(idx + 1) % quickLangCycle.size]
        refreshControlsUi()
        updateStatus("已切换对方语种：${SupportedLanguages.displayNameFor(targetForeignLang)}")
    }

    private fun refreshControlsUi() {
        val short = SupportedLanguages.shortLabelFor(targetForeignLang)
        langButton?.text = "中⇄$short"
        minimizedPill?.text = if (isListeningCustomer) "📞 听译中" else "📞 同传"

        autoSpeakChip?.apply {
            text = if (autoSpeakReplies) "🔊 回复自动朗读：开" else "🔊 回复自动朗读：关"
            setTextColor(if (autoSpeakReplies) Color.parseColor("#25D366") else Color.parseColor("#A5BEB6"))
        }

        listenBtn?.apply {
            text = if (isListeningCustomer) "⏹ 停止听对方" else "🎧 听对方"
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(10).toFloat()
                setColor(
                    if (isListeningCustomer) Color.parseColor("#128C7E") else Color.parseColor("#1E3A34")
                )
            }
        }

        speakChineseBtn?.apply {
            text = if (isRecordingChinese) "⏹ 说完了" else "🎙 说中文→$short"
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(10).toFloat()
                setColor(
                    if (isRecordingChinese) Color.parseColor("#C62828") else Color.parseColor("#193347")
                )
            }
        }
    }

    private fun updateStatus(msg: String) {
        statusTextView?.text = msg
    }

    private fun updateLevelBar(normalized: Float) {
        val fill = levelFillView ?: return
        val parentWidth = (fill.parent as? View)?.width ?: return
        if (parentWidth <= 0) return
        val targetW = (parentWidth * normalized.coerceIn(0f, 1f)).toInt().coerceAtLeast(dp(2))
        val lp = fill.layoutParams
        if (lp.width != targetW) {
            lp.width = targetW
            fill.layoutParams = lp
        }
    }

    private fun createHeaderIconButton(label: String, onClick: () -> Unit): TextView {
        return TextView(context).apply {
            text = label
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#CFE2DC"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#25363E"))
            }
            setOnClickListener { onClick() }
        }
    }

    private fun createActionButton(label: String, bgHex: String, onClick: () -> Unit): TextView {
        return TextView(context).apply {
            text = label
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(dp(6), dp(9), dp(6), dp(9))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(10).toFloat()
                setColor(Color.parseColor(bgHex))
            }
            setOnClickListener { onClick() }
        }
    }

    private fun dp(value: Int): Int = (value * density).toInt().coerceAtLeast(1)
}
