package com.wabiz.translator.overlay

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.provider.Settings
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.wabiz.translator.data.BubbleOverlayItem
import com.wabiz.translator.data.OverlayTheme
import com.wabiz.translator.data.TranslatorSettings

/**
 * Renders bubble-anchored translation badges directly below foreign message bubbles
 * inside a single full-screen touch-passthrough overlay canvas.
 */
class BubbleOverlayManager(
    private val context: Context,
    private val preferAccessibilityOverlay: Boolean = false
) {
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val density = context.resources.displayMetrics.density

    private var rootOverlay: FrameLayout? = null
    private var viewportContainer: FrameLayout? = null
    private var isAttached = false

    fun render(
        items: List<BubbleOverlayItem>,
        viewportTop: Int,
        viewportBottom: Int,
        screenWidth: Int,
        settings: TranslatorSettings
    ) {
        if (!settings.enabled || items.isEmpty() || viewportBottom <= viewportTop) {
            hide()
            return
        }

        ensureAttached()
        val root = rootOverlay ?: return
        val viewport = viewportContainer ?: return

        root.visibility = View.VISIBLE

        val rootLoc = IntArray(2)
        root.getLocationOnScreen(rootLoc)
        val offsetX = rootLoc[0]
        val offsetY = rootLoc[1]

        val clippedTop = (viewportTop - offsetY).coerceAtLeast(0)
        val clippedHeight = (viewportBottom - viewportTop).coerceAtLeast(1)

        val vpParams = (viewport.layoutParams as? FrameLayout.LayoutParams)
            ?: FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, clippedHeight)
        vpParams.width = FrameLayout.LayoutParams.MATCH_PARENT
        vpParams.height = clippedHeight
        vpParams.topMargin = clippedTop
        viewport.layoutParams = vpParams
        viewport.clipChildren = true
        viewport.clipToPadding = true

        viewport.removeAllViews()

        val minHorizontalMargin = dp(10)
        val badgeGap = dp(2)
        val sortedItems = items.sortedBy { it.bounds.bottom }

        var lastIncomingBottom = Int.MIN_VALUE
        var lastOutgoingBottom = Int.MIN_VALUE

        for (item in sortedItems) {
            val displayText = when {
                !item.translatedText.isNullOrBlank() -> item.translatedText
                item.isLoading -> "翻译中..."
                !item.errorText.isNullOrBlank() -> "⚠ ${item.errorText}"
                else -> continue
            }

            val badgeView = buildBadgeView(
                text = displayText,
                sourceLangLabel = item.sourceLangLabel,
                isLoading = item.isLoading,
                isError = !item.errorText.isNullOrBlank() && item.translatedText.isNullOrBlank(),
                settings = settings
            )

            val maxBadgeWidth = (screenWidth * 0.78f).toInt()
                .coerceAtLeast(item.bounds.width().coerceAtMost(screenWidth - minHorizontalMargin * 2))

            badgeView.measure(
                View.MeasureSpec.makeMeasureSpec(maxBadgeWidth, View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            )
            val measuredW = badgeView.measuredWidth.coerceAtMost(maxBadgeWidth)
            val measuredH = badgeView.measuredHeight

            val rawLeft = if (item.isIncoming) {
                (item.bounds.left - offsetX).coerceIn(
                    minHorizontalMargin,
                    (screenWidth - measuredW - minHorizontalMargin).coerceAtLeast(minHorizontalMargin)
                )
            } else {
                (item.bounds.right - offsetX - measuredW).coerceIn(
                    minHorizontalMargin,
                    (screenWidth - measuredW - minHorizontalMargin).coerceAtLeast(minHorizontalMargin)
                )
            }

            var relativeTop = (item.bounds.bottom - viewportTop) + badgeGap
            // Prevent vertical collision with the immediately preceding badge on the same side
            val prevBottom = if (item.isIncoming) lastIncomingBottom else lastOutgoingBottom
            if (relativeTop < prevBottom + dp(2)) {
                relativeTop = prevBottom + dp(2)
            }

            // Skip badges that fall completely outside the chat viewport
            if (relativeTop >= clippedHeight - dp(6) || relativeTop + measuredH <= 0) {
                continue
            }

            if (item.isIncoming) {
                lastIncomingBottom = relativeTop + measuredH
            } else {
                lastOutgoingBottom = relativeTop + measuredH
            }

            val lp = FrameLayout.LayoutParams(measuredW, FrameLayout.LayoutParams.WRAP_CONTENT).apply {
                leftMargin = rawLeft
                topMargin = relativeTop
            }
            viewport.addView(badgeView, lp)
        }
    }

    fun hide() {
        rootOverlay?.visibility = View.GONE
        viewportContainer?.removeAllViews()
    }

    fun destroy() {
        if (isAttached && rootOverlay != null) {
            runCatching { windowManager.removeViewImmediate(rootOverlay) }
        }
        rootOverlay = null
        viewportContainer = null
        isAttached = false
    }

    private fun ensureAttached() {
        if (isAttached && rootOverlay != null) return

        val overlayType = resolveOverlayWindowType() ?: return

        val root = FrameLayout(context).apply {
            setBackgroundColor(Color.TRANSPARENT)
            isClickable = false
            isFocusable = false
        }
        val viewport = FrameLayout(context).apply {
            setBackgroundColor(Color.TRANSPARENT)
            clipChildren = true
            clipToPadding = true
        }
        root.addView(
            viewport,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        runCatching {
            windowManager.addView(root, params)
            rootOverlay = root
            viewportContainer = viewport
            isAttached = true
        }
    }

    private fun resolveOverlayWindowType(): Int? {
        return when {
            preferAccessibilityOverlay -> WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
            Settings.canDrawOverlays(context) -> WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else -> WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        }
    }

    private fun buildBadgeView(
        text: String,
        sourceLangLabel: String?,
        isLoading: Boolean,
        isError: Boolean,
        settings: TranslatorSettings
    ): View {
        val isDark = settings.overlayTheme == OverlayTheme.DARK_GLASS
        val bgBaseColor = when {
            isError -> if (isDark) Color.parseColor("#3B1F22") else Color.parseColor("#FFF0F0")
            isDark -> Color.parseColor("#18252C")
            else -> Color.parseColor("#EDF9F0")
        }
        val strokeColor = when {
            isError -> Color.parseColor("#E57373")
            isDark -> Color.parseColor("#2E5348")
            else -> Color.parseColor("#A5DFB9")
        }
        val accentColor = when {
            isError -> Color.parseColor("#EF5350")
            isDark -> Color.parseColor("#25D366")
            else -> Color.parseColor("#128C7E")
        }
        val textColor = when {
            isError -> if (isDark) Color.parseColor("#FFCDD2") else Color.parseColor("#B71C1C")
            isLoading -> if (isDark) Color.parseColor("#9EB5AD") else Color.parseColor("#546E63")
            isDark -> Color.parseColor("#F1F7F4")
            else -> Color.parseColor("#132A20")
        }

        val alphaInt = (settings.overlayAlpha.coerceIn(0.65f, 1.0f) * 255).toInt()
        val bgColorWithAlpha = Color.argb(
            alphaInt,
            Color.red(bgBaseColor),
            Color.green(bgBaseColor),
            Color.blue(bgBaseColor)
        )

        val background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(8).toFloat()
            setColor(bgColorWithAlpha)
            setStroke(dp(1), strokeColor)
        }

        val container = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            this.background = background
            setPadding(dp(7), dp(4), dp(9), dp(4))
            elevation = dp(2).toFloat()
        }

        // Left WhatsApp green accent bar
        val accentBar = View(context).apply {
            val barBg = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(2).toFloat()
                setColor(accentColor)
            }
            this.background = barBg
        }
        container.addView(
            accentBar,
            LinearLayout.LayoutParams(dp(3), LinearLayout.LayoutParams.MATCH_PARENT).apply {
                rightMargin = dp(6)
                topMargin = dp(1)
                bottomMargin = dp(1)
            }
        )

        val textColumn = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }

        val finalDisplay = if (!sourceLangLabel.isNullOrBlank() && !isLoading && !isError) {
            "[$sourceLangLabel] $text"
        } else {
            text
        }

        val tv = TextView(context).apply {
            this.text = finalDisplay
            setTextColor(textColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, settings.overlayFontSizeSp)
            if (isLoading) {
                setTypeface(typeface, Typeface.ITALIC)
            }
            maxLines = 4
            ellipsize = TextUtils.TruncateAt.END
            setLineSpacing(0f, 1.08f)
        }
        textColumn.addView(tv)
        container.addView(textColumn)

        return container
    }

    private fun dp(value: Int): Int = (value * density).toInt().coerceAtLeast(1)
}
