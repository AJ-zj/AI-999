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

    private lateinit var etBackendUrl: EditText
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

        etBackendUrl = findViewById(R.id.etBackendUrl)
        tvContactFormTitle = findViewById(R.id.tvContactFormTitle)
        btnResetForm = findViewById(R.id.btnResetForm)
        etContactName = findViewById(R.id.etContactName)
        etContactRelationship = findViewById(R.id.etContactRelationship)
        etContactNotes = findViewById(R.id.etContactNotes)
        tvContactsStatus = findViewById(R.id.tvContactsStatus)
        layoutContactsList = findViewById(R.id.layoutContactsList)

        etBackendUrl.setText(prefs.getBackendUrl())

        findViewById<TextView>(R.id.btnSaveUrl).setOnClickListener {
            val url = etBackendUrl.text.toString().trim()
            prefs.setBackendUrl(url)
            etBackendUrl.setText(prefs.getBackendUrl())
            Toast.makeText(this, "已保存后端地址", Toast.LENGTH_SHORT).show()
            loadContacts()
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

    override fun onDestroy() {
        uiScope.cancel()
        super.onDestroy()
    }

    private fun loadContacts() {
        val baseUrl = prefs.getBackendUrl()
        tvContactsStatus.text = "正在同步联系人..."
        uiScope.launch {
            try {
                val contacts = ApiClient.fetchContacts(baseUrl)
                renderContactList(contacts)
                tvContactsStatus.text = "共 ${contacts.size} 位联系人（已连接 $baseUrl）"
            } catch (e: Exception) {
                layoutContactsList.removeAllViews()
                tvContactsStatus.text = "连接失败：${e.message ?: "请确认手机与电脑在同一局域网且后端已启动"}"
            }
        }
    }

    private fun renderContactList(contacts: List<Contact>) {
        layoutContactsList.removeAllViews()
        val inflater = LayoutInflater.from(this)

        contacts.forEach { contact ->
            val itemView = inflater.inflate(R.layout.item_contact, layoutContactsList, false)
            itemView.findViewById<TextView>(R.id.tvItemName).text = contact.name
            itemView.findViewById<TextView>(R.id.tvItemRelationship).text =
                contact.relationship.ifBlank { "未设关系" }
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

        val baseUrl = prefs.getBackendUrl()
        val request = ContactUpsertRequest(
            id = editingContactId,
            name = name,
            relationship = relationship,
            styleNotes = notes
        )

        uiScope.launch {
            try {
                ApiClient.upsertContact(baseUrl, request)
                Toast.makeText(
                    this@MainActivity,
                    if (editingContactId == null) "已新增联系人" else "已更新联系人",
                    Toast.LENGTH_SHORT
                ).show()
                resetForm()
                loadContacts()
            } catch (e: Exception) {
                Toast.makeText(
                    this@MainActivity,
                    "保存失败：${e.message}",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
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
