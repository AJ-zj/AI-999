package com.privateai.keyboard

import android.content.Context

class PrefsManager(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getBaseUrl(): String {
        val raw = prefs.getString(KEY_BASE_URL, DEFAULT_BASE_URL) ?: DEFAULT_BASE_URL
        return normalizeUrl(raw)
    }

    fun setBaseUrl(url: String) {
        prefs.edit().putString(KEY_BASE_URL, normalizeUrl(url)).apply()
    }

    fun getApiKey(): String {
        return prefs.getString(KEY_API_KEY, "")?.trim().orEmpty()
    }

    fun setApiKey(apiKey: String) {
        prefs.edit().putString(KEY_API_KEY, apiKey.trim()).apply()
    }

    fun getModel(): String {
        val raw = prefs.getString(KEY_MODEL, DEFAULT_MODEL)?.trim().orEmpty()
        return raw.ifEmpty { DEFAULT_MODEL }
    }

    fun setModel(model: String) {
        val cleaned = model.trim().ifEmpty { DEFAULT_MODEL }
        prefs.edit().putString(KEY_MODEL, cleaned).apply()
    }

    fun getMyPersona(): String {
        return prefs.getString(KEY_MY_PERSONA, "")?.trim().orEmpty()
    }

    fun setMyPersona(persona: String) {
        prefs.edit().putString(KEY_MY_PERSONA, persona.trim()).apply()
    }

    fun getMyWeChatName(): String {
        return prefs.getString(KEY_MY_WECHAT_NAME, "")?.trim().orEmpty()
    }

    fun setMyWeChatName(name: String) {
        prefs.edit().putString(KEY_MY_WECHAT_NAME, name.trim()).apply()
    }

    fun isAutoOverlayEnabled(): Boolean {
        return prefs.getBoolean(KEY_AUTO_OVERLAY_ENABLED, false)
    }

    fun setAutoOverlayEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_OVERLAY_ENABLED, enabled).apply()
    }

    fun getSelectedContactId(): Int {
        return prefs.getInt(KEY_SELECTED_CONTACT_ID, 1)
    }

    fun setSelectedContactId(contactId: Int) {
        prefs.edit().putInt(KEY_SELECTED_CONTACT_ID, contactId).apply()
    }

    fun savePendingNotification(contactId: Int, sender: String, text: String, timestamp: Long) {
        prefs.edit()
            .putInt(KEY_NOTIF_CONTACT_ID, contactId)
            .putString(KEY_NOTIF_SENDER, sender)
            .putString(KEY_NOTIF_TEXT, text)
            .putLong(KEY_NOTIF_TIME, timestamp)
            .apply()
    }

    fun getPendingNotification(): PendingNotification? {
        val text = prefs.getString(KEY_NOTIF_TEXT, "")?.trim().orEmpty()
        if (text.isEmpty()) return null
        val contactId = prefs.getInt(KEY_NOTIF_CONTACT_ID, -1)
        if (contactId <= 0) return null
        val sender = prefs.getString(KEY_NOTIF_SENDER, "").orEmpty()
        val time = prefs.getLong(KEY_NOTIF_TIME, 0L)
        return PendingNotification(contactId = contactId, sender = sender, text = text, timestamp = time)
    }

    fun clearPendingNotification() {
        prefs.edit()
            .remove(KEY_NOTIF_CONTACT_ID)
            .remove(KEY_NOTIF_SENDER)
            .remove(KEY_NOTIF_TEXT)
            .remove(KEY_NOTIF_TIME)
            .apply()
    }

    private fun normalizeUrl(url: String): String {
        val trimmed = url.trim().trimEnd('/')
        if (trimmed.isEmpty()) return DEFAULT_BASE_URL
        return if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            trimmed
        } else {
            "https://$trimmed"
        }
    }

    companion object {
        private const val PREFS_NAME = "ai_keyboard_prefs"
        private const val KEY_BASE_URL = "llm_base_url"
        private const val KEY_API_KEY = "llm_api_key"
        private const val KEY_MODEL = "llm_model"
        private const val KEY_MY_PERSONA = "my_persona"
        private const val KEY_MY_WECHAT_NAME = "my_wechat_name"
        private const val KEY_AUTO_OVERLAY_ENABLED = "auto_overlay_enabled"
        private const val KEY_SELECTED_CONTACT_ID = "selected_contact_id"

        private const val KEY_NOTIF_CONTACT_ID = "pending_notif_contact_id"
        private const val KEY_NOTIF_SENDER = "pending_notif_sender"
        private const val KEY_NOTIF_TEXT = "pending_notif_text"
        private const val KEY_NOTIF_TIME = "pending_notif_time"

        const val DEFAULT_BASE_URL = "https://api.deepseek.com/v1"
        const val DEFAULT_MODEL = "deepseek-chat"
    }
}
