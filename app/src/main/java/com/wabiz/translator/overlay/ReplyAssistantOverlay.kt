package com.wabiz.translator.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.wabiz.translator.data.EngineType
import com.wabiz.translator.data.OverlayDisplayMode
import com.wabiz.translator.data.SupportedLanguages
import com.wabiz.translator.data.TranslatorSettings
import kotlin.math.abs

/**
 * Compact draggable floating bar anchored neatly just above the bottom-right WhatsApp composer:
 * - 1-tap "原文/看译" toggle to instantly peek at original foreign bubbles
 * - 1-tap "译→XX" to translate typed Chinese -> customer language and fill back into composer
 * - 1-tap "撤回" to revert back to original Chinese text
 * - Quick menu to switch target language, toggle engine, switch display mode, or reset position
 */
class ReplyAssistantOverlay(
    private val context: Context,
    private val onTranslateInputClick: () -> Unit,
    private val onRevertOriginalClick: () -> Unit,
    private val onTogglePeekOriginalClick: () -> Unit,
    private val onSelectTargetLanguage: (String) -> Unit,
    private val onToggleEngine: () -> Unit,
    private val onToggleDisplayMode: () -> Unit,
    private val onOpenCallTranslator: () -> Unit,
    private val onToggleEnabled: () -> Unit,
    private val onMenuVisibilityChanged: (Boolean) -> Unit = {}
) {
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val density = context.resources.displayMetrics.density

    private var rootContainer: LinearLayout? = null
    private var pillBarView: LinearLayout? = null
    private var peekOriginalButton: TextView? = null
    private var translateButton: TextView? = null
    private var revertButton: TextView? = null
    private var menuButton: TextView? = null
    private var quickMenuContainer: LinearLayout? = null
    private var windowParams: WindowManager.LayoutParams? = null

    private var isAttached = false
    private var isTranslating = false
    private var isPeekingOriginal = false
    private var hasRevertBackup = false
    private var userDraggedPosition = false
    private var preMenuY: Int? = null
    private var lastInputBounds: Rect? = null
    private var currentTargetLangCode: String = "en"
    private var currentSettings: TranslatorSettings = TranslatorSettings()

    val isQuickMenuOpen: Boolean
        get() = quickMenuContainer?.visibility == View.VISIBLE

    fun showOrUpdate(
        inputBounds: Rect?,
        resolvedTargetLang: String,
        settings: TranslatorSettings,
        canRevert: Boolean,
        peekingOriginal: Boolean
    ) {
        currentTargetLangCode = resolvedTargetLang
        currentSettings = settings
        hasRevertBackup = canRevert
        isPeekingOriginal = peekingOriginal
        if (inputBounds != null) {
            lastInputBounds = Rect(inputBounds)
        }

        ensureAttached()
        val root = rootContainer ?: return
        root.visibility = View.VISIBLE

        updateButtonLabels()

        // Always dock cleanly just above the bottom-right of WhatsApp composer (unless user manually dragged it)
        if (!userDraggedPosition && lastInputBounds != null && quickMenuContainer?.visibility != View.VISIBLE) {
            dockAboveComposer(lastInputBounds!!)
        }
    }

    fun setTranslatingState(translating: Boolean) {
        isTranslating = translating
        updateButtonLabels()
    }

    fun setCanRevert(canRevert: Boolean) {
        hasRevertBackup = canRevert
        updateButtonLabels()
    }

    fun showToast(message: String) {
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }

    fun hide() {
        closeQuickMenu()
        rootContainer?.visibility = View.GONE
    }

    fun destroy() {
        if (isAttached && rootContainer != null) {
            runCatching { windowManager.removeViewImmediate(rootContainer) }
        }
        rootContainer = null
        pillBarView = null
        peekOriginalButton = null
        translateButton = null
        revertButton = null
        menuButton = null
        quickMenuContainer = null
        windowParams = null
        isAttached = false
    }

    private fun dockAboveComposer(inputBounds: Rect) {
        val root = rootContainer ?: return
        val params = windowParams ?: return
        val pill = pillBarView ?: return

        pill.measure(
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        val pillH = pill.measuredHeight.coerceAtLeast(dp(30))
        val screenHeight = context.resources.displayMetrics.heightPixels

        val desiredX = dp(8) // Right margin because Gravity is TOP | END
        val desiredY = (inputBounds.top - pillH - dp(6))
            .coerceIn(dp(80), (screenHeight - pillH - dp(56)).coerceAtLeast(dp(80)))

        if (params.x != desiredX || abs(params.y - desiredY) > dp(4)) {
            params.x = desiredX
            params.y = desiredY
            runCatching { windowManager.updateViewLayout(root, params) }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun ensureAttached() {
        if (isAttached && rootContainer != null) return

        val overlayType = if (Settings.canDrawOverlays(context)) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        }

        val outerColumn = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.END
        }

        val menuPanel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            isClickable = true
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(12).toFloat()
                setColor(Color.parseColor("#F517242A"))
                setStroke(dp(1), Color.parseColor("#2E5348"))
            }
            setPadding(dp(10), dp(8), dp(10), dp(8))
            elevation = dp(6).toFloat()
        }
        outerColumn.addView(
            menuPanel,
            LinearLayout.LayoutParams(dp(208), LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(6)
            }
        )
        quickMenuContainer = menuPanel

        // Slim, non-intrusive pill bar
        val pillBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(18).toFloat()
                setColor(Color.parseColor("#DC075E54"))
                setStroke(dp(1), Color.parseColor("#8825D366"))
            }
            setPadding(dp(5), dp(3), dp(5), dp(3))
            elevation = dp(4).toFloat()
        }
        pillBarView = pillBar

        // 1-tap Peek Original / Show Translation button
        val peekBtn = TextView(context).apply {
            text = "原文"
            setTextColor(Color.parseColor("#D8F5E5"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setPadding(dp(6), dp(2), dp(6), dp(2))
            setOnClickListener {
                closeQuickMenu()
                onTogglePeekOriginalClick()
            }
        }
        pillBar.addView(peekBtn)
        peekOriginalButton = peekBtn

        pillBar.addView(createVerticalDivider())

        val revertBtn = TextView(context).apply {
            text = "撤回"
            setTextColor(Color.parseColor("#FFE082"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setPadding(dp(6), dp(2), dp(6), dp(2))
            visibility = View.GONE
            setOnClickListener {
                closeQuickMenu()
                onRevertOriginalClick()
            }
        }
        pillBar.addView(revertBtn)
        revertButton = revertBtn

        val mainBtn = TextView(context).apply {
            text = "译→EN"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(dp(7), dp(2), dp(7), dp(2))
        }
        pillBar.addView(mainBtn)
        translateButton = mainBtn

        pillBar.addView(createVerticalDivider())

        val settingsBtn = TextView(context).apply {
            text = "⚙"
            setTextColor(Color.parseColor("#C8F7D6"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(dp(5), dp(2), dp(5), dp(2))
            setOnClickListener { toggleQuickMenu() }
        }
        pillBar.addView(settingsBtn)
        menuButton = settingsBtn

        outerColumn.addView(pillBar)

        val screenWidth = context.resources.displayMetrics.widthPixels
        val screenHeight = context.resources.displayMetrics.heightPixels

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            // Anchor to TOP | END so x represents right margin (prevents jumping when width changes)
            gravity = Gravity.TOP or Gravity.END
            x = dp(8)
            y = (screenHeight * 0.82f).toInt()
        }

        // Tap anywhere outside the popup menu (or empty area beside the pill) to dismiss it
        outerColumn.setOnTouchListener { _, event ->
            if (isQuickMenuOpen &&
                (event.action == MotionEvent.ACTION_OUTSIDE || event.action == MotionEvent.ACTION_DOWN)
            ) {
                closeQuickMenu()
                true
            } else {
                false
            }
        }

        // Smooth dragging on the main button
        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        var isDragging = false

        mainBtn.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    isDragging = false
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - initialTouchX).toInt()
                    val dy = (event.rawY - initialTouchY).toInt()
                    if (abs(dx) > dp(6) || abs(dy) > dp(6)) {
                        isDragging = true
                        userDraggedPosition = true
                        // Gravity.END: dragging right decreases right-margin x
                        params.x = (initialX - dx).coerceIn(dp(4), screenWidth - dp(90))
                        params.y = (initialY + dy).coerceIn(dp(60), screenHeight - dp(60))
                        runCatching { windowManager.updateViewLayout(outerColumn, params) }
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    if (!isDragging && !isTranslating) {
                        closeQuickMenu()
                        onTranslateInputClick()
                    }
                    true
                }

                else -> false
            }
        }

        runCatching {
            windowManager.addView(outerColumn, params)
            rootContainer = outerColumn
            windowParams = params
            isAttached = true
        }
    }

    private fun createVerticalDivider(): View {
        return View(context).apply {
            setBackgroundColor(Color.parseColor("#44FFFFFF"))
            layoutParams = LinearLayout.LayoutParams(dp(1), dp(13)).apply {
                leftMargin = dp(2)
                rightMargin = dp(2)
            }
        }
    }

    private fun updateButtonLabels() {
        val shortTarget = SupportedLanguages.shortLabelFor(currentTargetLangCode)
        translateButton?.text = when {
            isTranslating -> "翻译中..."
            else -> "译→$shortTarget"
        }
        revertButton?.visibility = if (hasRevertBackup && !isTranslating) View.VISIBLE else View.GONE

        peekOriginalButton?.apply {
            text = when {
                !currentSettings.enabled -> "已暂停"
                isPeekingOriginal -> "看译"
                else -> "原文"
            }
            setTextColor(
                if (isPeekingOriginal || !currentSettings.enabled) {
                    Color.parseColor("#FFE082")
                } else {
                    Color.parseColor("#D8F5E5")
                }
            )
        }
    }

    private fun toggleQuickMenu() {
        val menu = quickMenuContainer ?: return
        if (menu.visibility == View.VISIBLE) {
            closeQuickMenu()
            return
        }
        rebuildQuickMenu(menu)
        menu.visibility = View.VISIBLE
        onMenuVisibilityChanged(true)

        // Shift window up so menu opens upward cleanly without covering the input bar
        val root = rootContainer ?: return
        val params = windowParams ?: return
        preMenuY = params.y
        menu.measure(
            View.MeasureSpec.makeMeasureSpec(dp(208), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        val menuH = menu.measuredHeight + dp(6)
        params.y = (params.y - menuH).coerceAtLeast(dp(64))
        params.flags = params.flags or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
        runCatching { windowManager.updateViewLayout(root, params) }
    }

    private fun closeQuickMenu() {
        val menu = quickMenuContainer ?: return
        if (menu.visibility != View.VISIBLE) return
        menu.visibility = View.GONE

        val root = rootContainer
        val params = windowParams
        if (root != null && params != null) {
            params.flags = params.flags and WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH.inv()
            val savedY = preMenuY
            preMenuY = null
            if (!userDraggedPosition && lastInputBounds != null) {
                runCatching { windowManager.updateViewLayout(root, params) }
                dockAboveComposer(lastInputBounds!!)
            } else {
                if (savedY != null) params.y = savedY
                runCatching { windowManager.updateViewLayout(root, params) }
            }
        }
        onMenuVisibilityChanged(false)
    }

    private fun rebuildQuickMenu(menu: LinearLayout) {
        menu.removeAllViews()

        menu.addView(
            createMenuItem(
                label = "📞 打开实时通话翻译浮窗",
                highlight = true
            ) {
                closeQuickMenu()
                onOpenCallTranslator()
            }
        )

        menu.addView(
            createMenuItem(
                label = if (currentSettings.enabled) "⏸ 暂停自动翻译" else "▶ 恢复自动翻译",
                highlight = !currentSettings.enabled
            ) {
                closeQuickMenu()
                onToggleEnabled()
            }
        )

        val modeLabel = if (currentSettings.overlayDisplayMode == OverlayDisplayMode.IN_PLACE_COVER) {
            "📐 显示: 原位覆盖 (点此切气泡下方)"
        } else {
            "📐 显示: 气泡下方 (点此切原位覆盖)"
        }
        menu.addView(
            createMenuItem(label = modeLabel, highlight = false) {
                closeQuickMenu()
                onToggleDisplayMode()
            }
        )

        val engineLabel = if (currentSettings.engineType == EngineType.ML_KIT) {
            "⚡ 引擎: 离线 ML Kit (切大模型)"
        } else {
            "🤖 引擎: 大模型 API (切离线)"
        }
        menu.addView(
            createMenuItem(label = engineLabel, highlight = false) {
                closeQuickMenu()
                onToggleEngine()
            }
        )

        if (userDraggedPosition) {
            menu.addView(
                createMenuItem(label = "📍 重置悬浮条回输入框上方", highlight = true) {
                    userDraggedPosition = false
                    closeQuickMenu()
                    lastInputBounds?.let { dockAboveComposer(it) }
                }
            )
        }

        menu.addView(
            TextView(context).apply {
                text = "回复翻译目标语言："
                setTextColor(Color.parseColor("#8CA69E"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                setPadding(dp(4), dp(6), dp(4), dp(4))
            }
        )

        val scrollView = ScrollView(context)
        val langList = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }

        val quickLangs = listOf(
            SupportedLanguages.AUTO_FOLLOW_CONTACT to "自动跟随当前客户语言",
            "en" to "英语 (EN)",
            "es" to "西班牙语 (ES)",
            "fr" to "法语 (FR)",
            "de" to "德语 (DE)",
            "pt" to "葡萄牙语 (PT)",
            "ar" to "阿拉伯语 (AR)",
            "ru" to "俄语 (RU)",
            "ja" to "日语 (JA)",
            "ko" to "韩语 (KO)",
            "vi" to "越南语 (VI)",
            "th" to "泰语 (TH)",
            "id" to "印尼语 (ID)"
        )

        for ((code, name) in quickLangs) {
            val selected = currentSettings.replyTargetLanguage == code
            langList.addView(
                createMenuItem(
                    label = if (selected) "✓ $name" else name,
                    highlight = selected
                ) {
                    closeQuickMenu()
                    onSelectTargetLanguage(code)
                }
            )
        }

        scrollView.addView(langList)
        menu.addView(scrollView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(156)))
    }

    private fun createMenuItem(label: String, highlight: Boolean, onClick: () -> Unit): TextView {
        return TextView(context).apply {
            text = label
            setTextColor(if (highlight) Color.parseColor("#25D366") else Color.parseColor("#ECF4F1"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            if (highlight) setTypeface(typeface, Typeface.BOLD)
            setPadding(dp(6), dp(5), dp(6), dp(5))
            setOnClickListener { onClick() }
        }
    }

    private fun dp(value: Int): Int = (value * density).toInt().coerceAtLeast(1)
}
