package com.privateai.keyboard

data class ParsedWeChatTranscript(
    val otherSpeaker: String,
    val messages: List<ConversationMessage>
)

object WeChatTranscriptParser {

    // 支持：YYYY年M月D日 HH:mm、YYYY年M月D日 HH:mm:ss、昨天 HH:mm、今天 HH:mm（及 HH:mm:ss）
    private val TIMESTAMP_REGEX = Regex(
        "^(?:\\d{4}年\\d{1,2}月\\d{1,2}日|今天|昨天)\\s*\\d{1,2}:\\d{2}(?::\\d{2})?$"
    )

    private data class RawBlock(
        val speaker: String,
        val bodyLines: MutableList<String> = mutableListOf()
    )

    fun parse(
        rawText: String,
        myWeChatName: String = "",
        contactKeywords: List<String> = emptyList()
    ): ParsedWeChatTranscript? {
        if (rawText.isBlank()) return null

        val lines = rawText
            .replace("\r\n", "\n")
            .replace("\r", "\n")
            .split("\n")

        val blocks = mutableListOf<RawBlock>()
        var currentBlock: RawBlock? = null
        var i = 0

        while (i < lines.size) {
            val cleaned = cleanLine(lines[i])
            val nextCleaned = if (i + 1 < lines.size) cleanLine(lines[i + 1]) else ""

            if (isValidSpeakerHeader(cleaned, nextCleaned)) {
                currentBlock?.let { blocks.add(it) }
                currentBlock = RawBlock(speaker = cleaned)
                i += 2
                continue
            }

            if (currentBlock != null) {
                currentBlock.bodyLines.add(lines[i].replace("\uFEFF", "").replace("\u200B", ""))
            }
            i += 1
        }
        currentBlock?.let { blocks.add(it) }

        val nonEmptyBlocks = blocks.mapNotNull { block ->
            val content = block.bodyLines
                .dropWhile { it.isBlank() }
                .dropLastWhile { it.isBlank() }
                .joinToString("\n") { it.trimEnd() }
                .trim()
            if (content.isEmpty()) null else block.speaker to content
        }

        if (nonEmptyBlocks.size < 2) return null

        val trimmedMyName = myWeChatName.trim()
        val cleanedKeywords = contactKeywords.map { it.trim() }.filter { it.isNotEmpty() }

        val hasAnyKeywordMatch = cleanedKeywords.isNotEmpty() && nonEmptyBlocks.any { (speaker, _) ->
            matchesAnyKeyword(speaker, cleanedKeywords)
        }

        var firstOtherSpeaker: String? = null
        val messages = nonEmptyBlocks.map { (speaker, content) ->
            val role = when {
                trimmedMyName.isNotEmpty() && matchesName(speaker, trimmedMyName) -> "me"
                matchesAnyKeyword(speaker, cleanedKeywords) -> "them"
                trimmedMyName.isEmpty() -> {
                    if (hasAnyKeywordMatch) {
                        // 已知对方匹配了联系人关键词，未匹配的另一方视为自己
                        "me"
                    } else {
                        // 未填写自己昵称且未命中关键词，按出现顺序：首个发送者视为对方
                        if (firstOtherSpeaker == null) {
                            firstOtherSpeaker = speaker
                            "them"
                        } else if (speaker.equals(firstOtherSpeaker, ignoreCase = true)) {
                            "them"
                        } else {
                            "me"
                        }
                    }
                }
                else -> "them"
            }

            if (role == "them" && firstOtherSpeaker == null) {
                firstOtherSpeaker = speaker
            }

            ConversationMessage(
                role = role,
                content = content,
                source = "wechat_copy"
            )
        }

        val resolvedOther = firstOtherSpeaker
            ?: nonEmptyBlocks.firstOrNull { (speaker, _) ->
                !(trimmedMyName.isNotEmpty() && matchesName(speaker, trimmedMyName))
            }?.first
            .orEmpty()

        return ParsedWeChatTranscript(
            otherSpeaker = resolvedOther,
            messages = messages
        )
    }

    private fun cleanLine(line: String): String {
        return line.replace("\uFEFF", "").replace("\u200B", "").trim()
    }

    private fun isValidSpeakerHeader(speaker: String, timestamp: String): Boolean {
        if (speaker.isEmpty() || timestamp.isEmpty()) return false
        if (speaker.length > 48) return false
        if (TIMESTAMP_REGEX.matches(speaker)) return false
        return TIMESTAMP_REGEX.matches(timestamp)
    }

    private fun matchesName(speaker: String, target: String): Boolean {
        return speaker.equals(target, ignoreCase = true) ||
            speaker.contains(target, ignoreCase = true)
    }

    private fun matchesAnyKeyword(speaker: String, keywords: List<String>): Boolean {
        return keywords.any { kw -> matchesName(speaker, kw) }
    }
}
