package com.privateai.keyboard

import com.google.gson.annotations.SerializedName

data class Contact(
    @SerializedName("id") val id: Int,
    @SerializedName("name") val name: String,
    @SerializedName("relationship") val relationship: String = "",
    @SerializedName("style_notes") val styleNotes: String = "",
    @SerializedName("created_at") val createdAt: String? = null
) {
    fun displayLabel(): String {
        return if (relationship.isNotBlank() && relationship != name) {
            "$name · $relationship"
        } else {
            name
        }
    }
}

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
