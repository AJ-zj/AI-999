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
    private var hasValidReplies: Boolean = false
    private var suggestJob: Job? = null

    override fun onCreate() {
        super.onCreate()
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
            readMessageAndSuggest()
        }

        loadContactsFromLocalDb()
        applyPendingNotificationHint()
        return root
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        loadContactsFromLocalDb()
        applyPendingNotificationHint()
    }

    override fun onDestroy() {
        serviceScope.cancel()
        db.close()
        super.onDestroy()
    }

    private fun setupIntentChips() {
        intentChips.forEach { (chipView, intentLabel) ->
            chipView.setOnClickListener {
                selectedIntent = intentLabel
                refreshIntentChipStyles()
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

    private fun applyPendingNotificationHint() {
        val pending = prefs.getPendingNotification() ?: return
        // 如果存在白名单新消息，自动切换到对应联系人
        val matchIndex = contacts.indexOfFirst { it.id == pending.contactId }
        if (matchIndex >= 0) {
            selectedContactId = pending.contactId
            prefs.setSelectedContactId(selectedContactId)
            spinnerContacts?.setSelection(matchIndex, false)
        }
        val preview = if (pending.text.length > 22) "${pending.text.take(22)}..." else pending.text
        tvStatus?.text = "新消息「${pending.sender}」：$preview"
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

                if (incomingSnapshot.isNotBlank()) {
                    try {
                        db.addChatLog(contactIdSnapshot, incomingSnapshot, replyText)
                        tvStatus?.text = "已上屏并记入手机本地记忆库"
                    } catch (_: Exception) {
                        tvStatus?.text = "已上屏"
                    }
                } else {
                    tvStatus?.text = "已上屏"
                }
            }
        }
    }

    private fun readMessageAndSuggest() {
        val apiKey = prefs.getApiKey()
        if (apiKey.isBlank()) {
            tvStatus?.text = "请先打开「AI 聊天嘴替」App 填写 API Key"
            return
        }

        // 1. 优先读取白名单通知捕获到的最新消息
        val pending = prefs.getPendingNotification()
        val rawText: String
        val sourceLabel: String
        if (pending != null && pending.text.isNotBlank()) {
            rawText = pending.text.trim()
            lastSourceWasNotification = true
            sourceLabel = "通知「${pending.sender}」"
            val matchIndex = contacts.indexOfFirst { it.id == pending.contactId }
            if (matchIndex >= 0) {
                selectedContactId = pending.contactId
                prefs.setSelectedContactId(selectedContactId)
                spinnerContacts?.setSelection(matchIndex, false)
            }
        } else {
            // 2. 无新通知时自动回退读取剪贴板
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            val clipData = clipboard?.primaryClip
            rawText = if (clipData != null && clipData.itemCount > 0) {
                clipData.getItemAt(0).coerceToText(this)?.toString()?.trim().orEmpty()
            } else {
                ""
            }
            lastSourceWasNotification = false
            sourceLabel = "剪贴板"
        }

        if (rawText.isEmpty()) {
            tvStatus?.text = "暂无白名单新消息，剪贴板也为空"
            return
        }

        val contact = db.getContact(selectedContactId)
            ?: contacts.firstOrNull()
            ?: Contact(id = 1, name = "默认通用", relationship = "普通联系人")
        val history = db.getRecentChatLogs(contact.id, limit = 10)

        lastIncomingText = rawText
        val preview = if (rawText.length > 20) "${rawText.take(20)}..." else rawText
        tvStatus?.text = "[$sourceLabel] 正在生成（$selectedIntent）：$preview"
        setLoading(true)

        suggestJob?.cancel()
        val baseUrl = prefs.getBaseUrl()
        val model = prefs.getModel()
        val intent = selectedIntent

        suggestJob = serviceScope.launch {
            try {
                val response = ApiClient.suggestReplies(
                    baseUrl = baseUrl,
                    apiKey = apiKey,
                    model = model,
                    contact = contact,
                    history = history,
                    incomingText = rawText,
                    intent = intent
                )
                renderSuggestions(listOf(response.r1, response.r2, response.r3))
                tvStatus?.text = "点击任意卡片直接上屏（来源：$sourceLabel）"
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
}
