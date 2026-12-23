import os
import sqlite3
from contextlib import contextmanager
from typing import Any, Dict, List, Optional

BASE_DIR = os.path.dirname(os.path.abspath(__file__))
DB_PATH = os.path.join(BASE_DIR, "chat_memory.db")


@contextmanager
def get_connection():
    """获取 SQLite 数据库连接，启用外键约束与字典行工厂。"""
    conn = sqlite3.connect(DB_PATH)
    conn.row_factory = sqlite3.Row
    conn.execute("PRAGMA foreign_keys = ON;")
    try:
        yield conn
        conn.commit()
    except Exception:
        conn.rollback()
        raise
    finally:
        conn.close()


def init_db() -> None:
    """初始化数据库表结构并插入默认测试联系人。"""
    with get_connection() as conn:
        conn.execute(
            """
            CREATE TABLE IF NOT EXISTS contacts (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                name TEXT NOT NULL,
                relationship TEXT NOT NULL DEFAULT '',
                style_notes TEXT NOT NULL DEFAULT '',
                created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
            )
            """
        )
        conn.execute(
            """
            CREATE TABLE IF NOT EXISTS chat_logs (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                contact_id INTEGER NOT NULL,
                incoming_text TEXT NOT NULL,
                chosen_reply TEXT NOT NULL,
                created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
                FOREIGN KEY (contact_id) REFERENCES contacts(id) ON DELETE CASCADE
            )
            """
        )

        # 仅在联系人表为空时插入 2 条默认测试联系人
        row = conn.execute("SELECT COUNT(*) AS cnt FROM contacts").fetchone()
        if row and row["cnt"] == 0:
            conn.executemany(
                "INSERT INTO contacts (name, relationship, style_notes) VALUES (?, ?, ?)",
                [
                    ("默认通用", "普通联系人", "自然随和、简洁口语化，不卑不亢"),
                    ("朋友", "朋友", "熟人语气、轻松幽默，可以适当用口语词或简短吐槽"),
                ],
            )


def list_contacts() -> List[Dict[str, Any]]:
    """查询所有联系人档案。"""
    with get_connection() as conn:
        rows = conn.execute(
            "SELECT id, name, relationship, style_notes, created_at FROM contacts ORDER BY id ASC"
        ).fetchall()
        return [dict(r) for r in rows]


def get_contact(contact_id: int) -> Optional[Dict[str, Any]]:
    """根据 ID 获取单个联系人档案。"""
    with get_connection() as conn:
        row = conn.execute(
            "SELECT id, name, relationship, style_notes, created_at FROM contacts WHERE id = ?",
            (contact_id,),
        ).fetchone()
        return dict(row) if row else None


def upsert_contact(
    name: str,
    relationship: str = "",
    style_notes: str = "",
    contact_id: Optional[int] = None,
) -> Dict[str, Any]:
    """新增或更新联系人档案。"""
    with get_connection() as conn:
        if contact_id is not None:
            existing = conn.execute(
                "SELECT id FROM contacts WHERE id = ?", (contact_id,)
            ).fetchone()
            if existing:
                conn.execute(
                    """
                    UPDATE contacts
                    SET name = ?, relationship = ?, style_notes = ?
                    WHERE id = ?
                    """,
                    (name.strip(), relationship.strip(), style_notes.strip(), contact_id),
                )
                updated = conn.execute(
                    "SELECT id, name, relationship, style_notes, created_at FROM contacts WHERE id = ?",
                    (contact_id,),
                ).fetchone()
                return dict(updated)

        cursor = conn.execute(
            "INSERT INTO contacts (name, relationship, style_notes) VALUES (?, ?, ?)",
            (name.strip(), relationship.strip(), style_notes.strip()),
        )
        new_id = cursor.lastrowid
        created = conn.execute(
            "SELECT id, name, relationship, style_notes, created_at FROM contacts WHERE id = ?",
            (new_id,),
        ).fetchone()
        return dict(created)


def get_recent_chat_logs(contact_id: int, limit: int = 10) -> List[Dict[str, Any]]:
    """获取指定联系人最近 N 条历史对话（按时间正序返回，便于作为 Few-shot 上下文）。"""
    with get_connection() as conn:
        rows = conn.execute(
            """
            SELECT id, contact_id, incoming_text, chosen_reply, created_at
            FROM chat_logs
            WHERE contact_id = ?
            ORDER BY id DESC
            LIMIT ?
            """,
            (contact_id, limit),
        ).fetchall()
        return [dict(r) for r in reversed(rows)]


def add_chat_log(contact_id: int, incoming_text: str, chosen_reply: str) -> Dict[str, Any]:
    """记录一次用户实际选中的回复到私有数据库。"""
    with get_connection() as conn:
        cursor = conn.execute(
            "INSERT INTO chat_logs (contact_id, incoming_text, chosen_reply) VALUES (?, ?, ?)",
            (contact_id, incoming_text, chosen_reply),
        )
        new_id = cursor.lastrowid
        row = conn.execute(
            "SELECT id, contact_id, incoming_text, chosen_reply, created_at FROM chat_logs WHERE id = ?",
            (new_id,),
        ).fetchone()
        return dict(row)
