package com.privateai.keyboard

import com.google.gson.annotations.SerializedName

data class Contact(
    @SerializedName("id") val id: Int,
    @SerializedName("name") val name: String,
    @SerializedName("relationship") val relationship: String = "",
    @SerializedName("style_notes") val styleNotes: String = "",
    @SerializedName("listen_enabled") val listenEnabled: Boolean = false,
    @SerializedName("match_keyword") val matchKeyword: String = "",
    @SerializedName("created_at") val createdAt: String? = null
) {
    fun displayLabel(): String {
        val base = if (relationship.isNotBlank() && relationship != name) {
            "$name · $relationship"
        } else {
            name
        }
        return if (listenEnabled) "$base [监听]" else base
    }
}

data class PendingNotification(
    val contactId: Int,
    val sender: String,
    val text: String,
    val timestamp: Long
)

data class ChatLog(
    val id: Int,
    val contactId: Int,
    val incomingText: String,
    val chosenReply: String,
    val createdAt: String? = null
)

data class SuggestResponse(
    @SerializedName("r1") val r1: String,
    @SerializedName("r2") val r2: String,
    @SerializedName("r3") val r3: String
)
