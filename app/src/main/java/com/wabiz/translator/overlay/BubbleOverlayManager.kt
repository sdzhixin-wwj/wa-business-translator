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
import com.wabiz.translator.data.OverlayDisplayMode
import com.wabiz.translator.data.OverlayTheme
import com.wabiz.translator.data.TranslatorSettings

/**
 * Renders translation cards inside a single full-screen touch-passthrough overlay canvas.
 * Supports:
 * 1. IN_PLACE_COVER (default): cleanly covers the original foreign text bubble in-place so
 *    adjacent messages are NEVER overlapped.
 * 2. BELOW_BUBBLE: renders compact translation badge directly beneath the original bubble.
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
    private var lastRenderSignature: String? = null

    fun render(
        items: List<BubbleOverlayItem>,
        viewportTop: Int,
        viewportBottom: Int,
        screenWidth: Int,
        settings: TranslatorSettings,
        animateFadeIn: Boolean = false
    ) {
        if (!settings.enabled || items.isEmpty() || viewportBottom <= viewportTop) {
            hide()
            return
        }

        ensureAttached()
        val root = rootOverlay ?: return
        val viewport = viewportContainer ?: return

        val sortedItems = items.sortedBy { it.bounds.top }
        val signature = buildRenderSignature(sortedItems, viewportTop, viewportBottom, settings)
        if (!animateFadeIn && root.visibility == View.VISIBLE && signature == lastRenderSignature) {
            // Static jitter lock: skip redundant redraw when positions and texts haven't meaningfully changed
            return
        }
        lastRenderSignature = signature

        val wasHidden = root.visibility != View.VISIBLE
        root.visibility = View.VISIBLE
        if (animateFadeIn || wasHidden) {
            root.animate().cancel()
            root.alpha = 0f
            root.animate().alpha(1f).setDuration(90L).start()
        } else {
            root.alpha = 1f
        }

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

        val isInPlace = settings.overlayDisplayMode == OverlayDisplayMode.IN_PLACE_COVER
        val minHorizontalMargin = dp(8)

        var lastIncomingBottom = Int.MIN_VALUE
        var lastOutgoingBottom = Int.MIN_VALUE

        for (index in sortedItems.indices) {
            val item = sortedItems[index]
            val displayText = when {
                !item.translatedText.isNullOrBlank() -> item.translatedText
                item.isLoading -> "翻译中..."
                !item.errorText.isNullOrBlank() -> "⚠ ${item.errorText}"
                else -> continue
            }

            // Look ahead at the next bubble's top so we never spill over into the next message
            val nextBubbleTop = sortedItems.getOrNull(index + 1)?.bounds?.top
            val availableHeightPx = if (isInPlace && nextBubbleTop != null) {
                (nextBubbleTop - item.bounds.top - dp(4)).coerceAtLeast(item.bounds.height() + dp(4))
            } else {
                Int.MAX_VALUE
            }

            val badgeView = buildBadgeView(
                text = displayText,
                sourceLangLabel = item.sourceLangLabel,
                isLoading = item.isLoading,
                isError = !item.errorText.isNullOrBlank() && item.translatedText.isNullOrBlank(),
                isInPlace = isInPlace,
                minHeightPx = if (isInPlace) item.bounds.height() + dp(4) else 0,
                settings = settings
            )

            val maxBadgeWidth = if (isInPlace) {
                maxOf(item.bounds.width() + dp(12), (screenWidth * 0.72f).toInt())
                    .coerceAtMost(screenWidth - minHorizontalMargin * 2)
            } else {
                (screenWidth * 0.78f).toInt()
                    .coerceAtLeast(item.bounds.width().coerceAtMost(screenWidth - minHorizontalMargin * 2))
            }

            badgeView.measure(
                View.MeasureSpec.makeMeasureSpec(maxBadgeWidth, View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            )

            val targetWidth = if (isInPlace) {
                maxOf(badgeView.measuredWidth, item.bounds.width() + dp(8))
                    .coerceAtMost(maxBadgeWidth)
            } else {
                badgeView.measuredWidth.coerceAtMost(maxBadgeWidth)
            }

            // Re-measure with exact width if widened to cover original bubble
            badgeView.measure(
                View.MeasureSpec.makeMeasureSpec(targetWidth, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            )
            val measuredH = badgeView.measuredHeight.coerceAtMost(availableHeightPx)

            val rawLeft = if (item.isIncoming) {
                val baseLeft = if (isInPlace) item.bounds.left - offsetX - dp(4) else item.bounds.left - offsetX
                baseLeft.coerceIn(
                    minHorizontalMargin,
                    (screenWidth - targetWidth - minHorizontalMargin).coerceAtLeast(minHorizontalMargin)
                )
            } else {
                val baseRight = if (isInPlace) item.bounds.right - offsetX + dp(4) else item.bounds.right - offsetX
                (baseRight - targetWidth).coerceIn(
                    minHorizontalMargin,
                    (screenWidth - targetWidth - minHorizontalMargin).coerceAtLeast(minHorizontalMargin)
                )
            }

            var relativeTop = if (isInPlace) {
                (item.bounds.top - viewportTop) - dp(2)
            } else {
                (item.bounds.bottom - viewportTop) + dp(2)
            }

            val prevBottom = if (item.isIncoming) lastIncomingBottom else lastOutgoingBottom
            if (!isInPlace && relativeTop < prevBottom + dp(2)) {
                relativeTop = prevBottom + dp(2)
            } else if (isInPlace && relativeTop < prevBottom) {
                relativeTop = prevBottom
            }

            // Skip badges completely outside chat viewport
            if (relativeTop >= clippedHeight - dp(4) || relativeTop + measuredH <= 0) {
                continue
            }

            if (item.isIncoming) {
                lastIncomingBottom = relativeTop + measuredH
            } else {
                lastOutgoingBottom = relativeTop + measuredH
            }

            val lp = FrameLayout.LayoutParams(
                targetWidth,
                if (measuredH < badgeView.measuredHeight) measuredH else FrameLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                leftMargin = rawLeft
                topMargin = relativeTop
            }
            viewport.addView(badgeView, lp)
        }
    }

    /**
     * Immediately hides overlays while the chat RecyclerView is actively scrolling,
     * eliminating floating/drifting stale bubbles.
     */
    fun hideForScroll() {
        lastRenderSignature = null
        rootOverlay?.let {
            it.animate().cancel()
            it.visibility = View.GONE
        }
    }

    fun hide() {
        lastRenderSignature = null
        rootOverlay?.let {
            it.animate().cancel()
            it.visibility = View.GONE
        }
        viewportContainer?.removeAllViews()
    }

    private fun buildRenderSignature(
        sortedItems: List<BubbleOverlayItem>,
        viewportTop: Int,
        viewportBottom: Int,
        settings: TranslatorSettings
    ): String {
        val sb = StringBuilder(256)
        sb.append(viewportTop / 3).append('|').append(viewportBottom / 3).append('|')
        sb.append(settings.overlayDisplayMode.ordinal).append('|')
        sb.append(settings.overlayTheme.ordinal).append('|')
        sb.append(settings.overlayFontSizeSp).append('|')
        sb.append(settings.overlayAlpha).append(';')
        for (item in sortedItems) {
            // Quantize bounds by 3px so sub-pixel jitter does not trigger unnecessary redraws
            sb.append(item.bounds.left / 3).append(',')
                .append(item.bounds.top / 3).append(',')
                .append(item.bounds.right / 3).append(',')
                .append(item.bounds.bottom / 3).append(',')
                .append(item.isLoading).append(',')
                .append(item.translatedText.hashCode()).append(',')
                .append(item.errorText.hashCode()).append(';')
        }
        return sb.toString()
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
        isInPlace: Boolean,
        minHeightPx: Int,
        settings: TranslatorSettings
    ): View {
        val isDark = settings.overlayTheme == OverlayTheme.DARK_GLASS
        val bgBaseColor = when {
            isError -> if (isDark) Color.parseColor("#3B1F22") else Color.parseColor("#FFF0F0")
            isDark -> Color.parseColor("#1C2B33")
            isInPlace -> Color.parseColor("#F7FCF8")
            else -> Color.parseColor("#EDF9F0")
        }
        val strokeColor = when {
            isError -> Color.parseColor("#E57373")
            isDark -> Color.parseColor("#2E5348")
            else -> Color.parseColor("#BCE6CA")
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
            else -> Color.parseColor("#111B21")
        }

        // In cover mode, enforce near-opaque background so original letters underneath don't bleed through
        val effectiveAlpha = if (isInPlace) {
            settings.overlayAlpha.coerceIn(0.95f, 1.0f)
        } else {
            settings.overlayAlpha.coerceIn(0.65f, 1.0f)
        }
        val alphaInt = (effectiveAlpha * 255).toInt()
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
            setPadding(dp(6), dp(3), dp(8), dp(3))
            if (minHeightPx > 0) {
                minimumHeight = minHeightPx
            }
            elevation = dp(1).toFloat()
        }

        val accentBar = View(context).apply {
            this.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(2).toFloat()
                setColor(accentColor)
            }
        }
        container.addView(
            accentBar,
            LinearLayout.LayoutParams(dp(3), LinearLayout.LayoutParams.MATCH_PARENT).apply {
                rightMargin = dp(6)
                topMargin = dp(2)
                bottomMargin = dp(2)
            }
        )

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
            maxLines = if (isInPlace) 8 else 3
            ellipsize = TextUtils.TruncateAt.END
            setLineSpacing(0f, 1.06f)
        }
        container.addView(
            tv,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )

        return container
    }

    private fun dp(value: Int): Int = (value * density).toInt().coerceAtLeast(1)
}
