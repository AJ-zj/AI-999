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

    private var spinnerContacts: Spinner? = null
    private var tvStatus: TextView? = null
    private var progressLoading: ProgressBar? = null
    private var layoutResults: LinearLayout? = null
    private var replyCards: List<TextView> = emptyList()
    private var intentChips: List<Pair<TextView, String>> = emptyList()

    private var contacts: List<Contact> = listOf(
        Contact(id = 1, name = "默认通用", relationship = "普通联系人")
    )
    private var selectedContactId: Int = 1
    private var selectedIntent: String = "默认"
    private var lastIncomingText: String = ""
    private var hasValidReplies: Boolean = false
    private var suggestJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        prefs = PrefsManager(this)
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
            readClipboardAndSuggest()
        }

        loadContactsFromBackend()
        return root
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        loadContactsFromBackend()
    }

    override fun onDestroy() {
        serviceScope.cancel()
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
        bindContactsToSpinner()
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

    private fun bindContactsToSpinner() {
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

    private fun loadContactsFromBackend() {
        val baseUrl = prefs.getBackendUrl()
        serviceScope.launch {
            try {
                val remoteContacts = ApiClient.fetchContacts(baseUrl)
                if (remoteContacts.isNotEmpty()) {
                    contacts = remoteContacts
                    bindContactsToSpinner()
                }
            } catch (_: Exception) {
                // 网络暂不可达时保留当前列表，生成时再提示具体错误
            }
        }
    }

    private fun setupReplyCards() {
        replyCards.forEach { card ->
            card.setOnClickListener {
                if (!hasValidReplies) return@setOnClickListener
                val replyText = card.text?.toString()?.trim().orEmpty()
                if (replyText.isEmpty()) return@setOnClickListener

                currentInputConnection?.commitText(replyText, 1)
                tvStatus?.text = "已上屏，正在记录偏好..."

                val incomingSnapshot = lastIncomingText
                val contactIdSnapshot = selectedContactId
                val baseUrl = prefs.getBackendUrl()

                serviceScope.launch {
                    try {
                        ApiClient.sendFeedback(
                            baseUrl = baseUrl,
                            payload = FeedbackRequest(
                                contactId = contactIdSnapshot,
                                incomingText = incomingSnapshot,
                                chosenReply = replyText
                            )
                        )
                        tvStatus?.text = "已上屏并记录到本地记忆库"
                    } catch (_: Exception) {
                        tvStatus?.text = "已上屏（偏好同步失败，请检查后端）"
                    }
                }
            }
        }
    }

    private fun readClipboardAndSuggest() {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val clipData = clipboard?.primaryClip
        val rawText = if (clipData != null && clipData.itemCount > 0) {
            clipData.getItemAt(0).coerceToText(this)?.toString()?.trim().orEmpty()
        } else {
            ""
        }

        if (rawText.isEmpty()) {
            tvStatus?.text = "剪贴板为空，请先复制对方发来的消息"
            return
        }

        lastIncomingText = rawText
        val preview = if (rawText.length > 24) "${rawText.take(24)}..." else rawText
        tvStatus?.text = "正在为「$preview」生成（$selectedIntent）..."
        setLoading(true)

        suggestJob?.cancel()
        val baseUrl = prefs.getBackendUrl()
        val contactId = selectedContactId
        val intent = selectedIntent

        suggestJob = serviceScope.launch {
            try {
                val response = ApiClient.suggestReplies(
                    baseUrl = baseUrl,
                    payload = SuggestRequest(
                        contactId = contactId,
                        incomingText = rawText,
                        intent = intent
                    )
                )
                renderSuggestions(listOf(response.r1, response.r2, response.r3))
                tvStatus?.text = "点击任意卡片直接上屏"
            } catch (e: Exception) {
                hasValidReplies = false
                tvStatus?.text = "生成失败：${e.message ?: "请检查后端地址与网络"}"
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
