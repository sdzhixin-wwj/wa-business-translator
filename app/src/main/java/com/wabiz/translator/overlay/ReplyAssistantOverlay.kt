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
import com.wabiz.translator.data.SupportedLanguages
import com.wabiz.translator.data.TranslatorSettings
import kotlin.math.abs

/**
 * Compact draggable floating bar anchored near the WhatsApp Business composer:
 * - 1-tap translate typed Chinese -> customer's foreign language and fill back into composer
 * - 1-tap revert back to original Chinese text if user wants to tweak wording
 * - Quick menu to switch target language, toggle ML Kit / LLM engine, or pause live overlays
 */
class ReplyAssistantOverlay(
    private val context: Context,
    private val onTranslateInputClick: () -> Unit,
    private val onRevertOriginalClick: () -> Unit,
    private val onSelectTargetLanguage: (String) -> Unit,
    private val onToggleEngine: () -> Unit,
    private val onToggleEnabled: () -> Unit
) {
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val density = context.resources.displayMetrics.density

    private var rootContainer: LinearLayout? = null
    private var translateButton: TextView? = null
    private var revertButton: TextView? = null
    private var menuButton: TextView? = null
    private var quickMenuContainer: LinearLayout? = null
    private var windowParams: WindowManager.LayoutParams? = null

    private var isAttached = false
    private var isTranslating = false
    private var hasRevertBackup = false
    private var userDraggedPosition = false
    private var currentTargetLangCode: String = "en"
    private var currentSettings: TranslatorSettings = TranslatorSettings()

    fun showOrUpdate(
        inputBounds: Rect?,
        resolvedTargetLang: String,
        settings: TranslatorSettings,
        canRevert: Boolean
    ) {
        currentTargetLangCode = resolvedTargetLang
        currentSettings = settings
        hasRevertBackup = canRevert

        ensureAttached()
        val root = rootContainer ?: return
        root.visibility = View.VISIBLE

        updateButtonLabels()

        // Auto-position cleanly right above the WhatsApp composer bar unless user dragged it manually
        if (!userDraggedPosition && inputBounds != null && windowParams != null) {
            val screenWidth = context.resources.displayMetrics.widthPixels
            val desiredX = (screenWidth - dp(156)).coerceAtLeast(dp(12))
            val desiredY = (inputBounds.top - dp(48)).coerceAtLeast(dp(96))
            if (abs(windowParams!!.y - desiredY) > dp(12)) {
                windowParams!!.x = desiredX
                windowParams!!.y = desiredY
                runCatching { windowManager.updateViewLayout(root, windowParams) }
            }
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
        translateButton = null
        revertButton = null
        menuButton = null
        quickMenuContainer = null
        windowParams = null
        isAttached = false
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

        // Expandable quick menu (sits above the pill when opened)
        val menuPanel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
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
            LinearLayout.LayoutParams(dp(196), LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(6)
            }
        )
        quickMenuContainer = menuPanel

        // Main compact horizontal pill
        val pillBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(20).toFloat()
                setColor(Color.parseColor("#EE075E54"))
                setStroke(dp(1), Color.parseColor("#25D366"))
            }
            setPadding(dp(6), dp(5), dp(6), dp(5))
            elevation = dp(5).toFloat()
        }

        val revertBtn = TextView(context).apply {
            text = "撤回"
            setTextColor(Color.parseColor("#E0F2F1"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setPadding(dp(7), dp(3), dp(7), dp(3))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(12).toFloat()
                setColor(Color.parseColor("#33FFFFFF"))
            }
            visibility = View.GONE
            setOnClickListener {
                closeQuickMenu()
                onRevertOriginalClick()
            }
        }
        pillBar.addView(
            revertBtn,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                rightMargin = dp(4)
            }
        )
        revertButton = revertBtn

        val mainBtn = TextView(context).apply {
            text = "译→EN"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(dp(8), dp(3), dp(8), dp(3))
        }
        pillBar.addView(mainBtn)
        translateButton = mainBtn

        val divider = View(context).apply {
            setBackgroundColor(Color.parseColor("#44FFFFFF"))
        }
        pillBar.addView(
            divider,
            LinearLayout.LayoutParams(dp(1), dp(16)).apply {
                leftMargin = dp(2)
                rightMargin = dp(2)
            }
        )

        val settingsBtn = TextView(context).apply {
            text = "切换"
            setTextColor(Color.parseColor("#C8F7D6"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setPadding(dp(6), dp(3), dp(6), dp(3))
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
            gravity = Gravity.TOP or Gravity.START
            x = (screenWidth - dp(156)).coerceAtLeast(dp(12))
            y = (screenHeight * 0.68f).toInt()
        }

        // Allow smooth dragging on the main button while distinguishing taps from drags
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
                        params.x = (initialX + dx).coerceIn(dp(6), screenWidth - dp(80))
                        params.y = (initialY + dy).coerceIn(dp(60), screenHeight - dp(80))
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

    private fun updateButtonLabels() {
        val shortTarget = SupportedLanguages.shortLabelFor(currentTargetLangCode)
        translateButton?.text = when {
            isTranslating -> "翻译中..."
            else -> "译→$shortTarget"
        }
        revertButton?.visibility = if (hasRevertBackup && !isTranslating) View.VISIBLE else View.GONE
        menuButton?.text = if (currentSettings.enabled) "切换" else "已暂停"
    }

    private fun toggleQuickMenu() {
        val menu = quickMenuContainer ?: return
        if (menu.visibility == View.VISIBLE) {
            closeQuickMenu()
            return
        }
        rebuildQuickMenu(menu)
        menu.visibility = View.VISIBLE
    }

    private fun closeQuickMenu() {
        quickMenuContainer?.visibility = View.GONE
    }

    private fun rebuildQuickMenu(menu: LinearLayout) {
        menu.removeAllViews()

        // 1. Toggle bubble live translation
        menu.addView(
            createMenuItem(
                label = if (currentSettings.enabled) "⏸ 暂停气泡实时翻译" else "▶ 恢复气泡实时翻译",
                highlight = !currentSettings.enabled
            ) {
                closeQuickMenu()
                onToggleEnabled()
            }
        )

        // 2. Toggle Engine (ML Kit <-> LLM API)
        val engineLabel = if (currentSettings.engineType == EngineType.ML_KIT) {
            "⚡ 当前: 离线翻译 (点此切大模型)"
        } else {
            "🤖 当前: 大模型API (点此切离线)"
        }
        menu.addView(
            createMenuItem(label = engineLabel, highlight = false) {
                closeQuickMenu()
                onToggleEngine()
            }
        )

        // Divider + Language section header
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
        menu.addView(scrollView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(170)))
    }

    private fun createMenuItem(label: String, highlight: Boolean, onClick: () -> Unit): TextView {
        return TextView(context).apply {
            text = label
            setTextColor(if (highlight) Color.parseColor("#25D366") else Color.parseColor("#ECF4F1"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            if (highlight) setTypeface(typeface, Typeface.BOLD)
            setPadding(dp(6), dp(6), dp(6), dp(6))
            setOnClickListener { onClick() }
        }
    }

    private fun dp(value: Int): Int = (value * density).toInt().coerceAtLeast(1)
}
