package com.privateai.keyboard

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

class LocalDbHelper(context: Context) :
    SQLiteOpenHelper(context.applicationContext, DB_NAME, null, DB_VERSION) {

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.setForeignKeyConstraintsEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS contacts (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                name TEXT NOT NULL,
                relationship TEXT NOT NULL DEFAULT '',
                style_notes TEXT NOT NULL DEFAULT '',
                long_term_memory TEXT NOT NULL DEFAULT '',
                listen_enabled INTEGER NOT NULL DEFAULT 0,
                match_keyword TEXT NOT NULL DEFAULT '',
                created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS chat_logs (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                contact_id INTEGER NOT NULL,
                incoming_text TEXT NOT NULL,
                chosen_reply TEXT NOT NULL,
                created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
                FOREIGN KEY (contact_id) REFERENCES contacts(id) ON DELETE CASCADE
            )
            """.trimIndent()
        )
        createConversationTable(db)

        insertDefaultContact(db, "默认通用", "普通联系人", "自然随和、简洁口语化，不卑不亢")
        insertDefaultContact(db, "朋友", "朋友", "熟人语气、轻松幽默，可以适当用口语词或简短吐槽")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE contacts ADD COLUMN listen_enabled INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE contacts ADD COLUMN match_keyword TEXT NOT NULL DEFAULT ''")
        }
        if (oldVersion < 3) {
            db.execSQL("ALTER TABLE contacts ADD COLUMN long_term_memory TEXT NOT NULL DEFAULT ''")
            createConversationTable(db)
        }
    }

    private fun createConversationTable(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS conversation_messages (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                contact_id INTEGER NOT NULL,
                role TEXT NOT NULL,
                content TEXT NOT NULL,
                source TEXT NOT NULL DEFAULT '',
                created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
                FOREIGN KEY (contact_id) REFERENCES contacts(id) ON DELETE CASCADE
            )
            """.trimIndent()
        )
    }

    private fun insertDefaultContact(
        db: SQLiteDatabase,
        name: String,
        relationship: String,
        styleNotes: String
    ) {
        val values = ContentValues().apply {
            put("name", name)
            put("relationship", relationship)
            put("style_notes", styleNotes)
            put("long_term_memory", "")
            put("listen_enabled", 0)
            put("match_keyword", "")
        }
        db.insert("contacts", null, values)
    }

    fun listContacts(): List<Contact> {
        val result = mutableListOf<Contact>()
        readableDatabase.rawQuery(
            """
            SELECT id, name, relationship, style_notes, long_term_memory, listen_enabled, match_keyword, created_at
            FROM contacts
            ORDER BY id ASC
            """.trimIndent(),
            null
        ).use { cursor ->
            while (cursor.moveToNext()) {
                result.add(readContact(cursor))
            }
        }
        return result
    }

    fun getListeningContacts(): List<Contact> {
        val result = mutableListOf<Contact>()
        readableDatabase.rawQuery(
            """
            SELECT id, name, relationship, style_notes, long_term_memory, listen_enabled, match_keyword, created_at
            FROM contacts
            WHERE listen_enabled = 1
            ORDER BY id ASC
            """.trimIndent(),
            null
        ).use { cursor ->
            while (cursor.moveToNext()) {
                result.add(readContact(cursor))
            }
        }
        return result
    }

    fun getContact(contactId: Int): Contact? {
        readableDatabase.rawQuery(
            """
            SELECT id, name, relationship, style_notes, long_term_memory, listen_enabled, match_keyword, created_at
            FROM contacts
            WHERE id = ?
            """.trimIndent(),
            arrayOf(contactId.toString())
        ).use { cursor ->
            if (cursor.moveToFirst()) {
                return readContact(cursor)
            }
        }
        return null
    }

    private fun readContact(cursor: Cursor): Contact {
        return Contact(
            id = cursor.getInt(0),
            name = cursor.getString(1),
            relationship = cursor.getString(2) ?: "",
            styleNotes = cursor.getString(3) ?: "",
            longTermMemory = cursor.getString(4) ?: "",
            listenEnabled = cursor.getInt(5) == 1,
            matchKeyword = cursor.getString(6) ?: "",
            createdAt = cursor.getString(7)
        )
    }

    fun upsertContact(
        name: String,
        relationship: String,
        styleNotes: String,
        longTermMemory: String = "",
        listenEnabled: Boolean = false,
        matchKeyword: String = "",
        contactId: Int? = null
    ): Contact {
        val values = ContentValues().apply {
            put("name", name.trim())
            put("relationship", relationship.trim())
            put("style_notes", styleNotes.trim())
            put("long_term_memory", longTermMemory.trim())
            put("listen_enabled", if (listenEnabled) 1 else 0)
            put("match_keyword", matchKeyword.trim())
        }
        val db = writableDatabase
        if (contactId != null && getContact(contactId) != null) {
            db.update("contacts", values, "id = ?", arrayOf(contactId.toString()))
            return getContact(contactId)!!
        }
        val newId = db.insert("contacts", null, values).toInt()
        return getContact(newId)!!
    }

    fun updateLongTermMemory(contactId: Int, memory: String) {
        val values = ContentValues().apply {
            put("long_term_memory", memory.trim())
        }
        writableDatabase.update("contacts", values, "id = ?", arrayOf(contactId.toString()))
    }

    fun addConversationMessage(
        contactId: Int,
        role: String,
        content: String,
        source: String = ""
    ) {
        val trimmed = content.trim()
        if (trimmed.isEmpty()) return

        // 避免同一条通知被重复写入队列
        readableDatabase.rawQuery(
            """
            SELECT role, content
            FROM conversation_messages
            WHERE contact_id = ?
            ORDER BY id DESC
            LIMIT 1
            """.trimIndent(),
            arrayOf(contactId.toString())
        ).use { cursor ->
            if (cursor.moveToFirst()) {
                val lastRole = cursor.getString(0)
                val lastContent = cursor.getString(1)
                if (lastRole == role && lastContent == trimmed) {
                    return
                }
            }
        }

        val values = ContentValues().apply {
            put("contact_id", contactId)
            put("role", role)
            put("content", trimmed)
            put("source", source)
        }
        writableDatabase.insert("conversation_messages", null, values)
    }

    fun getRecentConversation(contactId: Int, limit: Int = 20): List<ConversationMessage> {
        val result = mutableListOf<ConversationMessage>()
        readableDatabase.rawQuery(
            """
            SELECT id, contact_id, role, content, source, created_at
            FROM conversation_messages
            WHERE contact_id = ?
            ORDER BY id DESC
            LIMIT ?
            """.trimIndent(),
            arrayOf(contactId.toString(), limit.toString())
        ).use { cursor ->
            while (cursor.moveToNext()) {
                result.add(
                    ConversationMessage(
                        id = cursor.getInt(0),
                        contactId = cursor.getInt(1),
                        role = cursor.getString(2),
                        content = cursor.getString(3),
                        source = cursor.getString(4) ?: "",
                        createdAt = cursor.getString(5)
                    )
                )
            }
        }
        return result.reversed()
    }

    fun getRecentChatLogs(contactId: Int, limit: Int = 10): List<ChatLog> {
        val result = mutableListOf<ChatLog>()
        readableDatabase.rawQuery(
            """
            SELECT id, contact_id, incoming_text, chosen_reply, created_at
            FROM chat_logs
            WHERE contact_id = ?
            ORDER BY id DESC
            LIMIT ?
            """.trimIndent(),
            arrayOf(contactId.toString(), limit.toString())
        ).use { cursor ->
            while (cursor.moveToNext()) {
                result.add(
                    ChatLog(
                        id = cursor.getInt(0),
                        contactId = cursor.getInt(1),
                        incomingText = cursor.getString(2),
                        chosenReply = cursor.getString(3),
                        createdAt = cursor.getString(4)
                    )
                )
            }
        }
        return result.reversed()
    }

    fun addChatLog(contactId: Int, incomingText: String, chosenReply: String) {
        val values = ContentValues().apply {
            put("contact_id", contactId)
            put("incoming_text", incomingText.trim())
            put("chosen_reply", chosenReply.trim())
        }
        writableDatabase.insert("chat_logs", null, values)
    }

    fun countChatLogs(contactId: Int): Int {
        readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM chat_logs WHERE contact_id = ?",
            arrayOf(contactId.toString())
        ).use { cursor ->
            if (cursor.moveToFirst()) {
                return cursor.getInt(0)
            }
        }
        return 0
    }

    fun countConversationMessages(contactId: Int): Int {
        readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM conversation_messages WHERE contact_id = ?",
            arrayOf(contactId.toString())
        ).use { cursor ->
            if (cursor.moveToFirst()) {
                return cursor.getInt(0)
            }
        }
        return 0
    }

    companion object {
        private const val DB_NAME = "chat_memory.db"
        private const val DB_VERSION = 3
    }
}
