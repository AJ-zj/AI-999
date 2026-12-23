package com.privateai.keyboard

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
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
    private val fenceRegex = Regex("```(?:json)?\\s*(\\{.*?\\})\\s*```", RegexOption.DOT_MATCHES_ALL)
    private val braceRegex = Regex("\\{.*\\}", RegexOption.DOT_MATCHES_ALL)

    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()

    suspend fun suggestReplies(
        baseUrl: String,
        apiKey: String,
        model: String,
        contact: Contact,
        history: List<ChatLog>,
        incomingText: String,
        intent: String
    ): SuggestResponse = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) {
            throw IOException("请先在「AI 聊天嘴替」App 中配置 API Key")
        }

        val systemPrompt = buildSystemPrompt(contact, history, intent)
        val userPrompt = "对方刚发来：${incomingText.trim()}\n请给我 3 条可直接发送的回复。"

        val rawContent = try {
            requestChatCompletion(
                baseUrl = baseUrl,
                apiKey = apiKey,
                model = model,
                systemPrompt = systemPrompt,
                userPrompt = userPrompt,
                useJsonObjectFormat = true
            )
        } catch (e: IOException) {
            if (e.message?.contains("response_format", ignoreCase = true) == true) {
                requestChatCompletion(
                    baseUrl = baseUrl,
                    apiKey = apiKey,
                    model = model,
                    systemPrompt = systemPrompt,
                    userPrompt = userPrompt,
                    useJsonObjectFormat = false
                )
            } else {
                throw e
            }
        }

        parseSuggestions(rawContent)
    }

    suspend fun testConnection(baseUrl: String, apiKey: String, model: String): String =
        withContext(Dispatchers.IO) {
            if (apiKey.isBlank()) {
                throw IOException("请先填入 API Key")
            }
            val reply = requestChatCompletion(
                baseUrl = baseUrl,
                apiKey = apiKey,
                model = model,
                systemPrompt = "你是一个连通性测试助手，只回复两个字：正常",
                userPrompt = "测试连接",
                useJsonObjectFormat = false
            )
            reply.trim().ifEmpty { "连接成功" }
        }

    private fun requestChatCompletion(
        baseUrl: String,
        apiKey: String,
        model: String,
        systemPrompt: String,
        userPrompt: String,
        useJsonObjectFormat: Boolean
    ): String {
        val messages = JsonArray().apply {
            add(JsonObject().apply {
                addProperty("role", "system")
                addProperty("content", systemPrompt)
            })
            add(JsonObject().apply {
                addProperty("role", "user")
                addProperty("content", userPrompt)
            })
        }

        val payload = JsonObject().apply {
            addProperty("model", model)
            add("messages", messages)
            addProperty("temperature", 0.8)
            if (useJsonObjectFormat) {
                add("response_format", JsonObject().apply {
                    addProperty("type", "json_object")
                })
            }
        }

        val endpoint = buildCompletionsUrl(baseUrl)
        val request = Request.Builder()
            .url(endpoint)
            .addHeader("Authorization", "Bearer $apiKey")
            .addHeader("Content-Type", "application/json")
            .post(gson.toJson(payload).toRequestBody(jsonMediaType))
            .build()

        httpClient.newCall(request).execute().use { response ->
            val bodyString = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val detail = extractErrorMessage(bodyString)
                throw IOException("HTTP ${response.code}: ${detail.ifBlank { response.message }}")
            }

            val root = gson.fromJson(bodyString, JsonObject::class.java)
            val choices = root?.getAsJsonArray("choices")
            val firstChoice = choices?.firstOrNull()?.asJsonObject
            val message = firstChoice?.getAsJsonObject("message")
            return message?.get("content")?.asString.orEmpty()
        }
    }

    private fun buildCompletionsUrl(baseUrl: String): String {
        val trimmed = baseUrl.trim().trimEnd('/')
        return if (trimmed.endsWith("/chat/completions")) {
            trimmed
        } else {
            "$trimmed/chat/completions"
        }
    }

    private fun buildSystemPrompt(
        contact: Contact,
        history: List<ChatLog>,
        intent: String
    ): String {
        val historyBlock = if (history.isEmpty()) {
            "暂无历史记录，请依据人物关系给出最自然的真人日常口吻。"
        } else {
            history.mapIndexed { idx, item ->
                "${idx + 1}. 对方：「${item.incomingText}」 -> 我回：「${item.chosenReply}」"
            }.joinToString("\n")
        }

        val relationship = contact.relationship.ifBlank { "普通联系人" }
        val notes = contact.styleNotes.ifBlank { "无特殊要求" }
        val targetIntent = intent.ifBlank { "默认" }

        return """
            你是一个替用户在微信/聊天软件里写日常回复的真人嘴替，不要让对方看出任何 AI 痕迹。

            【当前聊天对象档案】
            - 昵称：${contact.name}
            - 与我的关系：$relationship
            - 沟通注意事项：$notes

            【我最近和该对象真实选用过的历史回复（Few-shot 说话风格样本）】
            $historyBlock

            【本次回复意图】
            $targetIntent

            【铁律要求】
            1. 严禁客服腔（绝对不能出现“好的亲”“没问题的”“非常感谢您的理解”“如果有任何需要请随时告诉我”等话术）。
            2. 严禁油腻、说教、书面语或翻译腔，必须像真人在手机上随手敲出来的口语。
            3. 每条回复尽量简短有力，严格控制在 30 个汉字以内（标点可少用甚至不用，符合真实聊天习惯）。
            4. 充分模仿【历史回复】里用户的用词习惯、语气长度和标点风格。
            5. 严格只输出一个合法 JSON 对象，格式固定为：
            {"r1": "第一条回复", "r2": "第二条回复", "r3": "第三条回复"}
            不要输出任何 Markdown 代码块标记或多余解释。
        """.trimIndent()
    }

    private fun parseSuggestions(rawText: String): SuggestResponse {
        var cleaned = rawText.trim()
        val fenceMatch = fenceRegex.find(cleaned)
        if (fenceMatch != null) {
            cleaned = fenceMatch.groupValues[1]
        }

        val obj = try {
            gson.fromJson(cleaned, JsonObject::class.java)
        } catch (_: Exception) {
            val braceMatch = braceRegex.find(cleaned)
                ?: throw IOException("模型返回格式非 JSON：${rawText.take(120)}")
            try {
                gson.fromJson(braceMatch.value, JsonObject::class.java)
            } catch (e: Exception) {
                throw IOException("解析模型 JSON 失败：${e.message}")
            }
        }

        val r1 = obj?.get("r1")?.asString?.trim().orEmpty()
        val r2 = obj?.get("r2")?.asString?.trim().orEmpty()
        val r3 = obj?.get("r3")?.asString?.trim().orEmpty()
        if (r1.isEmpty() || r2.isEmpty() || r3.isEmpty()) {
            throw IOException("模型返回的 r1/r2/r3 字段不完整")
        }
        return SuggestResponse(r1 = r1, r2 = r2, r3 = r3)
    }

    private fun extractErrorMessage(body: String): String {
        if (body.isBlank()) return ""
        return try {
            val obj = gson.fromJson(body, JsonObject::class.java)
            val errObj = obj?.getAsJsonObject("error")
            errObj?.get("message")?.asString
                ?: obj?.get("detail")?.asString
                ?: obj?.get("message")?.asString
                ?: body.take(140)
        } catch (_: Exception) {
            body.take(140)
        }
    }
}
