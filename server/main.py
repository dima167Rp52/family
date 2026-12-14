from __future__ import annotations

import hashlib
import hmac
import os
import secrets
import sqlite3
import string
import time
from contextlib import asynccontextmanager, contextmanager
from pathlib import Path
from typing import Annotated, Literal

from fastapi import Depends, FastAPI, Header, HTTPException
from fastapi.middleware.cors import CORSMiddleware
from pydantic import BaseModel, Field

ROOT = Path(__file__).resolve().parent.parent
DATA_DIR = ROOT / "data"
DATA_DIR.mkdir(parents=True, exist_ok=True)
DB_PATH = Path(os.getenv("FAMILY_DB_PATH", str(DATA_DIR / "family.db")))
TOKEN_LIFETIME = 60 * 60 * 24 * 30
STATUSES = {"Ожидает", "В процессе", "Готово"}
ROLE = Literal["PARENT", "CHILD"]


@contextmanager
def db_connection():
    connection = sqlite3.connect(DB_PATH, timeout=20)
    connection.row_factory = sqlite3.Row
    connection.execute("PRAGMA foreign_keys = ON")
    connection.execute("PRAGMA busy_timeout = 20000")
    try:
        yield connection
        connection.commit()
    except Exception:
        connection.rollback()
        raise
    finally:
        connection.close()


def init_db() -> None:
    with db_connection() as db:
        db.execute("PRAGMA journal_mode = WAL")
        db.executescript(
            """
            CREATE TABLE IF NOT EXISTS users (
                id TEXT PRIMARY KEY,
                username TEXT NOT NULL UNIQUE,
                display_name TEXT NOT NULL,
                role TEXT NOT NULL CHECK(role IN ('PARENT', 'CHILD')),
                password_salt BLOB NOT NULL,
                password_hash BLOB NOT NULL,
                family_id TEXT,
                created_at INTEGER NOT NULL
            );
            CREATE TABLE IF NOT EXISTS sessions (
                token_hash TEXT PRIMARY KEY,
                user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                expires_at INTEGER NOT NULL,
                created_at INTEGER NOT NULL
            );
            CREATE TABLE IF NOT EXISTS families (
                id TEXT PRIMARY KEY,
                name TEXT NOT NULL,
                created_by TEXT NOT NULL REFERENCES users(id),
                created_at INTEGER NOT NULL
            );
            CREATE TABLE IF NOT EXISTS members (
                family_id TEXT NOT NULL REFERENCES families(id) ON DELETE CASCADE,
                user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                role TEXT NOT NULL CHECK(role IN ('PARENT', 'CHILD')),
                joined_at INTEGER NOT NULL,
                PRIMARY KEY(family_id, user_id)
            );
            CREATE TABLE IF NOT EXISTS invite_codes (
                code TEXT PRIMARY KEY,
                family_id TEXT NOT NULL REFERENCES families(id) ON DELETE CASCADE,
                role TEXT NOT NULL CHECK(role IN ('PARENT', 'CHILD')),
                created_by TEXT NOT NULL REFERENCES users(id),
                created_at INTEGER NOT NULL,
                expires_at INTEGER NOT NULL,
                used_by TEXT REFERENCES users(id)
            );
            CREATE TABLE IF NOT EXISTS reminders (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                family_id TEXT NOT NULL REFERENCES families(id) ON DELETE CASCADE,
                title TEXT NOT NULL,
                due_at INTEGER NOT NULL,
                assigned_to_uid TEXT NOT NULL REFERENCES users(id),
                assigned_to_name TEXT NOT NULL,
                created_by_uid TEXT NOT NULL REFERENCES users(id),
                created_by_name TEXT NOT NULL,
                status TEXT NOT NULL DEFAULT 'Ожидает',
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL
            );
            CREATE TABLE IF NOT EXISTS messages (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                family_id TEXT NOT NULL REFERENCES families(id) ON DELETE CASCADE,
                sender_uid TEXT NOT NULL REFERENCES users(id),
                sender_name TEXT NOT NULL,
                text TEXT NOT NULL,
                created_at INTEGER NOT NULL
            );
            CREATE INDEX IF NOT EXISTS idx_reminders_family_due ON reminders(family_id, due_at);
            CREATE INDEX IF NOT EXISTS idx_messages_family_id ON messages(family_id, id);
            CREATE INDEX IF NOT EXISTS idx_sessions_user ON sessions(user_id);
            """
        )


@asynccontextmanager
async def lifespan(_: FastAPI):
    init_db()
    yield


app = FastAPI(title="Family Server", version="1.0.0", lifespan=lifespan)
app.add_middleware(
    CORSMiddleware,
    allow_origins=["*"],
    allow_credentials=False,
    allow_methods=["GET", "POST", "PATCH", "OPTIONS"],
    allow_headers=["Authorization", "Content-Type"],
)


def make_password_hash(password: str, salt: bytes | None = None) -> tuple[bytes, bytes]:
    actual_salt = salt or secrets.token_bytes(16)
    digest = hashlib.scrypt(
        password.encode("utf-8"), salt=actual_salt,
        n=2**14, r=8, p=1, dklen=32
    )
    return actual_salt, digest


def new_session(db: sqlite3.Connection, user_id: str) -> str:
    token = secrets.token_urlsafe(36)
    token_hash = hashlib.sha256(token.encode("utf-8")).hexdigest()
    now = int(time.time())
    db.execute(
        "INSERT INTO sessions(token_hash, user_id, expires_at, created_at) VALUES (?, ?, ?, ?)",
        (token_hash, user_id, now + TOKEN_LIFETIME, now),
    )
    return token


def account_payload(user: sqlite3.Row, token: str) -> dict:
    return {
        "access_token": token,
        "user": {
            "uid": user["id"],
            "username": user["username"],
            "display_name": user["display_name"],
            "role": user["role"],
            "family_id": user["family_id"],
        },
    }


class RegisterRequest(BaseModel):
    username: str = Field(min_length=3, max_length=24, pattern=r"^[A-Za-z0-9_]+$")
    display_name: str = Field(min_length=1, max_length=32)
    password: str = Field(min_length=8, max_length=128)
    role: ROLE


class LoginRequest(BaseModel):
    username: str = Field(min_length=3, max_length=24)
    password: str = Field(min_length=8, max_length=128)


class CreateFamilyRequest(BaseModel):
    family_name: str = Field(min_length=1, max_length=40)


class JoinFamilyRequest(BaseModel):
    invite_code: str = Field(min_length=8, max_length=10, pattern=r"^[A-Za-z0-9]+$")


class CreateInviteRequest(BaseModel):
    role: ROLE


class CreateReminderRequest(BaseModel):
    title: str = Field(min_length=1, max_length=100)
    due_at: int = Field(gt=0)
    assigned_to_uid: str = Field(min_length=1, max_length=80)


class UpdateReminderRequest(BaseModel):
    status: str


class SendMessageRequest(BaseModel):
    text: str = Field(min_length=1, max_length=1000)


class UserContext(BaseModel):
    uid: str
    username: str
    display_name: str
    role: ROLE
    family_id: str | None


def get_current_user(authorization: Annotated[str | None, Header()] = None) -> UserContext:
    if not authorization or not authorization.startswith("Bearer "):
        raise HTTPException(status_code=401, detail="Нужно войти в аккаунт.")
    raw_token = authorization.removeprefix("Bearer ").strip()
    if len(raw_token) < 20:
        raise HTTPException(status_code=401, detail="Недействительный токен.")
    token_hash = hashlib.sha256(raw_token.encode("utf-8")).hexdigest()
    now = int(time.time())
    with db_connection() as db:
        row = db.execute(
            """SELECT u.id, u.username, u.display_name, u.role, u.family_id
               FROM sessions s JOIN users u ON u.id = s.user_id
               WHERE s.token_hash = ? AND s.expires_at > ?""",
            (token_hash, now),
        ).fetchone()
        if row is None:
            db.execute("DELETE FROM sessions WHERE expires_at <= ?", (now,))
            raise HTTPException(status_code=401, detail="Сессия истекла. Войди снова.")
        return UserContext(
            uid=row["id"], username=row["username"],
            display_name=row["display_name"], role=row["role"],
            family_id=row["family_id"],
        )


CurrentUser = Annotated[UserContext, Depends(get_current_user)]


def require_family(user: UserContext) -> str:
    if not user.family_id:
        raise HTTPException(status_code=409, detail="Сначала вступи в семью или создай её.")
    return user.family_id


def require_member(db: sqlite3.Connection, family_id: str, user_id: str) -> sqlite3.Row:
    row = db.execute(
        "SELECT role FROM members WHERE family_id = ? AND user_id = ?",
        (family_id, user_id),
    ).fetchone()
    if row is None:
        raise HTTPException(status_code=403, detail="Нет доступа к этой семье.")
    return row


def create_invite_code(db: sqlite3.Connection, family_id: str, user_id: str, role: str) -> str:
    alphabet = string.ascii_uppercase + string.digits
    now = int(time.time())
    for _ in range(10):
        code = "".join(secrets.choice(alphabet) for _ in range(10))
        try:
            db.execute(
                """INSERT INTO invite_codes(code, family_id, role, created_by, created_at, expires_at)
                   VALUES (?, ?, ?, ?, ?, ?)""",
                (code, family_id, role, user_id, now, now + 7 * 24 * 60 * 60),
            )
            return code
        except sqlite3.IntegrityError:
            continue
    raise HTTPException(status_code=500, detail="Не удалось создать код приглашения.")


@app.get("/health")
def health() -> dict:
    return {"ok": True, "service": "Family Server", "version": app.version}


@app.post("/api/auth/register", status_code=201)
def register(data: RegisterRequest) -> dict:
    username = data.username.strip().lower()
    display_name = data.display_name.strip()
    if not display_name:
        raise HTTPException(status_code=422, detail="Укажи имя.")
    salt, password_hash = make_password_hash(data.password)
    user_id = secrets.token_urlsafe(18)
    with db_connection() as db:
        try:
            db.execute(
                """INSERT INTO users(id, username, display_name, role, password_salt, password_hash, created_at)
                   VALUES (?, ?, ?, ?, ?, ?, ?)""",
                (user_id, username, display_name, data.role, salt, password_hash, int(time.time())),
            )
        except sqlite3.IntegrityError:
            raise HTTPException(status_code=409, detail="Этот логин уже занят.")
        token = new_session(db, user_id)
        user = db.execute("SELECT * FROM users WHERE id = ?", (user_id,)).fetchone()
        return account_payload(user, token)


@app.post("/api/auth/login")
def login(data: LoginRequest) -> dict:
    username = data.username.strip().lower()
    with db_connection() as db:
        user = db.execute("SELECT * FROM users WHERE username = ?", (username,)).fetchone()
        if user is None:
            raise HTTPException(status_code=401, detail="Неверный логин или пароль.")
        _, candidate = make_password_hash(data.password, user["password_salt"])
        if not hmac.compare_digest(candidate, user["password_hash"]):
            raise HTTPException(status_code=401, detail="Неверный логин или пароль.")
        token = new_session(db, user["id"])
        return account_payload(user, token)


@app.post("/api/auth/logout")
def logout(user: CurrentUser, authorization: Annotated[str | None, Header()] = None) -> dict:
    raw = authorization.removeprefix("Bearer ").strip() if authorization else ""
    token_hash = hashlib.sha256(raw.encode("utf-8")).hexdigest()
    with db_connection() as db:
        db.execute("DELETE FROM sessions WHERE token_hash = ? AND user_id = ?", (token_hash, user.uid))
    return {"ok": True}


@app.get("/api/me")
def me(user: CurrentUser) -> dict:
    return user.model_dump()


@app.post("/api/families", status_code=201)
def create_family(data: CreateFamilyRequest, user: CurrentUser) -> dict:
    if user.role != "PARENT":
        raise HTTPException(status_code=403, detail="Создать семью может родитель.")
    if user.family_id:
        raise HTTPException(status_code=409, detail="Этот аккаунт уже состоит в семье.")
    family_id = secrets.token_urlsafe(18)
    now = int(time.time())
    name = data.family_name.strip()
    if not name:
        raise HTTPException(status_code=422, detail="Укажи название семьи.")
    with db_connection() as db:
        db.execute(
            "INSERT INTO families(id, name, created_by, created_at) VALUES (?, ?, ?, ?)",
            (family_id, name, user.uid, now),
        )
        db.execute(
            "INSERT INTO members(family_id, user_id, role, joined_at) VALUES (?, ?, ?, ?)",
            (family_id, user.uid, user.role, now),
        )
        db.execute("UPDATE users SET family_id = ? WHERE id = ?", (family_id, user.uid))
        invite_code = create_invite_code(db, family_id, user.uid, "CHILD")
    return {
        "family_id": family_id, "family_name": name, "role": user.role,
        "display_name": user.display_name, "invite_code": invite_code,
    }


@app.post("/api/families/join")
def join_family(data: JoinFamilyRequest, user: CurrentUser) -> dict:
    if user.family_id:
        raise HTTPException(status_code=409, detail="Этот аккаунт уже состоит в семье.")
    code = data.invite_code.strip().upper()
    now = int(time.time())
    with db_connection() as db:
        invite = db.execute(
            "SELECT * FROM invite_codes WHERE code = ? AND used_by IS NULL AND expires_at > ?",
            (code, now),
        ).fetchone()
        if invite is None:
            raise HTTPException(status_code=404, detail="Код недействителен или уже использован.")
        if invite["role"] != user.role:
            needed = "родителя" if invite["role"] == "PARENT" else "ребёнка"
            raise HTTPException(status_code=403, detail=f"Этот код предназначен для {needed}.")
        db.execute(
            "INSERT INTO members(family_id, user_id, role, joined_at) VALUES (?, ?, ?, ?)",
            (invite["family_id"], user.uid, user.role, now),
        )
        db.execute("UPDATE users SET family_id = ? WHERE id = ?", (invite["family_id"], user.uid))
        db.execute("UPDATE invite_codes SET used_by = ? WHERE code = ?", (user.uid, code))
        family = db.execute("SELECT * FROM families WHERE id = ?", (invite["family_id"],)).fetchone()
    return {
        "family_id": family["id"], "family_name": family["name"],
        "role": user.role, "display_name": user.display_name, "invite_code": "",
    }


@app.post("/api/families/invites", status_code=201)
def create_invite(data: CreateInviteRequest, user: CurrentUser) -> dict:
    family_id = require_family(user)
    if user.role != "PARENT":
        raise HTTPException(status_code=403, detail="Приглашения может создавать родитель.")
    with db_connection() as db:
        require_member(db, family_id, user.uid)
        code = create_invite_code(db, family_id, user.uid, data.role)
    return {"invite_code": code, "role": data.role, "expires_in_days": 7}


@app.get("/api/families/me")
def family_info(user: CurrentUser) -> dict:
    family_id = require_family(user)
    with db_connection() as db:
        require_member(db, family_id, user.uid)
        family = db.execute("SELECT * FROM families WHERE id = ?", (family_id,)).fetchone()
        members = db.execute(
            """SELECT u.id AS uid, u.display_name, m.role
               FROM members m JOIN users u ON u.id = m.user_id
               WHERE m.family_id = ? ORDER BY m.joined_at""",
            (family_id,),
        ).fetchall()
    return {
        "family_id": family["id"], "family_name": family["name"],
        "role": user.role, "display_name": user.display_name,
        "members": [dict(row) for row in members],
    }


@app.get("/api/reminders")
def list_reminders(user: CurrentUser) -> list[dict]:
    family_id = require_family(user)
    with db_connection() as db:
        require_member(db, family_id, user.uid)
        rows = db.execute(
            """SELECT id, title, due_at, assigned_to_uid, assigned_to_name,
                      created_by_uid, created_by_name, status
               FROM reminders WHERE family_id = ? ORDER BY due_at ASC, id ASC""",
            (family_id,),
        ).fetchall()
    return [dict(row) for row in rows]


@app.post("/api/reminders", status_code=201)
def add_reminder(data: CreateReminderRequest, user: CurrentUser) -> dict:
    family_id = require_family(user)
    now = int(time.time() * 1000)
    with db_connection() as db:
        require_member(db, family_id, user.uid)
        target = db.execute(
            """SELECT u.id, u.display_name FROM users u
               JOIN members m ON m.user_id = u.id
               WHERE m.family_id = ? AND u.id = ?""",
            (family_id, data.assigned_to_uid),
        ).fetchone()
        if target is None:
            raise HTTPException(status_code=404, detail="Участник семьи не найден.")
        if user.role == "CHILD" and target["id"] != user.uid:
            raise HTTPException(status_code=403, detail="Ребёнок может создавать задачу только себе.")
        cursor = db.execute(
            """INSERT INTO reminders(
                family_id, title, due_at, assigned_to_uid, assigned_to_name,
                created_by_uid, created_by_name, status, created_at, updated_at
            ) VALUES (?, ?, ?, ?, ?, ?, ?, 'Ожидает', ?, ?)""",
            (family_id, data.title.strip(), data.due_at, target["id"], target["display_name"],
             user.uid, user.display_name, now, now),
        )
        reminder_id = cursor.lastrowid
        row = db.execute(
            """SELECT id, title, due_at, assigned_to_uid, assigned_to_name,
                      created_by_uid, created_by_name, status
               FROM reminders WHERE id = ?""",
            (reminder_id,),
        ).fetchone()
    return dict(row)


@app.patch("/api/reminders/{reminder_id}")
def update_reminder(reminder_id: int, data: UpdateReminderRequest, user: CurrentUser) -> dict:
    family_id = require_family(user)
    if data.status not in STATUSES:
        raise HTTPException(status_code=422, detail="Неизвестный этап напоминания.")
    now = int(time.time() * 1000)
    with db_connection() as db:
        require_member(db, family_id, user.uid)
        reminder = db.execute(
            "SELECT * FROM reminders WHERE id = ? AND family_id = ?",
            (reminder_id, family_id),
        ).fetchone()
        if reminder is None:
            raise HTTPException(status_code=404, detail="Напоминание не найдено.")
        if user.role == "CHILD" and reminder["assigned_to_uid"] != user.uid:
            raise HTTPException(status_code=403, detail="Это напоминание назначено другому участнику.")
        db.execute(
            "UPDATE reminders SET status = ?, updated_at = ? WHERE id = ?",
            (data.status, now, reminder_id),
        )
        updated = db.execute(
            """SELECT id, title, due_at, assigned_to_uid, assigned_to_name,
                      created_by_uid, created_by_name, status
               FROM reminders WHERE id = ?""",
            (reminder_id,),
        ).fetchone()
    return dict(updated)


@app.get("/api/messages")
def list_messages(user: CurrentUser, after_id: int = 0) -> list[dict]:
    family_id = require_family(user)
    with db_connection() as db:
        require_member(db, family_id, user.uid)
        rows = db.execute(
            """SELECT id, sender_uid, sender_name, text, created_at
               FROM messages WHERE family_id = ? AND id > ?
               ORDER BY id DESC LIMIT 100""",
            (family_id, max(0, after_id)),
        ).fetchall()
    return [dict(row) for row in reversed(rows)]


@app.post("/api/messages", status_code=201)
def send_message(data: SendMessageRequest, user: CurrentUser) -> dict:
    family_id = require_family(user)
    text = data.text.strip()
    if not text:
        raise HTTPException(status_code=422, detail="Сообщение пустое.")
    now = int(time.time() * 1000)
    with db_connection() as db:
        require_member(db, family_id, user.uid)
        cursor = db.execute(
            "INSERT INTO messages(family_id, sender_uid, sender_name, text, created_at) VALUES (?, ?, ?, ?, ?)",
            (family_id, user.uid, user.display_name, text, now),
        )
        message_id = cursor.lastrowid
        row = db.execute(
            "SELECT id, sender_uid, sender_name, text, created_at FROM messages WHERE id = ?",
            (message_id,),
        ).fetchone()
    return dict(row)
