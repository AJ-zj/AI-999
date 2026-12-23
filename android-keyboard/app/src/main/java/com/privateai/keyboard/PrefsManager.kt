package com.privateai.keyboard

import android.content.Context

class PrefsManager(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getBackendUrl(): String {
        val raw = prefs.getString(KEY_BACKEND_URL, DEFAULT_BACKEND_URL) ?: DEFAULT_BACKEND_URL
        return normalizeUrl(raw)
    }

    fun setBackendUrl(url: String) {
        prefs.edit().putString(KEY_BACKEND_URL, normalizeUrl(url)).apply()
    }

    fun getSelectedContactId(): Int {
        return prefs.getInt(KEY_SELECTED_CONTACT_ID, 1)
    }

    fun setSelectedContactId(contactId: Int) {
        prefs.edit().putInt(KEY_SELECTED_CONTACT_ID, contactId).apply()
    }

    private fun normalizeUrl(url: String): String {
        val trimmed = url.trim().trimEnd('/')
        if (trimmed.isEmpty()) return DEFAULT_BACKEND_URL
        return if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            trimmed
        } else {
            "http://$trimmed"
        }
    }

    companion object {
        private const val PREFS_NAME = "ai_keyboard_prefs"
        private const val KEY_BACKEND_URL = "backend_url"
        private const val KEY_SELECTED_CONTACT_ID = "selected_contact_id"
        const val DEFAULT_BACKEND_URL = "http://192.168.1.100:8000"
    }
}
