package com.privateai.keyboard

import android.content.ClipboardManager
import android.content.Context
import android.inputmethodservice.InputMethodService
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.Spinner
import android.widget.TextView
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class AiKeyboardService : InputMethodService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var prefs: PrefsManager
    private lateinit var db: LocalDbHelper

    private var spinnerContacts: Spinner? = null
    private var tvStatus: TextView? = null
    private var progressLoading: ProgressBar? = null
    private var layoutResults: LinearLayout? = null
    private var replyCards: List<TextView> = emptyList()
    private var intentChips: List<Pair<TextView, String>> = emptyList()

    private var contacts: List<Contact> = emptyList()
    private var selectedContactId: Int = 1
    private var selectedIntent: String = "默认"
    private var lastIncomingText: String = ""
    private var lastSourceWasNotification: Boolean = false
    private var isUnmatchedScreenChat: Boolean = false
    private var lastGeneratedHash: String = ""
    private var hasValidReplies: Boolean = false
    private var suggestJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        prefs = PrefsManager(this)
        db = LocalDbHelper(this)
        selectedContactId = prefs.getSelectedContactId()
    }

    override fun onCreateInputView(): View {
        val root = layoutInflater.inflate(R.layout.keyboard_view, null)

        spinnerContacts = root.findViewById(R.id.spinnerContacts)
        tvStatus = root.findViewById(R.id.tvStatus)
        progressLoading = root.findViewById(R.id.progressLoading)
        layoutResults = root.findViewById(R.id.layoutResults)

        val btnSwitchKeyboard = root.findViewById<TextView>(R.id.btnSwitchKeyboard)
        val btnReadAndGenerate = root.findViewById<TextView>(R.id.btnReadAndGenerate)

        replyCards = listOf(
            root.findViewById(R.id.cardReply1),
            root.findViewById(R.id.cardReply2),
            root.findViewById(R.id.cardReply3)
        )

        intentChips = listOf(
            root.findViewById<TextView>(R.id.chipDefault) to "默认",
            root.findViewById<TextView>(R.id.chipHumor) to "幽默",
            root.findViewById<TextView>(R.id.chipRefuse) to "委婉拒绝",
            root.findViewById<TextView>(R.id.chipShort) to "简短"
        )

        setupIntentChips()
        setupContactsSpinner()
        setupReplyCards()

        btnSwitchKeyboard.setOnClickListener {
            val switched = switchToPreviousInputMethod()
            if (!switched) {
                val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                imm?.showInputMethodPicker()
            }
        }

        btnReadAndGenerate.setOnClickListener {
            readContextAndSuggest(force = true)
        }

        loadContactsFromLocalDb()
        applyInitialHintAndAutoTrigger()
        return root
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        loadContactsFromLocalDb()
        applyInitialHintAndAutoTrigger()
    }

    override fun onDestroy() {
        if (instance === this) { instance = null }
        serviceScope.cancel()
        db.close()
        super.onDestroy()
    }

    private fun setupIntentChips() {
        intentChips.forEach { (chipView, intentLabel) ->
            chipView.setOnClickListener {
                selectedIntent = intentLabel
                refreshIntentChipStyles()
                readContextAndSuggest(force = true)
            }
        }
        refreshIntentChipStyles()
    }

    private fun refreshIntentChipStyles() {
        val selectedTextColor = ContextCompat.getColor(this, R.color.kb_accent_text)
        val unselectedTextColor = ContextCompat.getColor(this, R.color.kb_chip_text)

        intentChips.forEach { (chipView, intentLabel) ->
            val isSelected = intentLabel == selectedIntent
            chipView.setBackgroundResource(
                if (isSelected) R.drawable.bg_chip_selected else R.drawable.bg_chip_unselected
            )
            chipView.setTextColor(if (isSelected) selectedTextColor else unselectedTextColor)
        }
    }

    private fun setupContactsSpinner() {
        spinnerContacts?.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(
                parent: AdapterView<*>?,
                view: View?,
                position: Int,
                id: Long
            ) {
                if (position in contacts.indices) {
                    selectedContactId = contacts[position].id
                    prefs.setSelectedContactId(selectedContactId)
                }
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
    }

    private fun loadContactsFromLocalDb() {
        contacts = db.listContacts()
        val spinner = spinnerContacts ?: return
        val labels = contacts.map { it.displayLabel() }
        val adapter = ArrayAdapter(this, R.layout.item_spinner_contact, labels)
        adapter.setDropDownViewResource(R.layout.item_spinner_contact)
        spinner.adapter = adapter

        val targetIndex = contacts.indexOfFirst { it.id == selectedContactId }.takeIf { it >= 0 } ?: 0
        if (contacts.isNotEmpty()) {
            selectedContactId = contacts[targetIndex].id
            spinner.setSelection(targetIndex, false)
        }
    }

    private fun applyInitialHintAndAutoTrigger() {
        if (prefs.getApiKey().isBlank()) {
            tvStatus?.text = "请先在「AI 聊天嘴替」App 填写 API Key"
            return
        }
        // 自动读取上下文并触发生成（内容未变化时自动跳过，避免重复扣费）
        readContextAndSuggest(force = false)
    }

    private fun autoSelectContactByTitle(title: String): Contact? {
        val matched = ChatAccessibilityService.findContactByTitle(title, contacts) ?: return null
        val matchIndex = contacts.indexOfFirst { it.id == matched.id }
        if (matchIndex >= 0) {
            selectedContactId = matched.id
            prefs.setSelectedContactId(selectedContactId)
            spinnerContacts?.setSelection(matchIndex, false)
        }
        return matched
    }

    private fun setupReplyCards() {
        replyCards.forEach { card ->
            card.setOnClickListener {
                if (!hasValidReplies) return@setOnClickListener
                val replyText = card.text?.toString()?.trim().orEmpty()
                if (replyText.isEmpty()) return@setOnClickListener

                currentInputConnection?.commitText(replyText, 1)

                val incomingSnapshot = lastIncomingText
                val contactIdSnapshot = selectedContactId
                if (lastSourceWasNotification) {
                    prefs.clearPendingNotification()
                    lastSourceWasNotification = false
                }

                if (isUnmatchedScreenChat) {
                    tvStatus?.text = "已填入输入框（群聊/未建档不写入记忆库）"
                } else {
                    try {
                        if (incomingSnapshot.isNotBlank()) {
                            db.addChatLog(contactIdSnapshot, incomingSnapshot, replyText)
                        }
                        db.addConversationMessage(contactIdSnapshot, "me", replyText, "ime")
                        tvStatus?.text = "已填入输入框并记入本地记忆库"
                    } catch (_: Exception) {
                        tvStatus?.text = "已填入输入框"
                    }
                }
            }
        }
    }

    private fun readContextAndSuggest(force: Boolean) {
        val apiKey = prefs.getApiKey()
        if (apiKey.isBlank()) {
            tvStatus?.text = "请先打开「AI 聊天嘴替」App 填写 API Key"
            return
        }

        suggestJob?.cancel()
        suggestJob = serviceScope.launch {
            if (force) {
                tvStatus?.text = "正在识别当前聊天屏幕..."
                setLoading(true)
            }

            // 优先级 1：无障碍服务抓取当前微信/QQ 聊天屏（节点树失败时自动静默截屏 + 本地离线 OCR）
            val a11yService = ChatAccessibilityService.instance
            val screenChat = a11yService?.captureCurrentChatSmart(
                maxMessages = 30,
                allowOcrFallback = true,
                fromManualButton = force
            )
            val a11yDiag = if (a11yService == null) {
                "无障碍未运行"
            } else if (screenChat == null || screenChat.messages.isEmpty()) {
                ChatAccessibilityService.lastCaptureDebug.ifBlank { "未抓到屏幕气泡" }
            } else {
                ""
            }

            val contextMessages: List<ConversationMessage>
            val latestIncoming: String
            val sourceLabel: String
            var transientContact: Contact? = null
            isUnmatchedScreenChat = false

            if (screenChat != null && screenChat.messages.isNotEmpty()) {
                val matched = autoSelectContactByTitle(screenChat.chatTitle)
                if (matched != null) {
                    ChatAccessibilityService.persistScreenMessages(db, matched.id, screenChat.messages)
                } else {
                    // 群聊或未建档联系人：绝不写入其他联系人的记忆库，也不带入别人的人设记忆
                    isUnmatchedScreenChat = true
                    transientContact = Contact(
                        id = -1,
                        name = screenChat.chatTitle.ifBlank { "临时对话" },
                        relationship = if (ChatAccessibilityService.isGroupOrNonChatTitle(screenChat.chatTitle)) "群聊" else "普通联系人"
                    )
                }
                contextMessages = screenChat.messages
                latestIncoming = screenChat.messages.lastOrNull { it.role == "them" }?.content
                    ?: screenChat.messages.last().content
                lastSourceWasNotification = false
                val baseTag = if (screenChat.fromOcr) "OCR 屏幕 ${contextMessages.size} 条" else "屏幕 ${contextMessages.size} 条"
                val titleHint = screenChat.chatTitle.ifBlank { "空" }.take(10)
                sourceLabel = if (matched != null) "$baseTag·${matched.name}" else "$baseTag·未入库($titleHint)"
            } else {
                // 优先级 2：白名单通知队列（本地 SQLite 最近 30 条连续消息）
                val pending = prefs.getPendingNotification()
                if (pending != null) {
                    val matchIndex = contacts.indexOfFirst { it.id == pending.contactId }
                    if (matchIndex >= 0) {
                        selectedContactId = pending.contactId
                        prefs.setSelectedContactId(selectedContactId)
                        spinnerContacts?.setSelection(matchIndex, false)
                    }
                }

                val storedConversation = db.getRecentConversation(selectedContactId, limit = 30)
                if (pending != null && pending.text.isNotBlank()) {
                    contextMessages = storedConversation
                    latestIncoming = pending.text.trim()
                    lastSourceWasNotification = true
                    sourceLabel = "通知 ${contextMessages.size.coerceAtLeast(1)} 条"
                } else {
                    // 优先级 3：剪贴板兜底（优先识别微信多选复制多轮记录，自动跳过疑似 API Key）
                    val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    val clipData = clipboard?.primaryClip
                    val rawClip = if (clipData != null && clipData.itemCount > 0) {
                        clipData.getItemAt(0).coerceToText(this@AiKeyboardService)?.toString()?.trim().orEmpty()
                    } else {
                        ""
                    }
                    val looksLikeApiKey = rawClip.startsWith("sk-") && !rawClip.contains(" ") && rawClip.length >= 20
                    val clipText = if (looksLikeApiKey) "" else rawClip

                    if (clipText.isNotEmpty()) {
                        val myWeChatName = prefs.getMyWeChatName()
                        val selectedContact = contacts.firstOrNull { it.id == selectedContactId }
                        val selectedKeywords = selectedContact?.matchKeywords().orEmpty()
                        val allKeywords = contacts.flatMap { it.matchKeywords() }.distinct()
                        val initialParsed = WeChatTranscriptParser.parse(
                            rawText = clipText,
                            myWeChatName = myWeChatName,
                            contactKeywords = selectedKeywords.ifEmpty { allKeywords }
                        )

                        if (initialParsed != null) {
                            val previousContactId = selectedContactId
                            if (initialParsed.otherSpeaker.isNotBlank()) {
                                autoSelectContactByTitle(initialParsed.otherSpeaker)
                            }
                            val parsed = if (selectedContactId != previousContactId) {
                                val matchedKeywords = contacts
                                    .firstOrNull { it.id == selectedContactId }
                                    ?.matchKeywords()
                                    .orEmpty()
                                WeChatTranscriptParser.parse(
                                    rawText = clipText,
                                    myWeChatName = myWeChatName,
                                    contactKeywords = matchedKeywords
                                ) ?: initialParsed
                            } else {
                                initialParsed
                            }

                            contextMessages = parsed.messages.takeLast(30)
                            latestIncoming = contextMessages.lastOrNull { it.role == "them" }?.content
                                ?: contextMessages.last().content
                            lastSourceWasNotification = false
                            sourceLabel = "微信多轮 ${contextMessages.size} 条"
                        } else {
                            contextMessages = storedConversation
                            latestIncoming = clipText
                            lastSourceWasNotification = false
                            sourceLabel = if (storedConversation.isNotEmpty()) {
                                "剪贴板+${storedConversation.size}条($a11yDiag)"
                            } else {
                                "剪贴板($a11yDiag)"
                            }
                        }
                    } else if (storedConversation.isNotEmpty()) {
                        contextMessages = storedConversation
                        latestIncoming = storedConversation.lastOrNull { it.role == "them" }?.content
                            ?: storedConversation.last().content
                        lastSourceWasNotification = false
                        sourceLabel = "记忆 ${storedConversation.size} 条"
                    } else {
                        setLoading(false)
                        if (force) {
                            tvStatus?.text = if (looksLikeApiKey) {
                                "未读到聊天($a11yDiag)，已自动跳过剪贴板 API 密钥"
                            } else {
                                "未读到聊天($a11yDiag)，剪贴板也为空"
                            }
                        }
                        return@launch
                    }
                }
            }

            val lastCtxMsg = contextMessages.lastOrNull()
            val activeContactKey = transientContact?.name ?: selectedContactId.toString()
            val currentHash = "${activeContactKey}|${selectedIntent}|${latestIncoming}|${contextMessages.size}|${lastCtxMsg?.role}:${lastCtxMsg?.content}".hashCode().toString()
            if (!force && currentHash == lastGeneratedHash && hasValidReplies) {
                setLoading(false)
                return@launch
            }
            lastGeneratedHash = currentHash

            val contact = transientContact
                ?: db.getContact(selectedContactId)
                ?: contacts.firstOrNull()
                ?: Contact(id = 1, name = "默认通用", relationship = "普通联系人")
            val styleSamples = if (contact.id > 0) db.getRecentChatLogs(contact.id, limit = 10) else emptyList()

            lastIncomingText = latestIncoming
            val preview = if (latestIncoming.length > 18) "${latestIncoming.take(18)}..." else latestIncoming
            tvStatus?.text = "[$sourceLabel] 读到：$preview"
            setLoading(true)

            val baseUrl = prefs.getBaseUrl()
            val model = prefs.getModel()
            val persona = prefs.getMyPersona()
            val intent = selectedIntent

            try {
                val response = ApiClient.suggestReplies(
                    baseUrl = baseUrl,
                    apiKey = apiKey,
                    model = model,
                    myPersona = persona,
                    contact = contact,
                    conversationContext = contextMessages,
                    styleSamples = styleSamples,
                    latestIncoming = latestIncoming,
                    intent = intent
                )
                renderSuggestions(listOf(response.r1, response.r2, response.r3))
                tvStatus?.text = "[$sourceLabel] 刚读到：$preview（点卡片填入）"
            } catch (e: Exception) {
                hasValidReplies = false
                tvStatus?.text = "生成失败：${e.message ?: "请检查网络与 API 配置"}"
            } finally {
                setLoading(false)
            }
        }
    }

    private fun renderSuggestions(replies: List<String>) {
        val primaryColor = ContextCompat.getColor(this, R.color.kb_text_primary)
        hasValidReplies = true
        replyCards.forEachIndexed { index, card ->
            card.text = replies.getOrElse(index) { "" }
            card.setTextColor(primaryColor)
        }
    }

    private fun setLoading(loading: Boolean) {
        progressLoading?.visibility = if (loading) View.VISIBLE else View.GONE
        layoutResults?.visibility = if (loading) View.INVISIBLE else View.VISIBLE
    }

    companion object {
        @Volatile
        var instance: AiKeyboardService? = null
            private set

        fun insertTextFromOverlay(text: String): Boolean {
            val svc = instance ?: return false
            val ic = svc.currentInputConnection ?: return false
            return ic.commitText(text, 1)
        }
    }
}
