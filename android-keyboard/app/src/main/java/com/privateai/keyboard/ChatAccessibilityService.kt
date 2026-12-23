package com.privateai.keyboard

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class ChatAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // 不在后台持续抓屏，仅在用户主动点击「AI 辅助键盘」生成按钮时按需读取一次当前聊天窗
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        if (instance === this) {
            instance = null
        }
        super.onDestroy()
    }

    fun captureCurrentChat(maxMessages: Int = 16): CapturedScreenChat? {
        val activeWindows = windows ?: emptyList()
        var targetRoot: AccessibilityNodeInfo? = null
        var targetPkg = ""

        // 输入法弹出时，activeWindow 可能是软键盘本身，优先从 windows 列表中寻找最上层的聊天 App 窗口
        for (window in activeWindows) {
            val root = window.root ?: continue
            val pkg = root.packageName?.toString().orEmpty()
            if (pkg in ALLOWED_PACKAGES) {
                targetRoot = root
                targetPkg = pkg
                break
            }
        }

        if (targetRoot == null) {
            val fallbackRoot = rootInActiveWindow ?: return null
            val pkg = fallbackRoot.packageName?.toString().orEmpty()
            if (pkg !in ALLOWED_PACKAGES) return null
            targetRoot = fallbackRoot
            targetPkg = pkg
        }

        val metrics = resources.displayMetrics
        val screenWidth = metrics.widthPixels.coerceAtLeast(1)
        val screenHeight = metrics.heightPixels.coerceAtLeast(1)

        val candidates = mutableListOf<ScreenTextItem>()
        collectTextNodes(targetRoot, candidates)

        if (candidates.isEmpty()) return null

        // 提取顶部导航栏标题（用于自动匹配联系人）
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

        // 按纵向坐标排序，仅保留正文区域内的消息气泡文本
        val messageNodes = candidates
            .filter { item ->
                val topOk = item.bounds.top > screenHeight * 0.12f
                val bottomOk = item.bounds.bottom < screenHeight * 0.90f
                topOk && bottomOk && !isNoiseText(item.text)
            }
            .sortedWith(compareBy({ it.bounds.top }, { it.bounds.left }))

        val seenKeys = mutableSetOf<String>()
        val messages = mutableListOf<ConversationMessage>()

        for (item in messageNodes) {
            val centerX = item.bounds.centerX().toFloat()
            val widthRatio = item.bounds.width().toFloat() / screenWidth.toFloat()

            // 居中且较短的文本通常是时间分割线或系统提示，直接跳过
            val isCenteredShort = centerX in (screenWidth * 0.38f)..(screenWidth * 0.62f) &&
                widthRatio < 0.55f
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

        if (messages.isEmpty()) return null
        return CapturedScreenChat(
            packageName = targetPkg,
            chatTitle = titleCandidate,
            messages = messages.takeLast(maxMessages)
        )
    }

    private fun collectTextNodes(node: AccessibilityNodeInfo?, out: MutableList<ScreenTextItem>) {
        node ?: return
        if (!node.isVisibleToUser) return

        val clsName = node.className?.toString().orEmpty()
        // 跳过输入框，避免把正在编辑的草稿当成对方消息
        if (clsName.contains("EditText", ignoreCase = true)) return

        val text = node.text?.toString()?.trim().orEmpty()
        if (text.isNotEmpty() && text.length <= 500) {
            val rect = Rect()
            node.getBoundsInScreen(rect)
            if (rect.width() > 0 && rect.height() > 0) {
                out.add(ScreenTextItem(text = text, bounds = rect))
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
        if (text.startsWith("你拍了拍") || text.startsWith("撤回了一条消息")) return true
        return false
    }

    private data class ScreenTextItem(
        val text: String,
        val bounds: Rect
    )

    companion object {
        @Volatile
        var instance: ChatAccessibilityService? = null
            private set

        val ALLOWED_PACKAGES = setOf(
            "com.tencent.mm",            // 微信
            "com.tencent.mobileqq",      // QQ
            "com.alibaba.android.rimet", // 钉钉
            "com.ss.android.lark",       // 飞书
            "org.telegram.messenger"     // Telegram
        )

        private val NOISE_LABELS = setOf(
            "发送", "按住 说话", "按住说话", "松开 结束", "表情", "返回", "更多",
            "更多功能按钮", "更多信息", "聊天信息", "切换为键盘", "语音", "输入消息"
        )

        private val TIME_REGEX = Regex(
            "^(\\d{1,2}:\\d{2}|(昨天|前天|今天|星期[一二三四五六日天]|周[一二三四五六日天])\\s*\\d{1,2}:\\d{2}|\\d{4}年\\d{1,2}月\\d{1,2}日.*|\\d{1,2}月\\d{1,2}日.*)$"
        )
    }
}
