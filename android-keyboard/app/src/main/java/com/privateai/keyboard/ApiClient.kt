package com.privateai.keyboard

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

object ApiClient {

    private val gson = Gson()
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()

    suspend fun fetchContacts(baseUrl: String): List<Contact> = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url("${baseUrl.trimEnd('/')}/api/contacts")
            .get()
            .build()

        executeRequest(request) { body ->
            val listType = object : TypeToken<List<Contact>>() {}.type
            gson.fromJson<List<Contact>>(body, listType) ?: emptyList()
        }
    }

    suspend fun upsertContact(baseUrl: String, payload: ContactUpsertRequest): Contact =
        withContext(Dispatchers.IO) {
            val requestBody = gson.toJson(payload).toRequestBody(jsonMediaType)
            val request = Request.Builder()
                .url("${baseUrl.trimEnd('/')}/api/contacts")
                .post(requestBody)
                .build()

            executeRequest(request) { body ->
                gson.fromJson(body, Contact::class.java)
            }
        }

    suspend fun suggestReplies(baseUrl: String, payload: SuggestRequest): SuggestResponse =
        withContext(Dispatchers.IO) {
            val requestBody = gson.toJson(payload).toRequestBody(jsonMediaType)
            val request = Request.Builder()
                .url("${baseUrl.trimEnd('/')}/api/suggest")
                .post(requestBody)
                .build()

            executeRequest(request) { body ->
                gson.fromJson(body, SuggestResponse::class.java)
            }
        }

    suspend fun sendFeedback(baseUrl: String, payload: FeedbackRequest) =
        withContext(Dispatchers.IO) {
            val requestBody = gson.toJson(payload).toRequestBody(jsonMediaType)
            val request = Request.Builder()
                .url("${baseUrl.trimEnd('/')}/api/feedback")
                .post(requestBody)
                .build()

            executeRequest(request) { Unit }
        }

    private fun <T> executeRequest(request: Request, parser: (String) -> T): T {
        httpClient.newCall(request).execute().use { response ->
            val bodyString = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val detail = extractErrorDetail(bodyString)
                throw IOException("HTTP ${response.code}: ${detail.ifBlank { response.message }}")
            }
            return parser(bodyString)
        }
    }

    private fun extractErrorDetail(body: String): String {
        if (body.isBlank()) return ""
        return try {
            val obj = gson.fromJson(body, JsonObject::class.java)
            obj?.get("detail")?.asString ?: body.take(120)
        } catch (_: Exception) {
            body.take(120)
        }
    }
}
