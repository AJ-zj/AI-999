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

data class ContactUpsertRequest(
    @SerializedName("id") val id: Int? = null,
    @SerializedName("name") val name: String,
    @SerializedName("relationship") val relationship: String,
    @SerializedName("style_notes") val styleNotes: String
)

data class SuggestRequest(
    @SerializedName("contact_id") val contactId: Int,
    @SerializedName("incoming_text") val incomingText: String,
    @SerializedName("intent") val intent: String = "默认"
)

data class SuggestResponse(
    @SerializedName("r1") val r1: String,
    @SerializedName("r2") val r2: String,
    @SerializedName("r3") val r3: String
)

data class FeedbackRequest(
    @SerializedName("contact_id") val contactId: Int,
    @SerializedName("incoming_text") val incomingText: String,
    @SerializedName("chosen_reply") val chosenReply: String
)
