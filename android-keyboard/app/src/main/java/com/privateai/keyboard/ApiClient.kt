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
        myPersona: String,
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
            myPersona = myPersona,
            contact = contact,
            conversationContext = conversationContext,
            styleSamples = styleSamples,
            intent = intent
        )

        val lastIsMe = conversationContext.lastOrNull()?.role == "me"
        val userPrompt = buildString {
            if (lastIsMe) {
                append("最后一句是我刚发的（「")
                append(conversationContext.last().content.trim())
                append("」），对方还没回。请结合上面上下文，给出 3 条自然的补一句 / 追问 / 轻松推进话题的微信短句，不要自问自答。\n每条严格控制在 5~18 个汉字以内（r3 为 4~10 字），严禁复述或讲道理。")
            } else if (conversationContext.isNotEmpty()) {
                append("结合上面上下文的来龙去脉，顺着对方情绪直接接话或短句吐槽，严禁复述对方原话：「")
                append(latestIncoming.trim())
                append("」。\n给出 3 条我可以直接发微信的短句回复，每条严格控制在 5~18 个汉字以内（r3 为 4~10 字）。")
            } else {
                append("对方发来：「${latestIncoming.trim()}」\n严禁复述对方原话，给出 3 条 5~18 个汉字以内的微信短句回复（r3 为 4~10 字）。")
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
            addProperty("temperature", 0.75)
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
        myPersona: String,
        contact: Contact,
        conversationContext: List<ConversationMessage>,
        styleSamples: List<ChatLog>,
        intent: String
    ): String {
        val personaBlock = myPersona.ifBlank { "普通年轻人日常微信口吻：自然、简短、不端着、不说废话。" }
        val relationship = contact.relationship.ifBlank { "普通联系人" }
        val notes = contact.styleNotes.ifBlank { "无特殊要求" }
        val memoryBlock = contact.longTermMemory.ifBlank { "暂无长期记忆。" }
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

        val lastIsMe = conversationContext.lastOrNull()?.role == "me"
        val turnStateBlock = if (lastIsMe) {
            "最后一句是我刚发的，请给出自然的补一句 / 追问 / 轻松推进话题建议，不要自问自答。"
        } else {
            "最后一句是对方发的，直接顺着情绪接话或短句吐槽，不要复述对方原话。"
        }

        return """
            你是用户本人在微信/QQ 里的真人替身。你要写出的不是“AI 生成的漂亮话”，而是用户低头瞄一眼手机随手敲出去的真实短句。

            【我本人的说话风格与人设】
            $personaBlock

            【当前聊天对象】
            - 昵称：${contact.name}
            - 关系：$relationship
            - 沟通注意事项：$notes

            【长期记忆与背景事实】
            $memoryBlock

            【最近连续对话（按时间从早到晚，注意分清谁说了什么）】
            $contextBlock

            【当前对话状态】
            $turnStateBlock

            【我过去真实选过的回复样本（优先模仿长度、标点、用词习惯）】
            $samplesBlock

            【本次回复意图】
            $targetIntent

            【3 条回复必须有明显区分度】
            - r1：自然贴切接情绪（5~18 字，直接顺着接话或推进）
            - r2：轻松吐槽/共情（5~18 字，不油腻、不舔、不尬夸）
            - r3：更短更干脆（4~10 字，随手就能发）

            【去 AI 味铁律】
            - 严格模仿真实短句微信节奏：每条回复严格控制在 5~18 个汉字以内（r3 为 4~10 字）。
            - 严禁复述对方原话（禁止把对方讲的事情再总结一遍）。
            - 严禁长篇讲道理、说教或给建议（如“以后一定要……”“别跟这种人置气”“早点休息多喝热水”）。
            - 少用句号、感叹号、波浪号和 emoji，顺着情绪直接接话或短句吐槽。
            - 反面教材（严禁出现）：
              × “好的没问题，辛苦你啦！”
              × “听起来很不错呢，我们可以一起去哦~”
              × “别跟这种人置气了，以后一定要远离”
              × 把对方的话换个词再复述一遍
            - 严格只输出合法 JSON：
              {"r1": "...", "r2": "...", "r3": "..."}
              不要输出 Markdown 代码块或任何多余解释。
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
