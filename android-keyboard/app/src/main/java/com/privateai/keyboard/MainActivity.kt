package com.privateai.keyboard

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var prefs: PrefsManager
    private lateinit var db: LocalDbHelper

    private lateinit var etBaseUrl: EditText
    private lateinit var etApiKey: EditText
    private lateinit var etModel: EditText
    private lateinit var etMyPersona: EditText
    private lateinit var etMyWeChatName: EditText
    private lateinit var cbAutoOverlay: CheckBox
    private lateinit var tvApiStatus: TextView
    private lateinit var tvNotifPermissionStatus: TextView
    private lateinit var tvAccessibilityStatus: TextView
    private lateinit var tvContactFormTitle: TextView
    private lateinit var btnResetForm: TextView
    private lateinit var etContactName: EditText
    private lateinit var etContactRelationship: EditText
    private lateinit var etContactNotes: EditText
    private lateinit var etContactMemory: EditText
    private lateinit var etRawTranscript: EditText
    private lateinit var btnSummarizeMemory: TextView
    private lateinit var cbListenEnabled: CheckBox
    private lateinit var etMatchKeyword: EditText
    private lateinit var tvContactsStatus: TextView
    private lateinit var layoutContactsList: LinearLayout

    private var editingContactId: Int? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        prefs = PrefsManager(this)
        db = LocalDbHelper(this)

        etBaseUrl = findViewById(R.id.etBaseUrl)
        etApiKey = findViewById(R.id.etApiKey)
        etModel = findViewById(R.id.etModel)
        etMyPersona = findViewById(R.id.etMyPersona)
        etMyWeChatName = findViewById(R.id.etMyWeChatName)
        cbAutoOverlay = findViewById(R.id.cbAutoOverlay)
        tvApiStatus = findViewById(R.id.tvApiStatus)
        tvNotifPermissionStatus = findViewById(R.id.tvNotifPermissionStatus)
        tvAccessibilityStatus = findViewById(R.id.tvAccessibilityStatus)
        tvContactFormTitle = findViewById(R.id.tvContactFormTitle)
        btnResetForm = findViewById(R.id.btnResetForm)
        etContactName = findViewById(R.id.etContactName)
        etContactRelationship = findViewById(R.id.etContactRelationship)
        etContactNotes = findViewById(R.id.etContactNotes)
        etContactMemory = findViewById(R.id.etContactMemory)
        etRawTranscript = findViewById(R.id.etRawTranscript)
        btnSummarizeMemory = findViewById(R.id.btnSummarizeMemory)
        cbListenEnabled = findViewById(R.id.cbListenEnabled)
        etMatchKeyword = findViewById(R.id.etMatchKeyword)
        tvContactsStatus = findViewById(R.id.tvContactsStatus)
        layoutContactsList = findViewById(R.id.layoutContactsList)

        etBaseUrl.setText(prefs.getBaseUrl())
        etApiKey.setText(prefs.getApiKey())
        etModel.setText(prefs.getModel())
        etMyPersona.setText(prefs.getMyPersona())
        etMyWeChatName.setText(prefs.getMyWeChatName())
        cbAutoOverlay.isChecked = prefs.isAutoOverlayEnabled()

        cbAutoOverlay.setOnCheckedChangeListener { _, isChecked ->
            prefs.setAutoOverlayEnabled(isChecked)
        }

        if (prefs.getApiKey().isNotBlank()) {
            tvApiStatus.text = "已保存本机配置（模型：${prefs.getModel()}），户外 4G/5G 可直连"
        }

        findViewById<TextView>(R.id.btnSaveApiConfig).setOnClickListener {
            saveAndTestApiConfig()
        }

        findViewById<TextView>(R.id.btnOpenImeSettings).setOnClickListener {
            startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
        }

        findViewById<TextView>(R.id.btnOpenNotifSettings).setOnClickListener {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }

        findViewById<TextView>(R.id.btnOpenAccessibilitySettings).setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        btnSummarizeMemory.setOnClickListener {
            summarizeContactMemory()
        }

        btnResetForm.setOnClickListener {
            resetForm()
        }

        findViewById<TextView>(R.id.btnSaveContact).setOnClickListener {
            saveContact()
        }

        findViewById<TextView>(R.id.btnRefreshContacts).setOnClickListener {
            loadContacts()
        }

        updatePermissionStatuses()
        loadContacts()
    }

    override fun onResume() {
        super.onResume()
        updatePermissionStatuses()
        loadContacts()
    }

    override fun onDestroy() {
        uiScope.cancel()
        db.close()
        super.onDestroy()
    }

    private fun updatePermissionStatuses() {
        val enabledListeners = Settings.Secure.getString(
            contentResolver,
            "enabled_notification_listeners"
        ).orEmpty()
        val notifEnabled = enabledListeners.contains(packageName)
        tvNotifPermissionStatus.text = if (notifEnabled) {
            "通知监听权限：已开启（仅追加白名单联系人的连续消息）"
        } else {
            "通知监听权限：未开启（可点上方「通知监听权限」开启）"
        }

        val enabledAccessibility = Settings.Secure.getString(
            contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ).orEmpty()
        val a11ySettingOn = enabledAccessibility.contains(packageName)
        val a11yRunning = ChatAccessibilityService.instance != null
        tvAccessibilityStatus.text = when {
            a11yRunning -> "无障碍读屏权限：运行中（进聊天页自动读对话并浮窗给建议）"
            a11ySettingOn -> "无障碍读屏权限：系统已勾选但服务未启动（请关闭后重开一次开关，或取消省电限制）"
            else -> "无障碍读屏权限：未开启（开启后进聊天页就能自动浮窗给回复）"
        }
    }

    private fun saveAndTestApiConfig() {
        val baseUrl = etBaseUrl.text.toString().trim()
        val apiKey = etApiKey.text.toString().trim()
        val model = etModel.text.toString().trim()
        val persona = etMyPersona.text.toString().trim()
        val myWeChatName = etMyWeChatName.text.toString().trim()

        prefs.setBaseUrl(baseUrl)
        prefs.setApiKey(apiKey)
        prefs.setModel(model)
        prefs.setMyPersona(persona)
        prefs.setMyWeChatName(myWeChatName)
        prefs.setAutoOverlayEnabled(cbAutoOverlay.isChecked)

        etBaseUrl.setText(prefs.getBaseUrl())
        etModel.setText(prefs.getModel())

        if (apiKey.isBlank()) {
            tvApiStatus.text = "配置已保存，但 API Key 为空，无法生成回复"
            Toast.makeText(this, "请填写 API Key", Toast.LENGTH_SHORT).show()
            return
        }

        tvApiStatus.text = "配置已保存，正在测试连通性..."
        uiScope.launch {
            try {
                val reply = ApiClient.testConnection(
                    baseUrl = prefs.getBaseUrl(),
                    apiKey = prefs.getApiKey(),
                    model = prefs.getModel()
                )
                tvApiStatus.text = "连接成功（模型返回：$reply）"
                Toast.makeText(this@MainActivity, "API 连通正常", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                tvApiStatus.text = "连接失败：${e.message ?: "请检查 Base URL / API Key / 模型名"}"
            }
        }
    }

    private fun summarizeContactMemory() {
        val apiKey = prefs.getApiKey()
        if (apiKey.isBlank()) {
            Toast.makeText(this, "请先填写并保存 API Key", Toast.LENGTH_SHORT).show()
            return
        }

        val name = etContactName.text.toString().trim().ifEmpty { "对方" }
        val relationship = etContactRelationship.text.toString().trim()
        val existingMemory = etContactMemory.text.toString().trim()
        val pastedTranscript = etRawTranscript.text.toString().trim()

        val transcript = if (pastedTranscript.isNotEmpty()) {
            val contactKeywords = buildList {
                val rawName = etContactName.text.toString().trim()
                if (rawName.isNotEmpty()) add(rawName)
                val rawKw = etMatchKeyword.text.toString().trim()
                if (rawKw.isNotEmpty()) {
                    addAll(
                        rawKw.split(Regex("[,，|;；]"))
                            .map { it.trim() }
                            .filter { it.isNotEmpty() }
                    )
                }
            }.distinct()
            val parsed = WeChatTranscriptParser.parse(
                rawText = pastedTranscript,
                myWeChatName = prefs.getMyWeChatName(),
                contactKeywords = contactKeywords
            )
            if (parsed != null) {
                parsed.messages.joinToString("\n") { msg ->
                    val who = if (msg.role == "me") "我" else "对方"
                    "$who：${msg.content}"
                }
            } else {
                pastedTranscript
            }
        } else {
            val contactId = editingContactId
            if (contactId == null) {
                Toast.makeText(this, "请先粘贴一段聊天记录，或点击下方已有联系人再总结", Toast.LENGTH_SHORT).show()
                return
            }
            val conv = db.getRecentConversation(contactId, limit = 40)
            val logs = db.getRecentChatLogs(contactId, limit = 20)
            buildString {
                if (conv.isNotEmpty()) {
                    appendLine("【连续对话记录】")
                    conv.forEach { msg ->
                        val who = if (msg.role == "me") "我" else name
                        appendLine("$who：${msg.content}")
                    }
                }
                if (logs.isNotEmpty()) {
                    appendLine("【我曾选用的回复】")
                    logs.forEach { log ->
                        appendLine("$name：${log.incomingText} -> 我：${log.chosenReply}")
                    }
                }
            }.trim()
        }

        if (transcript.isEmpty()) {
            Toast.makeText(this, "没有找到可总结的聊天记录", Toast.LENGTH_SHORT).show()
            return
        }

        btnSummarizeMemory.isEnabled = false
        btnSummarizeMemory.text = "正在提炼长期记忆..."
        uiScope.launch {
            try {
                val summary = ApiClient.summarizeMemory(
                    baseUrl = prefs.getBaseUrl(),
                    apiKey = apiKey,
                    model = prefs.getModel(),
                    contactName = name,
                    relationship = relationship,
                    existingMemory = existingMemory,
                    transcript = transcript
                )
                etContactMemory.setText(summary)
                etRawTranscript.text.clear()
                editingContactId?.let { id ->
                    db.updateLongTermMemory(id, summary)
                    loadContacts()
                }
                Toast.makeText(this@MainActivity, "长期记忆已更新", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                Toast.makeText(this@MainActivity, "总结失败：${e.message}", Toast.LENGTH_LONG).show()
            } finally {
                btnSummarizeMemory.isEnabled = true
                btnSummarizeMemory.text = "AI 总结并更新长期记忆"
            }
        }
    }

    private fun loadContacts() {
        val contacts = db.listContacts()
        val listeningCount = contacts.count { it.listenEnabled }
        renderContactList(contacts)
        tvContactsStatus.text = "共 ${contacts.size} 位联系人（已开启白名单监听：$listeningCount 位）"
    }

    private fun renderContactList(contacts: List<Contact>) {
        layoutContactsList.removeAllViews()
        val inflater = LayoutInflater.from(this)

        contacts.forEach { contact ->
            val itemView = inflater.inflate(R.layout.item_contact, layoutContactsList, false)
            val logCount = db.countChatLogs(contact.id)
            val msgCount = db.countConversationMessages(contact.id)
            val listenTag = if (contact.listenEnabled) " · 监听中" else ""
            itemView.findViewById<TextView>(R.id.tvItemName).text = contact.name
            itemView.findViewById<TextView>(R.id.tvItemRelationship).text =
                "${contact.relationship.ifBlank { "未设关系" }} · 对话 $msgCount / 偏好 $logCount$listenTag"

            val notesLine = buildString {
                if (contact.longTermMemory.isNotBlank()) {
                    append("记忆：${contact.longTermMemory.replace('\n', ' ').take(48)}")
                    if (contact.longTermMemory.length > 48) append("...")
                } else {
                    append(contact.styleNotes.ifBlank { "无特殊沟通备注" })
                }
                if (contact.listenEnabled && contact.matchKeyword.isNotBlank()) {
                    append("\n匹配备注：${contact.matchKeyword}")
                }
            }
            itemView.findViewById<TextView>(R.id.tvItemNotes).text = notesLine

            itemView.setOnClickListener {
                editingContactId = contact.id
                tvContactFormTitle.text = "编辑联系人：${contact.name}"
                btnResetForm.visibility = View.VISIBLE
                etContactName.setText(contact.name)
                etContactRelationship.setText(contact.relationship)
                etContactNotes.setText(contact.styleNotes)
                etContactMemory.setText(contact.longTermMemory)
                etRawTranscript.text.clear()
                cbListenEnabled.isChecked = contact.listenEnabled
                etMatchKeyword.setText(contact.matchKeyword)
            }
            layoutContactsList.addView(itemView)
        }
    }

    private fun saveContact() {
        val name = etContactName.text.toString().trim()
        val relationship = etContactRelationship.text.toString().trim()
        val notes = etContactNotes.text.toString().trim()
        val memory = etContactMemory.text.toString().trim()
        val listenEnabled = cbListenEnabled.isChecked
        val matchKeyword = etMatchKeyword.text.toString().trim()

        if (name.isEmpty()) {
            Toast.makeText(this, "请填写联系人昵称", Toast.LENGTH_SHORT).show()
            return
        }

        val isNew = editingContactId == null
        db.upsertContact(
            name = name,
            relationship = relationship,
            styleNotes = notes,
            longTermMemory = memory,
            listenEnabled = listenEnabled,
            matchKeyword = matchKeyword,
            contactId = editingContactId
        )
        Toast.makeText(
            this,
            if (isNew) "已新增联系人" else "已更新联系人",
            Toast.LENGTH_SHORT
        ).show()
        resetForm()
        loadContacts()
    }

    private fun resetForm() {
        editingContactId = null
        tvContactFormTitle.text = "新增联系人档案"
        btnResetForm.visibility = View.GONE
        etContactName.text.clear()
        etContactRelationship.text.clear()
        etContactNotes.text.clear()
        etContactMemory.text.clear()
        etRawTranscript.text.clear()
        cbListenEnabled.isChecked = false
        etMatchKeyword.text.clear()
    }
}
