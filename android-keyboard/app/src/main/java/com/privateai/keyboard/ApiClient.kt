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
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()

    suspend fun suggestReplies(
        baseUrl: String,
        apiKey: String,
        model: String,
        contact: Contact,
        conversationContext: List<ConversationMessage>,
        styleSamples: List<ChatLog>,
        latestIncoming: String,
        intent: String
    ): SuggestResponse = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) {
            throw IOException("请先在「AI 聊天嘴替」App 中配置 API Key")
        }

        val systemPrompt = buildSystemPrompt(
            contact = contact,
            conversationContext = conversationContext,
            styleSamples = styleSamples,
            intent = intent
        )

        val userPrompt = buildString {
            if (conversationContext.isNotEmpty()) {
                append("请结合上面的完整对话上下文和长期记忆，重点回应对方最后说的这句：「")
                append(latestIncoming.trim())
                append("」。\n给出 3 条角度不同、可以直接发出去的真人回复。")
            } else {
                append("对方刚发来：「${latestIncoming.trim()}」\n给出 3 条角度不同、可以直接发出去的真人回复。")
            }
        }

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

    suspend fun summarizeMemory(
        baseUrl: String,
        apiKey: String,
        model: String,
        contactName: String,
        relationship: String,
        existingMemory: String,
        transcript: String
    ): String = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) {
            throw IOException("请先填写 API Key")
        }
        if (transcript.isBlank()) {
            throw IOException("没有可供总结的聊天记录")
        }

        val systemPrompt = """
            你是一个私人聊天记忆整理助手。请根据提供的聊天记录和已有记忆，提炼出简短、准确、有助于未来自然回复的「长期记忆」。
            要求：
            1. 用简洁中文分点列出（不超过 250 字），只记录客观事实和实用语境：
               - 近期正在聊的事 / 未完成的约定
               - 对方的喜好、状态、禁忌或沟通雷点
               - 两人常用的称呼、共同梗或互动节奏
            2. 合并更新已有记忆，去掉重复或过时的废话，不要编造原文没有的内容。
            3. 直接输出整理后的纯文本记忆内容，不要寒暄或解释。
        """.trimIndent()

        val userPrompt = """
            【联系人】$contactName（关系：${relationship.ifBlank { "未填写" }}）
            【已有记忆】${existingMemory.ifBlank { "暂无" }}
            【新聊天记录】
            ${transcript.take(6000)}
        """.trimIndent()

        requestChatCompletion(
            baseUrl = baseUrl,
            apiKey = apiKey,
            model = model,
            systemPrompt = systemPrompt,
            userPrompt = userPrompt,
            useJsonObjectFormat = false
        ).trim()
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
            addProperty("temperature", 0.85)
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
        conversationContext: List<ConversationMessage>,
        styleSamples: List<ChatLog>,
        intent: String
    ): String {
        val relationship = contact.relationship.ifBlank { "普通联系人" }
        val notes = contact.styleNotes.ifBlank { "无特殊要求" }
        val memoryBlock = contact.longTermMemory.ifBlank { "暂无长期记忆，结合下方连续对话自然衔接。" }
        val targetIntent = intent.ifBlank { "默认" }

        val contextBlock = if (conversationContext.isEmpty()) {
            "暂无多轮上下文。"
        } else {
            conversationContext.joinToString("\n") { msg ->
                val speaker = if (msg.role == "me") "我" else contact.name
                "$speaker：${msg.content}"
            }
        }

        val samplesBlock = if (styleSamples.isEmpty()) {
            "暂无历史偏好样本。"
        } else {
            styleSamples.mapIndexed { idx, item ->
                "${idx + 1}. 对方：「${item.incomingText}」 -> 我回：「${item.chosenReply}」"
            }.joinToString("\n")
        }

        return """
            你是一个替用户在微信/QQ 里写日常回复的真人嘴替，核心目标是“真正听懂前因后果 + 完全没有 AI 痕迹”。

            【聊天对象档案】
            - 昵称：${contact.name}
            - 关系：$relationship
            - 沟通注意事项：$notes

            【长期记忆与背景事实】
            $memoryBlock

            【最近连续对话上下文（按时间从早到晚）】
            $contextBlock

            【我过去真实选用过的回复样本（模仿我的用词、语气长度和标点习惯）】
            $samplesBlock

            【本次回复意图】
            $targetIntent

            【3 条回复必须拉开不同角度】
            - r1：自然接话/推进（最贴合当前语境、像我平时随手敲出来的）
            - r2：带点轻松情绪/小调侃或共情（不油腻、不尬聊）
            - r3：简短利落收尾或给台阶/换个轻巧角度（不拖沓、不废话）

            【铁律】
            1. 严禁只盯着最后一句死板复读，必须回应整段上下文里真正的重点。
            2. 严禁客服腔、说教、书面语、翻译腔（禁用“好的亲”“没问题的”“感谢理解”“随时告诉我”等）。
            3. 口语化、像真人在手机上发微信；每条严格控制在 30 个汉字以内，标点少用或不用。
            4. 严格只输出合法 JSON 对象：
            {"r1": "...", "r2": "...", "r3": "..."}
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
