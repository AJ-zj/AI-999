package com.privateai.keyboard

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

class MessageNotificationService : NotificationListenerService() {

    private val countPrefixRegex = Regex("^\\[\\d+条]\\s*")

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        sbn ?: return
        // 1. 严格限制仅处理常见聊天 App 的通知，其他通知直接丢弃
        if (sbn.packageName !in ChatAccessibilityService.ALLOWED_PACKAGES) return

        val notification = sbn.notification ?: return
        val extras = notification.extras ?: return

        val rawTitle = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val rawText = (
            extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
                ?: extras.getCharSequence(Notification.EXTRA_TEXT)
            )?.toString()?.trim().orEmpty()

        if (rawTitle.isEmpty() || rawText.isEmpty()) return

        val cleanedText = countPrefixRegex.replace(rawText, "").trim()
        if (cleanedText.isEmpty()) return

        // 2. 严格匹配本地白名单联系人（未开启监听开关的联系人直接忽略）
        val db = LocalDbHelper(this)
        val matchedContact = try {
            val listeningContacts = db.getListeningContacts()
            val matched = findMatchedContact(rawTitle, listeningContacts)
            if (matched != null) {
                // 3. 按时间顺序追加到连续对话表，不再丢弃前几条消息
                db.addConversationMessage(
                    contactId = matched.id,
                    role = "them",
                    content = cleanedText,
                    source = "notif"
                )
            }
            matched
        } finally {
            db.close()
        } ?: return

        // 4. 同时更新最新白名单通知提示（用于键盘自动切人）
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
            val keywords = contact.matchKeywords()
            if (keywords.any { kw -> title.equals(kw, ignoreCase = true) || title.contains(kw, ignoreCase = true) }) {
                return contact
            }
        }
        return null
    }
}
