package com.wabiz.translator.service

import android.graphics.Rect
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import com.wabiz.translator.data.ChatMessageNode
import com.wabiz.translator.data.ParsedChatScreen
import kotlin.math.abs

class WhatsAppNodeParser {

    fun parse(
        root: AccessibilityNodeInfo,
        packageName: String,
        screenWidth: Int,
        screenHeight: Int,
        density: Float
    ): ParsedChatScreen {
        val inputNode = findComposerInput(root, packageName, screenHeight)
        if (inputNode == null) {
            return ParsedChatScreen(
                packageName = packageName,
                isInChatScreen = false,
                contactName = null,
                chatViewportTop = 0,
                chatViewportBottom = 0,
                inputBounds = null,
                inputText = "",
                messages = emptyList()
            )
        }

        val inputBounds = Rect().also { inputNode.getBoundsInScreen(it) }
        val inputText = extractActualInputText(inputNode)
        val contactName = findContactName(root, packageName, screenWidth, screenHeight)

        val listBounds = findMessageListBounds(root, packageName, screenHeight, inputBounds)
        val viewportTop = listBounds?.top?.coerceAtLeast((56 * density).toInt())
            ?: (84 * density).toInt()
        val viewportBottom = minOf(
            listBounds?.bottom ?: (inputBounds.top - (8 * density).toInt()),
            inputBounds.top - (4 * density).toInt()
        ).coerceAtLeast(viewportTop)

        val rawMessages = collectMessageNodes(
            root = root,
            packageName = packageName,
            viewportTop = viewportTop,
            viewportBottom = viewportBottom,
            screenWidth = screenWidth,
            density = density
        )

        return ParsedChatScreen(
            packageName = packageName,
            isInChatScreen = true,
            contactName = contactName,
            chatViewportTop = viewportTop,
            chatViewportBottom = viewportBottom,
            inputBounds = inputBounds,
            inputText = inputText,
            messages = rawMessages
        )
    }

    fun setComposerText(
        root: AccessibilityNodeInfo,
        packageName: String,
        screenHeight: Int,
        newText: String
    ): Boolean {
        val inputNode = findComposerInput(root, packageName, screenHeight) ?: return false
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, newText)
        }
        return inputNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    fun getComposerText(
        root: AccessibilityNodeInfo,
        packageName: String,
        screenHeight: Int
    ): String {
        val inputNode = findComposerInput(root, packageName, screenHeight) ?: return ""
        return extractActualInputText(inputNode)
    }

    /**
     * Detects whether the user is currently inside a WhatsApp Business voice/video call screen.
     */
    fun isInCallScreen(root: AccessibilityNodeInfo, packageName: String): Boolean {
        for (suffix in CALL_VIEW_ID_SUFFIXES) {
            val found = root.findAccessibilityNodeInfosByViewId("$packageName$suffix")
            if (!found.isNullOrEmpty() && found.any { it.isVisibleToUser }) {
                return true
            }
        }

        // Fallback heuristic: look for at least two call-control labels (e.g. Mute + Speaker + End call)
        var callControlHits = 0
        traverse(root) { node ->
            if (!node.isVisibleToUser) return@traverse true
            val desc = node.contentDescription?.toString()?.lowercase().orEmpty()
            val txt = node.text?.toString()?.lowercase().orEmpty()
            val combined = "$desc $txt"
            if (CALL_CONTROL_KEYWORDS.any { combined.contains(it) }) {
                callControlHits++
                if (callControlHits >= 2) return@traverse false
            }
            true
        }
        return callControlHits >= 2
    }

    private fun extractActualInputText(inputNode: AccessibilityNodeInfo): String {
        val raw = inputNode.text?.toString()?.trim().orEmpty()
        if (raw.isEmpty()) return ""
        val hint = inputNode.hintText?.toString()?.trim().orEmpty()
        // On some Android builds, node.text equals hintText when the EditText is empty
        if (hint.isNotEmpty() && raw == hint) return ""
        if (raw in KNOWN_COMPOSER_HINTS) return ""
        return raw
    }

    private fun findComposerInput(
        root: AccessibilityNodeInfo,
        packageName: String,
        screenHeight: Int
    ): AccessibilityNodeInfo? {
        // 1. Primary lookup by WhatsApp's standard composer resource ID
        val byId = root.findAccessibilityNodeInfosByViewId("$packageName:id/entry")
            ?.firstOrNull { it.isVisibleToUser && it.isEditable }
        if (byId != null) return byId

        // 2. Fallback traversal: find an editable EditText in the lower portion of the screen (excluding search bars)
        var fallback: AccessibilityNodeInfo? = null
        traverse(root) { node ->
            if (fallback != null) return@traverse false
            if (node.isVisibleToUser && node.isEditable) {
                val viewId = node.viewIdResourceName.orEmpty().lowercase()
                if (!viewId.contains("search")) {
                    val rect = Rect().also { node.getBoundsInScreen(it) }
                    if (rect.top > screenHeight * 0.30f && rect.width() > 100 && rect.height() > 20) {
                        fallback = node
                        return@traverse false
                    }
                }
            }
            true
        }
        return fallback
    }

    private fun findContactName(
        root: AccessibilityNodeInfo,
        packageName: String,
        screenWidth: Int,
        screenHeight: Int
    ): String? {
        val byId = root.findAccessibilityNodeInfosByViewId("$packageName:id/conversation_contact_name")
            ?.firstOrNull { !it.text.isNullOrBlank() }
        if (byId != null) return byId.text.toString().trim()

        // Fallback: prominent TextView in the top app bar
        var candidate: String? = null
        traverse(root) { node ->
            val cls = node.className?.toString().orEmpty()
            if (cls.endsWith("TextView") && node.isVisibleToUser && !node.text.isNullOrBlank()) {
                val rect = Rect().also { node.getBoundsInScreen(it) }
                if (rect.top >= 0 &&
                    rect.bottom <= screenHeight * 0.14f &&
                    rect.left >= screenWidth * 0.10f &&
                    rect.right <= screenWidth * 0.80f
                ) {
                    val txt = node.text.toString().trim()
                    if (txt.isNotEmpty() && !isIgnoredMetaText(txt)) {
                        candidate = txt
                        return@traverse false
                    }
                }
            }
            true
        }
        return candidate
    }

    private fun findMessageListBounds(
        root: AccessibilityNodeInfo,
        packageName: String,
        screenHeight: Int,
        inputBounds: Rect
    ): Rect? {
        val byId = root.findAccessibilityNodeInfosByViewId("$packageName:id/list")
            ?.firstOrNull { it.isVisibleToUser }
            ?: root.findAccessibilityNodeInfosByViewId("android:id/list")
                ?.firstOrNull { it.isVisibleToUser }
        if (byId != null) {
            return Rect().also { byId.getBoundsInScreen(it) }
        }

        var bestRect: Rect? = null
        traverse(root) { node ->
            val cls = node.className?.toString().orEmpty()
            if (node.isVisibleToUser &&
                (cls.endsWith("ListView") || cls.endsWith("RecyclerView"))
            ) {
                val rect = Rect().also { node.getBoundsInScreen(it) }
                if (rect.height() > screenHeight * 0.25f && rect.top < inputBounds.top) {
                    if (bestRect == null || rect.height() > bestRect!!.height()) {
                        bestRect = rect
                    }
                }
            }
            true
        }
        return bestRect
    }

    private fun collectMessageNodes(
        root: AccessibilityNodeInfo,
        packageName: String,
        viewportTop: Int,
        viewportBottom: Int,
        screenWidth: Int,
        density: Float
    ): List<ChatMessageNode> {
        val results = mutableListOf<ChatMessageNode>()

        // Pass 1: Standard WhatsApp message text & media caption resource IDs
        val idCandidates = mutableListOf<AccessibilityNodeInfo>()
        root.findAccessibilityNodeInfosByViewId("$packageName:id/message_text")
            ?.let { idCandidates.addAll(it) }
        root.findAccessibilityNodeInfosByViewId("$packageName:id/caption")
            ?.let { idCandidates.addAll(it) }

        val minVisibleHeight = (10 * density).toInt()

        for (node in idCandidates) {
            val item = nodeToChatMessage(
                node = node,
                viewportTop = viewportTop,
                viewportBottom = viewportBottom,
                screenWidth = screenWidth,
                minVisibleHeight = minVisibleHeight,
                density = density
            )
            if (item != null) results.add(item)
        }

        // Pass 2: Fallback heuristic if WhatsApp changed view IDs in a newer release
        if (results.isEmpty()) {
            traverse(root) { node ->
                if (!node.isVisibleToUser || node.isEditable) return@traverse true
                val cls = node.className?.toString().orEmpty()
                if (cls.endsWith("TextView") && !node.text.isNullOrBlank()) {
                    val viewId = node.viewIdResourceName.orEmpty().lowercase()
                    val isExcludedId = EXCLUDED_VIEW_ID_SUFFIXES.any { viewId.endsWith(it) }
                    if (!isExcludedId) {
                        val item = nodeToChatMessage(
                            node = node,
                            viewportTop = viewportTop,
                            viewportBottom = viewportBottom,
                            screenWidth = screenWidth,
                            minVisibleHeight = minVisibleHeight,
                            density = density
                        )
                        if (item != null) results.add(item)
                    }
                }
                true
            }
        }

        // Deduplicate by approximate position + text, and sort top-to-bottom
        val deduped = mutableListOf<ChatMessageNode>()
        for (msg in results.sortedBy { it.bounds.top }) {
            val duplicate = deduped.any { existing ->
                existing.text == msg.text && abs(existing.bounds.top - msg.bounds.top) < (16 * density)
            }
            if (!duplicate) {
                deduped.add(msg)
            }
        }
        return deduped
    }

    private fun nodeToChatMessage(
        node: AccessibilityNodeInfo,
        viewportTop: Int,
        viewportBottom: Int,
        screenWidth: Int,
        minVisibleHeight: Int,
        density: Float
    ): ChatMessageNode? {
        if (!node.isVisibleToUser || node.isEditable) return null
        val text = node.text?.toString()?.trim().orEmpty()
        if (text.length < 2 || isIgnoredMetaText(text)) return null

        val rect = Rect().also { node.getBoundsInScreen(it) }
        if (rect.width() <= 0 || rect.height() < minVisibleHeight) return null
        // Must intersect chat viewport vertically
        if (rect.bottom <= viewportTop + (6 * density) || rect.top >= viewportBottom - (6 * density)) {
            return null
        }

        // Determine incoming (left-aligned) vs outgoing (right-aligned)
        val distToLeft = rect.left
        val distToRight = (screenWidth - rect.right).coerceAtLeast(0)
        // Incoming bubbles sit closer to the left edge; outgoing green bubbles sit closer to the right edge
        val isIncoming = distToLeft <= distToRight + (4 * density)

        val stableId = "${text.hashCode()}_${if (isIncoming) "IN" else "OUT"}_${rect.top / 40}"
        return ChatMessageNode(
            id = stableId,
            text = text,
            bounds = rect,
            isIncoming = isIncoming
        )
    }

    private fun isIgnoredMetaText(text: String): Boolean {
        val lower = text.lowercase().trim()
        if (TIME_REGEX.matches(text)) return true
        if (DATE_HEADER_REGEX.matches(lower)) return true
        if (SYSTEM_BANNER_KEYWORDS.any { lower.contains(it) }) return true
        return false
    }

    private fun traverse(
        node: AccessibilityNodeInfo?,
        depth: Int = 0,
        visitor: (AccessibilityNodeInfo) -> Boolean
    ) {
        if (node == null || depth > 28) return
        val shouldContinue = visitor(node)
        if (!shouldContinue) return
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            traverse(child, depth + 1, visitor)
        }
    }

    companion object {
        private val KNOWN_COMPOSER_HINTS = setOf(
            "Message", "Type a message", "消息", "输入消息", "訊息", "Mensaje", "Nachricht"
        )

        private val EXCLUDED_VIEW_ID_SUFFIXES = listOf(
            ":id/date",
            ":id/status",
            ":id/divider",
            ":id/info",
            ":id/quoted_text",
            ":id/quoted_title",
            ":id/conversation_contact_name",
            ":id/conversation_contact_status",
            ":id/name_in_group_tv",
            ":id/unread_divider_tv",
            ":id/toolbar_title",
            ":id/footer"
        )

        private val TIME_REGEX = Regex(
            "^((上午|下午|凌晨|中午|晚上)\\s*)?\\d{1,2}:\\d{2}(\\s?[AaPp][Mm])?$"
        )

        private val DATE_HEADER_REGEX = Regex(
            "^(today|yesterday|今天|昨天|前天|\\d{4}[-/年]\\d{1,2}[-/月]\\d{1,2}日?|\\d{1,2}月\\d{1,2}日|\\d+\\s+unread\\s+messages?|\\d+\\s*条未读消息)$"
        )

        private val CALL_VIEW_ID_SUFFIXES = listOf(
            ":id/end_call_btn",
            ":id/footer_end_call_btn",
            ":id/call_end_button",
            ":id/mute_btn",
            ":id/speaker_btn",
            ":id/audio_route_btn",
            ":id/call_timer"
        )

        private val CALL_CONTROL_KEYWORDS = listOf(
            "end call",
            "挂断",
            "结束通话",
            "turn on speaker",
            "turn off speaker",
            "扬声器",
            "免提",
            "mute",
            "unmute",
            "静音"
        )

        private val SYSTEM_BANNER_KEYWORDS = listOf(
            "end-to-end encrypted",
            "端到端加密",
            "端對端加密",
            "this business account",
            "此业务账号",
            "此商业账号",
            "security code changed",
            "安全代码已更改",
            "you deleted this message",
            "this message was deleted",
            "此消息已删除",
            "你删除了此消息"
        )
    }
}
