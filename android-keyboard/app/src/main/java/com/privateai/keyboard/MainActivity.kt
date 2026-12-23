package com.privateai.keyboard

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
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
    private lateinit var tvApiStatus: TextView
    private lateinit var tvContactFormTitle: TextView
    private lateinit var btnResetForm: TextView
    private lateinit var etContactName: EditText
    private lateinit var etContactRelationship: EditText
    private lateinit var etContactNotes: EditText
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
        tvApiStatus = findViewById(R.id.tvApiStatus)
        tvContactFormTitle = findViewById(R.id.tvContactFormTitle)
        btnResetForm = findViewById(R.id.btnResetForm)
        etContactName = findViewById(R.id.etContactName)
        etContactRelationship = findViewById(R.id.etContactRelationship)
        etContactNotes = findViewById(R.id.etContactNotes)
        tvContactsStatus = findViewById(R.id.tvContactsStatus)
        layoutContactsList = findViewById(R.id.layoutContactsList)

        etBaseUrl.setText(prefs.getBaseUrl())
        etApiKey.setText(prefs.getApiKey())
        etModel.setText(prefs.getModel())

        if (prefs.getApiKey().isNotBlank()) {
            tvApiStatus.text = "已保存本机配置（模型：${prefs.getModel()}），户外 4G/5G 可直连"
        }

        findViewById<TextView>(R.id.btnSaveApiConfig).setOnClickListener {
            saveAndTestApiConfig()
        }

        findViewById<TextView>(R.id.btnOpenImeSettings).setOnClickListener {
            startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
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

        loadContacts()
    }

    override fun onResume() {
        super.onResume()
        loadContacts()
    }

    override fun onDestroy() {
        uiScope.cancel()
        db.close()
        super.onDestroy()
    }

    private fun saveAndTestApiConfig() {
        val baseUrl = etBaseUrl.text.toString().trim()
        val apiKey = etApiKey.text.toString().trim()
        val model = etModel.text.toString().trim()

        prefs.setBaseUrl(baseUrl)
        prefs.setApiKey(apiKey)
        prefs.setModel(model)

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

    private fun loadContacts() {
        val contacts = db.listContacts()
        renderContactList(contacts)
        tvContactsStatus.text = "手机本地库存有 ${contacts.size} 位联系人（离线可用）"
    }

    private fun renderContactList(contacts: List<Contact>) {
        layoutContactsList.removeAllViews()
        val inflater = LayoutInflater.from(this)

        contacts.forEach { contact ->
            val itemView = inflater.inflate(R.layout.item_contact, layoutContactsList, false)
            val logCount = db.countChatLogs(contact.id)
            itemView.findViewById<TextView>(R.id.tvItemName).text = contact.name
            itemView.findViewById<TextView>(R.id.tvItemRelationship).text =
                "${contact.relationship.ifBlank { "未设关系" }} · 已学 $logCount 条"
            itemView.findViewById<TextView>(R.id.tvItemNotes).text =
                contact.styleNotes.ifBlank { "无特殊沟通备注" }

            itemView.setOnClickListener {
                editingContactId = contact.id
                tvContactFormTitle.text = "编辑联系人：${contact.name}"
                btnResetForm.visibility = View.VISIBLE
                etContactName.setText(contact.name)
                etContactRelationship.setText(contact.relationship)
                etContactNotes.setText(contact.styleNotes)
            }
            layoutContactsList.addView(itemView)
        }
    }

    private fun saveContact() {
        val name = etContactName.text.toString().trim()
        val relationship = etContactRelationship.text.toString().trim()
        val notes = etContactNotes.text.toString().trim()

        if (name.isEmpty()) {
            Toast.makeText(this, "请填写联系人昵称", Toast.LENGTH_SHORT).show()
            return
        }

        val isNew = editingContactId == null
        db.upsertContact(
            name = name,
            relationship = relationship,
            styleNotes = notes,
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
    }
}
