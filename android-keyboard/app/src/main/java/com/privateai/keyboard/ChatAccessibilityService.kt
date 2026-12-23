package com.privateai.keyboard

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class ChatAccessibilityService : AccessibilityService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var debounceRunnable: Runnable? = null
    private var autoGenJob: Job? = null

    private var windowManager: WindowManager? = null
    private var overlayView: LinearLayout? = null
    private var tvOverlayHeader: TextView? = null
    private var tvOverlayContext: TextView? = null
    private var replyCardViews: List<TextView> = emptyList()
    private var overlayCollapsed = false

    private var lastAutoChatHash: String = ""
    private var lastOverlayContact: Contact? = null
    private var lastOverlayIncoming: String = ""
    private var lastOverlayReplies: SuggestResponse? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        windowManager = getSystemService(Context.WINDOW_SERVICE) as? WindowManager
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event ?: return
        val pkg = event.packageName?.toString().orEmpty()
        if (pkg !in ALLOWED_PACKAGES) return

        val eventType = event.eventType
        if (eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            eventType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
        ) {
            return
        }

        val prefs = PrefsManager(this)
        if (!prefs.isAutoOverlayEnabled() || prefs.getApiKey().isBlank()) {
            removeOverlay()
            return
        }

        scheduleAutoCapture()
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        debounceRunnable?.let { mainHandler.removeCallbacks(it) }
        autoGenJob?.cancel()
        removeOverlay()
        serviceScope.cancel()
        if (instance === this) {
            instance = null
        }
        super.onDestroy()
    }

    private fun scheduleAutoCapture() {
        // 采用节流模式：已排队的任务不再反复取消重置，避免微信高频刷新事件导致永远不触发
        if (debounceRunnable != null) return
        val runnable = Runnable {
            debounceRunnable = null
            runAutoCaptureAndSuggest()
        }
        debounceRunnable = runnable
        mainHandler.postDelayed(runnable, AUTO_CAPTURE_DEBOUNCE_MS)
    }

    private fun runAutoCaptureAndSuggest() {
        val prefs = PrefsManager(this)
        if (!prefs.isAutoOverlayEnabled() || prefs.getApiKey().isBlank()) return

        val screenChat = captureCurrentChat(maxMessages = 30) ?: return
        if (screenChat.messages.isEmpty()) return

        val lastMsg = screenChat.messages.last()

        val hashSource = buildString {
            append(screenChat.chatTitle)
            append("|")
            append(screenChat.messages.size)
            append("|")
            screenChat.messages.takeLast(4).forEach {
                append(it.role).append(":").append(it.content).append(";")
            }
        }
        val currentHash = hashSource.hashCode().toString()
        if (currentHash == lastAutoChatHash && lastOverlayReplies != null) {
            return
        }
        lastAutoChatHash = currentHash

        val db = LocalDbHelper(this)
        val matchedContact: Contact
        val styleSamples: List<ChatLog>
        try {
            val allContacts = db.listContacts()
            matchedContact = findContactByTitle(screenChat.chatTitle, allContacts)
                ?: allContacts.firstOrNull { it.id == prefs.getSelectedContactId() }
                ?: allContacts.firstOrNull()
                ?: Contact(id = 1, name = screenChat.chatTitle.ifBlank { "默认通用" })
            persistScreenMessages(db, matchedContact.id, screenChat.messages)
            styleSamples = db.getRecentChatLogs(matchedContact.id, limit = 10)
        } finally {
            db.close()
        }

        lastOverlayContact = matchedContact
        lastOverlayIncoming = screenChat.messages.lastOrNull { it.role == "them" }?.content
            ?: lastMsg.content
        overlayCollapsed = false

        showOverlayLoading(
            title = screenChat.chatTitle.ifBlank { matchedContact.name },
            lastMsg = lastMsg,
            msgCount = screenChat.messages.size
        )

        autoGenJob?.cancel()
        autoGenJob = serviceScope.launch {
            try {
                val response = ApiClient.suggestReplies(
                    baseUrl = prefs.getBaseUrl(),
                    apiKey = prefs.getApiKey(),
                    model = prefs.getModel(),
                    myPersona = prefs.getMyPersona(),
                    contact = matchedContact,
                    conversationContext = screenChat.messages,
                    styleSamples = styleSamples,
                    latestIncoming = lastMsg.content,
                    intent = "默认"
                )
                lastOverlayReplies = response
                showOverlayReplies(response)
            } catch (e: Exception) {
                tvOverlayHeader?.text = "AI 生成失败（点此重试）"
                tvOverlayContext?.text = e.message?.take(48) ?: "请检查网络或 API Key"
            }
        }
    }

    private fun ensureOverlayCreated() {
        if (overlayView != null) return
        val wm = windowManager ?: return

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#EE1E2228"))
                cornerRadius = dp(16).toFloat()
                setStroke(dp(1), Color.parseColor("#3B82F6"))
            }
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val headerText = TextView(this).apply {
            text = "AI 嘴替 · 正在读上下文..."
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            paint.isFakeBoldText = true
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                lastAutoChatHash = ""
                runAutoCaptureAndSuggest()
            }
        }

        val btnToggle = TextView(this).apply {
            text = "收起"
            setTextColor(Color.parseColor("#93C5FD"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(dp(8), dp(2), dp(8), dp(2))
            setOnClickListener {
                overlayCollapsed = !overlayCollapsed
                text = if (overlayCollapsed) "展开" else "收起"
                val vis = if (overlayCollapsed) View.GONE else View.VISIBLE
                tvOverlayContext?.visibility = vis
                replyCardViews.forEach { it.visibility = vis }
            }
        }

        val btnClose = TextView(this).apply {
            text = "✕"
            setTextColor(Color.parseColor("#9CA3AF"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(dp(6), dp(2), dp(4), dp(2))
            setOnClickListener { removeOverlay() }
        }

        headerRow.addView(headerText)
        headerRow.addView(btnToggle)
        headerRow.addView(btnClose)
        container.addView(headerRow)

        val ctxText = TextView(this).apply {
            setTextColor(Color.parseColor("#9CA3AF"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(4), 0, dp(6))
        }
        container.addView(ctxText)

        val cards = (0..2).map { idx ->
            TextView(this).apply {
                setTextColor(Color.parseColor("#F3F4F6"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#2A2F38"))
                    cornerRadius = dp(10).toFloat()
                }
                setPadding(dp(10), dp(8), dp(10), dp(8))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    if (idx > 0) topMargin = dp(6)
                }
                setOnClickListener {
                    val chosen = text?.toString()?.trim().orEmpty()
                    if (chosen.isNotEmpty() && !chosen.startsWith("生成中")) {
                        handleOverlayReplyChosen(chosen)
                    }
                }
            }
        }
        cards.forEach { container.addView(it) }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            x = 0
            y = dp(76)
        }

        try {
            wm.addView(container, params)
            overlayView = container
            tvOverlayHeader = headerText
            tvOverlayContext = ctxText
            replyCardViews = cards
        } catch (_: Exception) {
            overlayView = null
        }
    }

    private fun showOverlayLoading(title: String, lastMsg: ConversationMessage, msgCount: Int) {
        ensureOverlayCreated()
        val rolePrefix = if (lastMsg.role == "me") "我" else "对方"
        tvOverlayHeader?.text = "AI 嘴替 · $title（已读 $msgCount 条）"
        tvOverlayContext?.text = "$rolePrefix：${lastMsg.content}"
        replyCardViews.forEachIndexed { idx, tv ->
            tv.text = if (idx == 0) "生成中..." else ""
            tv.visibility = if (idx == 0 && !overlayCollapsed) View.VISIBLE else View.GONE
        }
    }

    private fun showOverlayReplies(response: SuggestResponse) {
        val list = listOf(response.r1, response.r2, response.r3)
        tvOverlayHeader?.text = "点一下直接填进输入框（不自动发送）"
        replyCardViews.forEachIndexed { idx, tv ->
            tv.text = list[idx]
            tv.visibility = if (overlayCollapsed) View.GONE else View.VISIBLE
        }
    }

    private fun handleOverlayReplyChosen(replyText: String) {
        val filled = fillChatInputBox(replyText)
        if (!filled) {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            clipboard?.setPrimaryClip(ClipData.newPlainText("ai_reply", replyText))
            Toast.makeText(this, "未找到输入框，已复制到剪贴板", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(this, "已填入输入框", Toast.LENGTH_SHORT).show()
        }

        val contactId = lastOverlayContact?.id ?: 1
        val incoming = lastOverlayIncoming
        val db = LocalDbHelper(this)
        try {
            if (incoming.isNotBlank()) {
                db.addChatLog(contactId, incoming, replyText)
            }
            db.addConversationMessage(contactId, "me", replyText, "overlay")
        } finally {
            db.close()
        }

        removeOverlay()
    }

    private fun fillChatInputBox(text: String): Boolean {
        val chatRoot = findChatAppRoot() ?: return false
        val editNode = findBestEditText(chatRoot) ?: return false

        editNode.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return editNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    private fun findBestEditText(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val results = mutableListOf<AccessibilityNodeInfo>()
        collectEditTexts(root, results)
        return results.maxByOrNull { node ->
            val rect = Rect()
            node.getBoundsInScreen(rect)
            rect.bottom
        }
    }

    private fun collectEditTexts(node: AccessibilityNodeInfo?, out: MutableList<AccessibilityNodeInfo>) {
        node ?: return
        if (node.isVisibleToUser && node.isEditable) {
            out.add(node)
        } else if (node.isVisibleToUser && (node.className?.toString()?.contains("EditText", true) == true)) {
            out.add(node)
        }
        for (i in 0 until node.childCount) {
            collectEditTexts(node.getChild(i), out)
        }
    }

    private fun removeOverlay() {
        val view = overlayView ?: return
        try {
            windowManager?.removeView(view)
        } catch (_: Exception) {
        } finally {
            overlayView = null
            tvOverlayHeader = null
            tvOverlayContext = null
            replyCardViews = emptyList()
        }
    }

    private fun findChatAppRoot(): AccessibilityNodeInfo? {
        val activeWindows = windows ?: emptyList()
        var bestRoot: AccessibilityNodeInfo? = null
        var bestArea = -1L
        for (window in activeWindows) {
            val root = window.root ?: continue
            val pkg = root.packageName?.toString().orEmpty()
            if (pkg !in ALLOWED_PACKAGES) continue
            val rect = Rect()
            window.getBoundsInScreen(rect)
            val area = rect.width().toLong() * rect.height().toLong()
            if (area > bestArea) {
                bestArea = area
                bestRoot = root
            }
        }
        if (bestRoot != null) return bestRoot
        val fallback = rootInActiveWindow ?: return null
        return if (fallback.packageName?.toString().orEmpty() in ALLOWED_PACKAGES) fallback else null
    }

    fun captureCurrentChat(maxMessages: Int = 30): CapturedScreenChat? {
        val targetRoot = findChatAppRoot()
        if (targetRoot == null) {
            lastCaptureDebug = "未检测到微信/QQ窗口"
            return null
        }
        val targetPkg = targetRoot.packageName?.toString().orEmpty()

        val metrics = resources.displayMetrics
        val screenWidth = metrics.widthPixels.coerceAtLeast(1)
        val screenHeight = metrics.heightPixels.coerceAtLeast(1)

        val candidates = mutableListOf<ScreenTextItem>()
        collectTextNodes(targetRoot, candidates)
        if (candidates.isEmpty()) {
            lastCaptureDebug = "窗口无可读节点"
            return null
        }

        val titleCandidate = candidates
            .filter { item ->
                item.bounds.top >= 0 &&
                    item.bounds.bottom <= screenHeight * 0.14f &&
                    item.bounds.centerX() > screenWidth * 0.15f &&
                    item.bounds.centerX() < screenWidth * 0.85f &&
                    item.text.length in 1..24 &&
                    item.text !in NOISE_LABELS
            }
            .minByOrNull { it.bounds.top }
            ?.text
            .orEmpty()

        val messageNodes = candidates
            .filter { item ->
                val topOk = item.bounds.top > screenHeight * 0.12f
                val bottomOk = item.bounds.bottom < screenHeight * 0.88f
                topOk && bottomOk && !isNoiseText(item.text)
            }
            .sortedWith(compareBy({ it.bounds.top }, { it.bounds.left }))

        val seenKeys = mutableSetOf<String>()
        val messages = mutableListOf<ConversationMessage>()

        for (item in messageNodes) {
            val centerX = item.bounds.centerX().toFloat()
            val widthRatio = item.bounds.width().toFloat() / screenWidth.toFloat()

            val isCenteredShort = centerX in (screenWidth * 0.36f)..(screenWidth * 0.64f) &&
                widthRatio < 0.58f
            if (isCenteredShort) continue

            val role = if (centerX > screenWidth * 0.52f) "me" else "them"
            val dedupKey = "${item.bounds.top / 20}_${role}_${item.text}"
            if (!seenKeys.add(dedupKey)) continue

            messages.add(
                ConversationMessage(
                    role = role,
                    content = item.text,
                    source = "screen"
                )
            )
        }

        if (messages.isEmpty()) {
            lastCaptureDebug = "过滤后0条(原始${candidates.size})"
            return null
        }
        lastCaptureDebug = ""
        return CapturedScreenChat(
            packageName = targetPkg,
            chatTitle = titleCandidate,
            messages = messages.takeLast(maxMessages)
        )
    }

    private fun findContactByTitle(title: String, contacts: List<Contact>): Contact? {
        if (title.isBlank()) return null
        return contacts.firstOrNull { contact ->
            contact.matchKeywords().any { kw ->
                title.equals(kw, ignoreCase = true) || title.contains(kw, ignoreCase = true)
            }
        }
    }

    private fun collectTextNodes(node: AccessibilityNodeInfo?, out: MutableList<ScreenTextItem>) {
        node ?: return
        if (!node.isVisibleToUser) return

        val clsName = node.className?.toString().orEmpty()
        if (clsName.contains("EditText", ignoreCase = true)) return

        val rawText = node.text?.toString()?.trim().orEmpty()
        val rawDesc = node.contentDescription?.toString()?.trim().orEmpty()
        val isIconOrButton = clsName.contains("ImageView", ignoreCase = true) ||
            clsName.contains("ImageButton", ignoreCase = true) ||
            clsName.contains("Button", ignoreCase = true)
        val chosen = when {
            rawText.isNotEmpty() -> rawText
            rawDesc.length in 2..200 && !isIconOrButton -> rawDesc
            else -> ""
        }

        if (chosen.isNotEmpty() && chosen.length <= 500) {
            val rect = Rect()
            node.getBoundsInScreen(rect)
            if (rect.width() > 0 && rect.height() > 0) {
                out.add(ScreenTextItem(text = chosen, bounds = rect))
            }
        }

        for (i in 0 until node.childCount) {
            collectTextNodes(node.getChild(i), out)
        }
    }

    private fun isNoiseText(text: String): Boolean {
        if (text.isBlank()) return true
        if (text in NOISE_LABELS) return true
        if (TIME_REGEX.matches(text)) return true
        if (text.startsWith("你拍了拍") || text.startsWith("撤回了一条消息") || text.startsWith("以上是打招呼")) return true
        return false
    }

    private fun dp(value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()
    }

    private data class ScreenTextItem(
        val text: String,
        val bounds: Rect
    )

    companion object {
        @Volatile
        var instance: ChatAccessibilityService? = null
            private set

        @Volatile
        var lastCaptureDebug: String = ""
            private set

        private const val AUTO_CAPTURE_DEBOUNCE_MS = 1200L

        fun persistScreenMessages(
            db: LocalDbHelper,
            contactId: Int,
            messages: List<ConversationMessage>
        ) {
            if (messages.isEmpty()) return
            val existing = db.getRecentConversation(contactId, limit = 60)
                .map { it.role to it.content }
            val incoming = messages.map { it.role to it.content }

            val maxOverlap = minOf(existing.size, incoming.size)
            var overlap = 0
            for (k in maxOverlap downTo 1) {
                if (existing.subList(existing.size - k, existing.size) == incoming.subList(0, k)) {
                    overlap = k
                    break
                }
            }

            val toInsert = if (overlap == 0 && incoming.size >= 2 && existing.size >= incoming.size) {
                val idx = java.util.Collections.indexOfSubList(existing, incoming)
                if (idx >= 0) emptyList() else messages
            } else {
                messages.drop(overlap)
            }

            toInsert.forEach { msg ->
                db.addConversationMessage(contactId, msg.role, msg.content, "screen")
            }
        }

        val ALLOWED_PACKAGES = setOf(
            "com.tencent.mm",            // 微信
            "com.tencent.mobileqq",      // QQ
            "com.alibaba.android.rimet", // 钉钉
            "com.ss.android.lark",       // 飞书
            "org.telegram.messenger"     // Telegram
        )

        private val NOISE_LABELS = setOf(
            "发送", "按住 说话", "按住说话", "松开 结束", "表情", "返回", "更多",
            "更多功能按钮", "更多信息", "聊天信息", "切换为键盘", "语音", "输入消息",
            "已读", "未读", "照片", "拍摄", "视频通话", "位置", "红包", "转账", "收藏"
        )

        private val TIME_REGEX = Regex(
            "^(\\d{1,2}:\\d{2}|(昨天|前天|今天|星期[一二三四五六日天]|周[一二三四五六日天])\\s*\\d{1,2}:\\d{2}|\\d{4}年\\d{1,2}月\\d{1,2}日.*|\\d{1,2}月\\d{1,2}日.*)$"
        )
    }
}
