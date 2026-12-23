package com.privateai.keyboard

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

class MessageNotificationService : NotificationListenerService() {

    private val countPrefixRegex = Regex("^\\[\\d+条]\\s*")
    private val splitKeywordsRegex = Regex("[,，|;；]")

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        sbn ?: return
        // 1. 严格限制仅处理常见聊天 App 的通知，其他通知直接丢弃
        if (sbn.packageName !in ALLOWED_PACKAGES) return

        val notification = sbn.notification ?: return
        val extras = notification.extras ?: return

        val rawTitle = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val rawText = (
            extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
                ?: extras.getCharSequence(Notification.EXTRA_TEXT)
            )?.toString()?.trim().orEmpty()

        if (rawTitle.isEmpty() || rawText.isEmpty()) return

        // 2. 严格匹配本地白名单联系人（未开启监听开关的联系人直接忽略）
        val db = LocalDbHelper(this)
        val matchedContact = try {
            val listeningContacts = db.getListeningContacts()
            if (listeningContacts.isEmpty()) {
                null
            } else {
                findMatchedContact(rawTitle, listeningContacts)
            }
        } finally {
            db.close()
        } ?: return

        // 3. 清理微信/QQ 常见的 “[2条] ” 前缀后仅覆盖保存最新一条白名单消息
        val cleanedText = countPrefixRegex.replace(rawText, "").trim()
        if (cleanedText.isEmpty()) return

        val prefs = PrefsManager(this)
        prefs.savePendingNotification(
            contactId = matchedContact.id,
            sender = rawTitle,
            text = cleanedText,
            timestamp = sbn.postTime
        )
    }

    private fun findMatchedContact(title: String, listeningContacts: List<Contact>): Contact? {
        for (contact in listeningContacts) {
            val keywords = if (contact.matchKeyword.isNotBlank()) {
                contact.matchKeyword.split(splitKeywordsRegex)
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
            } else {
                listOf(contact.name.trim()).filter { it.isNotEmpty() }
            }

            if (keywords.any { kw -> title.equals(kw, ignoreCase = true) || title.contains(kw, ignoreCase = true) }) {
                return contact
            }
        }
        return null
    }

    companion object {
        private val ALLOWED_PACKAGES = setOf(
            "com.tencent.mm",          // 微信
            "com.tencent.mobileqq",    // QQ
            "com.alibaba.android.rimet", // 钉钉
            "com.ss.android.lark",     // 飞书
            "org.telegram.messenger"   // Telegram
        )
    }
}
