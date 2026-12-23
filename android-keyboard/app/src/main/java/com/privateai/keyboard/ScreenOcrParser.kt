package com.privateai.keyboard

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.math.abs

object ScreenOcrParser {

    private val recognizer by lazy {
        TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
    }

    private val NOISE_LABELS = setOf(
        "发送", "按住 说话", "按住说话", "松开 结束", "表情", "返回", "更多",
        "更多功能按钮", "更多信息", "聊天信息", "切换为键盘", "语音", "输入消息",
        "已读", "未读", "照片", "拍摄", "视频通话", "位置", "红包", "转账", "收藏",
        "开", "关", "VPN", "5G", "4G", "HD"
    )

    private val TIME_REGEX = Regex(
        "^(\\d{1,2}:\\d{2}|(昨天|前天|今天|星期[一二三四五六日天]|周[一二三四五六日天])\\s*\\d{1,2}:\\d{2}|\\d{4}年\\d{1,2}月\\d{1,2}日.*|\\d{1,2}月\\d{1,2}日.*)$"
    )

    data class OcrParseResult(
        val chatTitle: String,
        val messages: List<ConversationMessage>,
        val rawBlockCount: Int
    )

    suspend fun parseChatBitmap(
        bitmap: Bitmap,
        chatBottomY: Int,
        excludeRect: Rect?,
        maxMessages: Int = 30
    ): OcrParseResult {
        val screenWidth = bitmap.width.coerceAtLeast(1)
        val screenHeight = bitmap.height.coerceAtLeast(1)
        val safeCropHeight = chatBottomY.coerceIn((screenHeight * 0.25f).toInt(), screenHeight)

        // 只裁剪聊天区域（裁掉底部键盘与输入框，速度更快且避免误识别键盘按钮）
        val cropped = Bitmap.createBitmap(bitmap, 0, 0, screenWidth, safeCropHeight)
        return try {
            val visionText = recognizeText(cropped)
            withContext(Dispatchers.Default) {
                extractMessages(
                    bitmap = cropped,
                    screenWidth = screenWidth,
                    fullScreenHeight = screenHeight,
                    excludeRect = excludeRect,
                    visionText = visionText,
                    maxMessages = maxMessages
                )
            }
        } finally {
            if (!cropped.isRecycled) {
                cropped.recycle()
            }
        }
    }

    private suspend fun recognizeText(bitmap: Bitmap): com.google.mlkit.vision.text.Text {
        val image = InputImage.fromBitmap(bitmap, 0)
        return suspendCancellableCoroutine { cont ->
            recognizer.process(image)
                .addOnSuccessListener { result ->
                    if (cont.isActive) cont.resume(result)
                }
                .addOnFailureListener { e ->
                    if (cont.isActive) cont.resumeWith(Result.failure(e))
                }
        }
    }

    private fun extractMessages(
        bitmap: Bitmap,
        screenWidth: Int,
        fullScreenHeight: Int,
        excludeRect: Rect?,
        visionText: com.google.mlkit.vision.text.Text,
        maxMessages: Int
    ): OcrParseResult {
        val statusBarBottom = (fullScreenHeight * 0.048f).toInt()
        val titleBarBottom = (fullScreenHeight * 0.118f).toInt()
        val idealTitleY = fullScreenHeight * 0.078f

        var bestTitleText = ""
        var bestTitleScore = Float.MAX_VALUE
        val rawBubbles = mutableListOf<BubbleItem>()

        for (block in visionText.textBlocks) {
            val box = block.boundingBox ?: continue
            if (box.width() <= 0 || box.height() <= 0) continue

            // 排除顶部状态栏（含 4G/5G/VPN/网速等小图标）
            if (box.bottom <= statusBarBottom) continue

            // 排除我们自己的悬浮条区域
            if (excludeRect != null && Rect.intersects(box, excludeRect)) continue

            val text = block.lines
                .map { it.text.trim() }
                .filter { it.isNotEmpty() }
                .joinToString("")
                .trim()
            if (text.isEmpty() || text.length > 500) continue

            // 顶部导航栏居中标题 -> 挑选最靠近微信标题栏中心（X=50%, Y=7.8%）且字体够大的候选
            val centerY = box.centerY()
            if (centerY in statusBarBottom..titleBarBottom) {
                val centerX = box.centerX().toFloat()
                val looksLikeStatusIcon = text.contains("KB/s", true) ||
                    text.contains("VPN", true) ||
                    text.contains("4G", true) ||
                    text.contains("5G", true) ||
                    text.contains("ン") ||
                    text.all { !it.isLetterOrDigit() }
                if (!looksLikeStatusIcon &&
                    centerX in (screenWidth * 0.22f)..(screenWidth * 0.78f) &&
                    text.length in 1..24 &&
                    text !in NOISE_LABELS &&
                    !TIME_REGEX.matches(text)
                ) {
                    val distX = abs(centerX - screenWidth * 0.5f) / screenWidth
                    val distY = abs(centerY - idealTitleY) / fullScreenHeight
                    val score = distX * 2.0f + distY * 4.0f - (box.height().toFloat() / fullScreenHeight) * 1.5f
                    if (score < bestTitleScore) {
                        bestTitleScore = score
                        bestTitleText = text
                    }
                }
                continue
            }

            // 聊天正文区
            if (box.top < titleBarBottom - (fullScreenHeight * 0.015f).toInt()) continue
            if (isNoiseText(text)) continue

            // 忽略最右侧悬浮球（比如截图右上角的系统无障碍小圆标）
            if (box.left > screenWidth * 0.84f && text.length <= 4) continue

            val isGreen = isGreenBubble(bitmap, box)
            val leftMargin = box.left.toFloat()
            val rightMargin = (screenWidth - box.right).toFloat()
            val widthRatio = box.width().toFloat() / screenWidth.toFloat()

            // 居中短文本（时间戳、拍一拍、撤回提示）且非绿底 -> 过滤
            val isCenteredShort = !isGreen &&
                widthRatio < 0.48f &&
                abs(leftMargin - rightMargin) < screenWidth * 0.10f
            if (isCenteredShort) continue

            val role = when {
                isGreen -> "me"
                leftMargin > rightMargin + screenWidth * 0.05f -> "me"
                else -> "them"
            }

            rawBubbles.add(BubbleItem(role = role, text = text, bounds = box))
        }

        rawBubbles.sortBy { it.bounds.top }

        // 合并同一气泡被 OCR 拆成相邻两块的情况
        val merged = mutableListOf<BubbleItem>()
        val mergeGapPx = (fullScreenHeight * 0.014f).toInt().coerceAtLeast(16)
        for (item in rawBubbles) {
            val prev = merged.lastOrNull()
            if (prev != null &&
                prev.role == item.role &&
                item.bounds.top - prev.bounds.bottom in 0..mergeGapPx &&
                abs(prev.bounds.left - item.bounds.left) < screenWidth * 0.12f
            ) {
                val combinedRect = Rect(prev.bounds).apply { union(item.bounds) }
                merged[merged.lastIndex] = prev.copy(
                    text = "${prev.text}${item.text}",
                    bounds = combinedRect
                )
            } else {
                merged.add(item)
            }
        }

        val messages = merged.map {
            ConversationMessage(
                role = it.role,
                content = it.text,
                source = "ocr"
            )
        }.takeLast(maxMessages)

        return OcrParseResult(
            chatTitle = bestTitleText,
            messages = messages,
            rawBlockCount = visionText.textBlocks.size
        )
    }

    /**
     * 采样气泡文字周边像素，判断是否为微信绿色气泡（兼容浅色 #95EC69 与深色模式深绿）
     */
    private fun isGreenBubble(bitmap: Bitmap, box: Rect): Boolean {
        val w = bitmap.width
        val h = bitmap.height
        val padX = (w * 0.015f).toInt().coerceIn(8, 22)
        val padY = 6
        val samplePoints = listOf(
            (box.left - padX) to box.centerY(),
            (box.right + padX) to box.centerY(),
            (box.left - padX) to (box.top + padY),
            (box.right + padX) to (box.top + padY),
            box.centerX() to (box.top - padY),
            box.centerX() to (box.bottom + padY),
            (box.left + 4) to (box.top + 4),
            (box.right - 4) to (box.bottom - 4)
        )

        var greenHits = 0
        for ((sx, sy) in samplePoints) {
            val x = sx.coerceIn(0, w - 1)
            val y = sy.coerceIn(0, h - 1)
            val pixel = bitmap.getPixel(x, y)
            val r = Color.red(pixel)
            val g = Color.green(pixel)
            val b = Color.blue(pixel)
            val isLightWeChatGreen = g > 155 && (g - r) >= 24 && (g - b) >= 24
            val isDarkWeChatGreen = g > 95 && (g - r) >= 18 && (g - b) >= 12
            if (isLightWeChatGreen || isDarkWeChatGreen) {
                greenHits++
            }
        }
        return greenHits >= 2
    }

    private fun isNoiseText(text: String): Boolean {
        if (text.isBlank()) return true
        if (text in NOISE_LABELS) return true
        if (TIME_REGEX.matches(text)) return true
        if (text.startsWith("你拍了拍") ||
            text.startsWith("撤回了一条消息") ||
            text.startsWith("以上是打招呼") ||
            text.startsWith("以下是新消息")
        ) {
            return true
        }
        return false
    }

    private data class BubbleItem(
        val role: String,
        val text: String,
        val bounds: Rect
    )
}
