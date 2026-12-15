interface Env {
  DB: D1Database;
  PASSWORD_PEPPER: string;
  FCM_SERVICE_ACCOUNT_JSON?: string;
}

type UserRow = {
  id: string;
  username: string;
  display_name: string;
  role: "PARENT" | "CHILD";
  family_id: string | null;
  password_salt?: string;
  password_hash?: string;
};

const encoder = new TextEncoder();
const STATUSES = new Set(["Ожидает", "В процессе", "Готово"]);
const INVITE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"; 
let cachedFcmAccessToken = "";
let cachedFcmAccessUntil = 0;
let cachedFcmProjectId = "";

function base64UrlText(value: string): string {
  return base64Url(encoder.encode(value));
}

async function getFcmAccess(env: Env): Promise<{ token: string; projectId: string } | null> {
  const raw = text(env.FCM_SERVICE_ACCOUNT_JSON);
  if (!raw) return null;
  if (cachedFcmAccessToken && Date.now() < cachedFcmAccessUntil - 60000) {
    return { token: cachedFcmAccessToken, projectId: cachedFcmProjectId };
  }

  const service = JSON.parse(raw) as {
    project_id?: string;
    client_email?: string;
    private_key?: string;
  };
  if (!service.project_id || !service.client_email || !service.private_key) {
    throw new Error("FCM service account JSON is missing required fields.");
  }

  const now = Math.floor(Date.now() / 1000);
  const header = base64UrlText(JSON.stringify({ alg: "RS256", typ: "JWT" }));
  const claim = base64UrlText(JSON.stringify({
    iss: service.client_email,
    scope: "https://www.googleapis.com/auth/firebase.messaging",
    aud: "https://oauth2.googleapis.com/token",
    iat: now,
    exp: now + 3600
  }));
  const unsigned = header + "." + claim;
  const pem = service.private_key.replace(/-----BEGIN PRIVATE KEY-----|-----END PRIVATE KEY-----|\s/g, "");
  const binary = atob(pem);
  const keyBytes = Uint8Array.from(binary, char => char.charCodeAt(0));
  const key = await crypto.subtle.importKey(
    "pkcs8",
    keyBytes,
    { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" },
    false,
    ["sign"]
  );
  const signature = await crypto.subtle.sign(
    "RSASSA-PKCS1-v1_5",
    key,
    encoder.encode(unsigned)
  );
  const assertion = unsigned + "." + base64Url(new Uint8Array(signature));
  const response = await fetch("https://oauth2.googleapis.com/token", {
    method: "POST",
    headers: { "Content-Type": "application/x-www-form-urlencoded" },
    body: new URLSearchParams({
      grant_type: "urn:ietf:params:oauth:grant-type:jwt-bearer",
      assertion
    })
  });
  if (!response.ok) throw new Error("Could not obtain FCM access token: " + response.status);
  const payload = await response.json() as { access_token: string; expires_in?: number };
  cachedFcmAccessToken = payload.access_token;
  cachedFcmAccessUntil = Date.now() + (payload.expires_in ?? 3600) * 1000;
  cachedFcmProjectId = service.project_id;
  return { token: cachedFcmAccessToken, projectId: cachedFcmProjectId };
}

async function pushToParents(
  db: D1Database,
  env: Env,
  familyId: string,
  senderId: string,
  title: string,
  body: string
): Promise<void> {
  try {
    const access = await getFcmAccess(env);
    if (!access) return;
    const parents = await all<{ token: string }>(
      db,
      `SELECT p.token FROM push_tokens p
       JOIN users u ON u.id = p.user_id
       WHERE u.family_id = ? AND u.role = 'PARENT' AND u.id != ?`,
      familyId,
      senderId
    );
    await Promise.all(parents.map(async row => {
      const response = await fetch(
        `https://fcm.googleapis.com/v1/projects/${access.projectId}/messages:send`,
        {
          method: "POST",
          headers: {
            "Authorization": "Bearer " + access.token,
            "Content-Type": "application/json"
          },
          body: JSON.stringify({
            message: {
              token: row.token,
              notification: { title, body },
              android: { priority: "HIGH" }
            }
          })
        }
      );
      if (!response.ok) {
        const details = await response.text();
        if (details.includes("UNREGISTERED") || details.includes("INVALID_ARGUMENT")) {
          await run(db, "DELETE FROM push_tokens WHERE token = ?", row.token);
        }
        console.warn("FCM send failed:", response.status, details.slice(0, 300));
      }
    }));
  } catch (error) {
    console.error("FCM notification error:", error);
  }
}


function corsHeaders(): HeadersInit {
  return {
    "Access-Control-Allow-Origin": "*",
    "Access-Control-Allow-Methods": "GET, POST, PATCH, DELETE, OPTIONS",
    "Access-Control-Allow-Headers": "Authorization, Content-Type",
    "Cache-Control": "no-store",
    "X-Content-Type-Options": "nosniff"
  };
}

function json(data: unknown, status = 200): Response {
  return new Response(JSON.stringify(data), {
    status,
    headers: { ...corsHeaders(), "Content-Type": "application/json; charset=utf-8" }
  });
}

function fail(status: number, detail: string): Response {
  return json({ detail }, status);
}

async function readBody(request: Request): Promise<Record<string, unknown> | null> {
  try {
    const value = await request.json();
    if (!value || typeof value !== "object" || Array.isArray(value)) return null;
    return value as Record<string, unknown>;
  } catch {
    return null;
  }
}

function text(value: unknown): string {
  return typeof value === "string" ? value.trim() : "";
}

function randomBytes(length: number): Uint8Array {
  return crypto.getRandomValues(new Uint8Array(length));
}

function base64Url(bytes: Uint8Array): string {
  let binary = "";
  for (const byte of bytes) binary += String.fromCharCode(byte);
  return btoa(binary).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/g, "");
}

function hex(bytes: ArrayBuffer): string {
  return Array.from(new Uint8Array(bytes), b => b.toString(16).padStart(2, "0")).join("");
}

async function sha256(value: string): Promise<string> {
  return hex(await crypto.subtle.digest("SHA-256", encoder.encode(value)));
}

async function hashPassword(password: string, salt: Uint8Array, pepper: string): Promise<string> {
  const key = await crypto.subtle.importKey(
    "raw",
    encoder.encode(password + ":" + pepper),
    "PBKDF2",
    false,
    ["deriveBits"]
  );
  const bits = await crypto.subtle.deriveBits(
    { name: "PBKDF2", salt, iterations: 20000, hash: "SHA-256" },
    key,
    256
  );
  return hex(bits);
}

function constantTimeEqual(a: string, b: string): boolean {
  if (a.length !== b.length) return false;
  let difference = 0;
  for (let i = 0; i < a.length; i++) difference |= a.charCodeAt(i) ^ b.charCodeAt(i);
  return difference === 0;
}

function randomInviteCode(): string {
  const bytes = randomBytes(10);
  return Array.from(bytes, b => INVITE_ALPHABET[b % INVITE_ALPHABET.length]).join("");
}

function newId(): string {
  return base64Url(randomBytes(18));
}

async function first<T = Record<string, unknown>>(
  db: D1Database,
  sql: string,
  ...values: (string | number | null | ArrayBuffer | Uint8Array)[]
): Promise<T | null> {
  const statement = db.prepare(sql);
  const bound = values.length ? statement.bind(...values) : statement;
  return await bound.first<T>();
}

async function all<T = Record<string, unknown>>(
  db: D1Database,
  sql: string,
  ...values: (string | number | null | ArrayBuffer | Uint8Array)[]
): Promise<T[]> {
  const statement = db.prepare(sql);
  const bound = values.length ? statement.bind(...values) : statement;
  const result = await bound.all<T>();
  return result.results ?? [];
}

async function run(
  db: D1Database,
  sql: string,
  ...values: (string | number | null | ArrayBuffer | Uint8Array)[]
): Promise<D1Result> {
  const statement = db.prepare(sql);
  const bound = values.length ? statement.bind(...values) : statement;
  return await bound.run();
}

async function issueSession(db: D1Database, userId: string): Promise<string> {
  const token = base64Url(randomBytes(32));
  const tokenHash = await sha256(token);
  const now = Math.floor(Date.now() / 1000);
  await run(
    db,
    "INSERT INTO sessions (token_hash, user_id, expires_at, created_at) VALUES (?, ?, ?, ?)",
    tokenHash,
    userId,
    now + 30 * 24 * 60 * 60,
    now
  );
  return token;
}

function authPayload(user: UserRow, token: string) {
  return {
    access_token: token,
    user: {
      uid: user.id,
      username: user.username,
      display_name: user.display_name,
      role: user.role,
      family_id: user.family_id
    }
  };
}

async function currentUser(request: Request, db: D1Database): Promise<UserRow | Response> {
  const authorization = request.headers.get("Authorization") ?? "";
  if (!authorization.startsWith("Bearer ")) {
    return fail(401, "Нужно войти в аккаунт.");
  }
  const rawToken = authorization.slice(7).trim();
  if (rawToken.length < 20) return fail(401, "Недействительный токен.");

  const tokenHash = await sha256(rawToken);
  const now = Math.floor(Date.now() / 1000);
  const user = await first<UserRow>(
    db,
    `SELECT u.id, u.username, u.display_name, u.role, u.family_id
     FROM sessions s JOIN users u ON u.id = s.user_id
     WHERE s.token_hash = ? AND s.expires_at > ? LIMIT 1`,
    tokenHash,
    now
  );
  if (!user) return fail(401, "Сессия истекла. Войди снова.");
  return user;
}

async function isFamilyMember(db: D1Database, familyId: string, userId: string): Promise<boolean> {
  const row = await first(
    db,
    "SELECT 1 AS ok FROM members WHERE family_id = ? AND user_id = ? LIMIT 1",
    familyId,
    userId
  );
  return !!row;
}

async function createInvite(
  db: D1Database,
  familyId: string,
  userId: string,
  role: "PARENT" | "CHILD"
): Promise<string> {
  const now = Math.floor(Date.now() / 1000);
  for (let attempt = 0; attempt < 8; attempt++) {
    const code = randomInviteCode();
    try {
      await run(
        db,
        `INSERT INTO invite_codes
         (code, family_id, role, created_by, created_at, expires_at)
         VALUES (?, ?, ?, ?, ?, ?)`,
        code,
        familyId,
        role,
        userId,
        now,
        now + 7 * 24 * 60 * 60
      );
      return code;
    } catch {
      // Retry if a duplicate code is generated.
    }
  }
  throw new Error("Could not create invite code");
}


function zonedDateParts(timestamp: number, timeZone: string) {
  const parts = new Intl.DateTimeFormat("en-US", {
    timeZone, year: "numeric", month: "2-digit", day: "2-digit",
    hour: "2-digit", minute: "2-digit", second: "2-digit", hourCycle: "h23"
  }).formatToParts(new Date(timestamp));
  const values = Object.fromEntries(parts.map(part => [part.type, part.value]));
  return {
    year: Number(values.year), month: Number(values.month), day: Number(values.day),
    hour: Number(values.hour), minute: Number(values.minute), second: Number(values.second)
  };
}

function localDateTimeToEpoch(year: number, month: number, day: number, hour: number, minute: number, second: number, timeZone: string): number {
  const target = Date.UTC(year, month - 1, day, hour, minute, second);
  let guess = target;
  for (let attempt = 0; attempt < 4; attempt++) {
    const actual = zonedDateParts(guess, timeZone);
    const represented = Date.UTC(actual.year, actual.month - 1, actual.day, actual.hour, actual.minute, actual.second);
    const difference = target - represented;
    guess += difference;
    if (difference === 0) break;
  }
  return guess;
}

function repeatDayBit(year: number, month: number, day: number): number {
  const utcDay = new Date(Date.UTC(year, month - 1, day)).getUTCDay();
  return 1 << ((utcDay + 6) % 7);
}

function nextRepeatOccurrence(afterAt: number, repeatDays: number, timeZone: string): number {
  const local = zonedDateParts(afterAt, timeZone);
  for (let offset = 1; offset <= 7; offset++) {
    const date = new Date(Date.UTC(local.year, local.month - 1, local.day + offset));
    const year = date.getUTCFullYear();
    const month = date.getUTCMonth() + 1;
    const day = date.getUTCDate();
    if ((repeatDays & repeatDayBit(year, month, day)) === 0) continue;
    return localDateTimeToEpoch(year, month, day, local.hour, local.minute, local.second, timeZone);
  }
  throw new Error("No weekday selected for repeating reminder.");
}

function firstRepeatOccurrence(chosenAt: number, repeatDays: number, timeZone: string, now: number): number {
  const chosen = zonedDateParts(chosenAt, timeZone);
  const current = zonedDateParts(now, timeZone);
  const chosenDate = Date.UTC(chosen.year, chosen.month - 1, chosen.day);
  const currentDate = Date.UTC(current.year, current.month - 1, current.day);
  const startDate = chosenDate >= currentDate ? chosen : current;
  for (let offset = 0; offset <= 7; offset++) {
    const date = new Date(Date.UTC(startDate.year, startDate.month - 1, startDate.day + offset));
    const year = date.getUTCFullYear();
    const month = date.getUTCMonth() + 1;
    const day = date.getUTCDate();
    if ((repeatDays & repeatDayBit(year, month, day)) === 0) continue;
    const candidate = localDateTimeToEpoch(year, month, day, chosen.hour, chosen.minute, chosen.second, timeZone);
    if (candidate > now && candidate >= chosenAt) return candidate;
  }
  throw new Error("Could not calculate the first repeating reminder.");
}

async function advanceRecurringReminders(db: D1Database): Promise<void> {
  const now = Date.now();
  // Read all repeating reminders, including the next occurrence that is still
  // in the future. It must be promoted at the start of its local calendar day.
  const recurring = await all<{ id: number; due_at: number; next_due_at: number; repeat_days: number; time_zone: string }>(
    db,
    "SELECT id, due_at, next_due_at, repeat_days, time_zone FROM reminders WHERE repeat_days > 0 AND next_due_at IS NOT NULL",
  );

  for (const reminder of recurring) {
    let dueAt = reminder.due_at;
    let nextDueAt = reminder.next_due_at;
    let advances = 0;

    // Catch up any occurrences whose scheduled time has already passed.
    while (nextDueAt <= now && advances < 520) {
      dueAt = nextDueAt;
      nextDueAt = nextRepeatOccurrence(dueAt, reminder.repeat_days, reminder.time_zone);
      advances++;
    }

    // At local midnight, promote today's occurrence even though its alarm time
    // has not arrived yet. This resets the task status for the new weekday and
    // leaves dueAt set to today's scheduled time (for example, 21:00).
    const today = zonedDateParts(now, reminder.time_zone);
    const nextLocal = zonedDateParts(nextDueAt, reminder.time_zone);
    const isNextOccurrenceToday =
      today.year === nextLocal.year &&
      today.month === nextLocal.month &&
      today.day === nextLocal.day;

    if (isNextOccurrenceToday) {
      dueAt = nextDueAt;
      nextDueAt = nextRepeatOccurrence(dueAt, reminder.repeat_days, reminder.time_zone);
    }

    if (dueAt !== reminder.due_at || nextDueAt !== reminder.next_due_at) {
      await run(
        db,
        "UPDATE reminders SET due_at = ?, next_due_at = ?, status = 'Ожидает', updated_at = ? WHERE id = ? AND next_due_at = ?",
        dueAt, nextDueAt, now, reminder.id, reminder.next_due_at
      );
    }
  }
}

async function handleApi(request: Request, env: Env): Promise<Response> {
  const { DB } = env;
  const url = new URL(request.url);
  const path = url.pathname;
  const method = request.method.toUpperCase();

  if (method === "GET" && path === "/health") {
    return json({ ok: true, service: "Family Server", version: "2.0.0", storage: "D1" });
  }

  if (method === "POST" && path === "/api/auth/register") {
    const body = await readBody(request);
    if (!body) return fail(400, "Некорректные данные.");
    const username = text(body.username).toLowerCase();
    const displayName = text(body.display_name);
    const password = typeof body.password === "string" ? body.password : "";
    const role = body.role;

    if (!/^[a-z0-9_]{3,24}$/.test(username)) {
      return fail(422, "Логин: 3–24 символа, латинские буквы, цифры и _.");
    }
    if (!displayName || displayName.length > 32) return fail(422, "Имя должно быть от 1 до 32 символов.");
    if (password.length < 8 || password.length > 128) return fail(422, "Пароль должен содержать от 8 до 128 символов.");
    if (role !== "PARENT" && role !== "CHILD") return fail(422, "Неизвестная роль.");

    const pepper = text(env.PASSWORD_PEPPER);
    if (pepper.length < 32) return fail(503, "Сервер ещё не настроен: отсутствует PASSWORD_PEPPER.");

    const salt = randomBytes(16);
    const saltString = base64Url(salt);
    const passwordHash = await hashPassword(password, salt, pepper);
    const userId = newId();
    const now = Math.floor(Date.now() / 1000);
    try {
      await run(
        DB,
        `INSERT INTO users
         (id, username, display_name, role, password_salt, password_hash, family_id, created_at)
         VALUES (?, ?, ?, ?, ?, ?, NULL, ?)`,
        userId,
        username,
        displayName,
        role,
        saltString,
        passwordHash,
        now
      );
    } catch {
      return fail(409, "Этот логин уже занят.");
    }

    const token = await issueSession(DB, userId);
    const user: UserRow = {
      id: userId,
      username,
      display_name: displayName,
      role,
      family_id: null
    };
    return json(authPayload(user, token), 201);
  }

  if (method === "POST" && path === "/api/auth/login") {
    const body = await readBody(request);
    if (!body) return fail(400, "Некорректные данные.");
    const username = text(body.username).toLowerCase();
    const password = typeof body.password === "string" ? body.password : "";
    if (!username || !password) return fail(422, "Укажи логин и пароль.");

    const pepper = text(env.PASSWORD_PEPPER);
    if (pepper.length < 32) return fail(503, "Сервер ещё не настроен: отсутствует PASSWORD_PEPPER.");

    const user = await first<UserRow>(
      DB,
      "SELECT id, username, display_name, role, family_id, password_salt, password_hash FROM users WHERE username = ? LIMIT 1",
      username
    );
    if (!user || !user.password_salt || !user.password_hash) {
      return fail(401, "Неверный логин или пароль.");
    }

    const normalizedSalt = user.password_salt.replace(/-/g, "+").replace(/_/g, "/");
    const paddedSalt = normalizedSalt + "=".repeat((4 - normalizedSalt.length % 4) % 4);
    const saltBinary = atob(paddedSalt);
    const salt = Uint8Array.from(saltBinary, c => c.charCodeAt(0));
    const candidate = await hashPassword(password, salt, pepper);
    if (!constantTimeEqual(candidate, user.password_hash)) {
      return fail(401, "Неверный логин или пароль.");
    }

    const token = await issueSession(DB, user.id);
    return json(authPayload(user, token));
  }

  if (method === "POST" && path === "/api/auth/logout") {
    const user = await currentUser(request, DB);
    if (user instanceof Response) return user;
    const rawToken = (request.headers.get("Authorization") ?? "").slice(7).trim();
    await run(
      DB,
      "DELETE FROM sessions WHERE token_hash = ? AND user_id = ?",
      await sha256(rawToken),
      user.id
    );
    return json({ ok: true });
  }

  const user = await currentUser(request, DB);
  if (user instanceof Response) return user;

  if (method === "POST" && path === "/api/push/register") {
    const body = await readBody(request);
    if (!body) return fail(400, "Некорректные данные.");
    const pushToken = text(body.token);
    if (!pushToken || pushToken.length > 4096) return fail(422, "Некорректный push-токен.");
    await run(
      DB,
      "INSERT INTO push_tokens (user_id, token, created_at) VALUES (?, ?, ?) ON CONFLICT(token) DO UPDATE SET user_id = excluded.user_id, created_at = excluded.created_at",
      user.id,
      pushToken,
      Date.now()
    );
    return json({ ok: true });
  }

  if (method === "GET" && path === "/api/me") {
    return json({
      uid: user.id,
      username: user.username,
      display_name: user.display_name,
      role: user.role,
      family_id: user.family_id
    });
  }

  if (method === "POST" && path === "/api/families") {
    const body = await readBody(request);
    if (!body) return fail(400, "Некорректные данные.");
    if (user.role !== "PARENT") return fail(403, "Создать семью может родитель.");
    if (user.family_id) return fail(409, "Этот аккаунт уже состоит в семье.");
    const familyName = text(body.family_name);
    if (!familyName || familyName.length > 40) return fail(422, "Название семьи должно быть от 1 до 40 символов.");

    const familyId = newId();
    const now = Math.floor(Date.now() / 1000);
    const inviteCode = randomInviteCode();
    try {
      await DB.batch([
        DB.prepare("INSERT INTO families (id, name, created_by, created_at) VALUES (?, ?, ?, ?)")
          .bind(familyId, familyName, user.id, now),
        DB.prepare("INSERT INTO members (family_id, user_id, role, joined_at) VALUES (?, ?, ?, ?)")
          .bind(familyId, user.id, user.role, now),
        DB.prepare("UPDATE users SET family_id = ? WHERE id = ? AND family_id IS NULL")
          .bind(familyId, user.id),
        DB.prepare(`INSERT INTO invite_codes
          (code, family_id, role, created_by, created_at, expires_at)
          VALUES (?, ?, 'CHILD', ?, ?, ?)`)
          .bind(inviteCode, familyId, user.id, now, now + 7 * 24 * 60 * 60)
      ]);
    } catch {
      return fail(409, "Не удалось создать семью. Проверь аккаунт и попробуй снова.");
    }

    return json({
      family_id: familyId,
      family_name: familyName,
      role: user.role,
      display_name: user.display_name,
      invite_code: inviteCode
    }, 201);
  }

  if (method === "POST" && path === "/api/families/join") {
    const body = await readBody(request);
    if (!body) return fail(400, "Некорректные данные.");
    if (user.family_id) return fail(409, "Этот аккаунт уже состоит в семье.");
    const code = text(body.invite_code).toUpperCase();
    if (!/^[A-Z0-9]{8,10}$/.test(code)) return fail(422, "Неверный формат кода приглашения.");
    const now = Math.floor(Date.now() / 1000);

    const results: any[] = await DB.batch([
      DB.prepare(
        `UPDATE invite_codes SET used_by = ?
         WHERE code = ? AND used_by IS NULL AND expires_at > ?
           AND role = ? AND (SELECT family_id FROM users WHERE id = ?) IS NULL
         RETURNING family_id`
      ).bind(user.id, code, now, user.role, user.id),
      DB.prepare(
        `INSERT INTO members (family_id, user_id, role, joined_at)
         SELECT family_id, ?, ?, ? FROM invite_codes WHERE code = ? AND used_by = ?`
      ).bind(user.id, user.role, now, code, user.id),
      DB.prepare(
        `UPDATE users SET family_id =
           (SELECT family_id FROM invite_codes WHERE code = ? AND used_by = ?)
         WHERE id = ? AND family_id IS NULL`
      ).bind(code, user.id, user.id)
    ]);

    const updatedRows = results[0]?.results ?? [];
    if (!updatedRows.length) {
      const invite = await first<{ role: string }>(
        DB,
        "SELECT role FROM invite_codes WHERE code = ? AND used_by IS NULL AND expires_at > ?",
        code,
        now
      );
      if (invite && invite.role !== user.role) {
        const needed = invite.role === "PARENT" ? "родителя" : "ребёнка";
        return fail(403, `Этот код предназначен для ${needed}.`);
      }
      return fail(404, "Код недействителен или уже использован.");
    }

    const familyId = String(updatedRows[0].family_id);
    const family = await first<{ id: string; name: string }>(
      DB,
      "SELECT id, name FROM families WHERE id = ?",
      familyId
    );
    if (!family) return fail(500, "Семья не найдена после вступления.");
    return json({
      family_id: family.id,
      family_name: family.name,
      role: user.role,
      display_name: user.display_name,
      invite_code: ""
    });
  }

  if (method === "POST" && path === "/api/families/invites") {
    const body = await readBody(request);
    if (!body) return fail(400, "Некорректные данные.");
    if (!user.family_id) return fail(409, "Сначала вступи в семью или создай её.");
    if (user.role !== "PARENT") return fail(403, "Приглашения может создавать родитель.");
    if (body.role !== "PARENT" && body.role !== "CHILD") return fail(422, "Неизвестная роль.");
    if (!(await isFamilyMember(DB, user.family_id, user.id))) return fail(403, "Нет доступа к этой семье.");
    const code = await createInvite(DB, user.family_id, user.id, body.role);
    return json({ invite_code: code, role: body.role, expires_in_days: 7 }, 201);
  }

  if (method === "GET" && path === "/api/families/me") {
    if (!user.family_id) return fail(409, "Сначала вступи в семью или создай её.");
    if (!(await isFamilyMember(DB, user.family_id, user.id))) return fail(403, "Нет доступа к этой семье.");
    const family = await first<{ id: string; name: string }>(
      DB,
      "SELECT id, name FROM families WHERE id = ?",
      user.family_id
    );
    if (!family) return fail(404, "Семья не найдена.");
    const members = await all(
      DB,
      `SELECT u.id AS uid, u.display_name, m.role
       FROM members m JOIN users u ON u.id = m.user_id
       WHERE m.family_id = ? ORDER BY m.joined_at`,
      user.family_id
    );
    return json({
      family_id: family.id,
      family_name: family.name,
      role: user.role,
      display_name: user.display_name,
      members
    });
  }

  if (method === "POST" && path === "/api/attachments") {
    if (!user.family_id) return fail(409, "Сначала вступи в семью.");
    if (!(await isFamilyMember(DB, user.family_id, user.id))) return fail(403, "Нет доступа к этой семье.");
    const declaredLength = Number(request.headers.get("Content-Length") ?? "0");
    const maxSize = 10 * 1024 * 1024;
    const chunkSize = 1_000_000;
    if (declaredLength > maxSize) return fail(413, "Максимальный размер файла — 10 МБ.");
    const bytes = new Uint8Array(await request.arrayBuffer());
    if (bytes.byteLength === 0) return fail(422, "Файл пустой.");
    if (bytes.byteLength > maxSize) return fail(413, "Максимальный размер файла — 10 МБ.");

    let fileName = "file";
    try {
      fileName = decodeURIComponent((request.headers.get("X-File-Name") ?? "file").replace(/\+/g, " "));
    } catch {
      return fail(422, "Некорректное имя файла.");
    }
    fileName = fileName.replace(/[\/\\\r\n\0]/g, "_").slice(0, 160) || "file";
    const mimeType = text(request.headers.get("Content-Type")) || "application/octet-stream";
    const attachmentId = newId();
    const now = Date.now();

    const statements = [
      DB.prepare(
        `INSERT INTO attachments
         (id, family_id, object_key, file_name, mime_type, size, uploaded_by_uid, created_at)
         VALUES (?, ?, ?, ?, ?, ?, ?, ?)`
      ).bind(
        attachmentId,
        user.family_id,
        "d1:" + attachmentId,
        fileName,
        mimeType,
        bytes.byteLength,
        user.id,
        now
      )
    ];

    let chunkIndex = 0;
    for (let offset = 0; offset < bytes.byteLength; offset += chunkSize) {
      const chunk = bytes.slice(offset, Math.min(offset + chunkSize, bytes.byteLength));
      statements.push(
        DB.prepare(
          "INSERT INTO attachment_chunks (attachment_id, chunk_index, data) VALUES (?, ?, ?)"
        ).bind(attachmentId, chunkIndex++, chunk)
      );
    }

    try {
      await DB.batch(statements);
    } catch (error) {
      console.error("D1 attachment save failed:", error);
      return fail(507, "Не удалось сохранить файл в бесплатном хранилище D1. Возможно, место закончилось.");
    }

    return json({
      id: attachmentId,
      file_name: fileName,
      mime_type: mimeType,
      size: bytes.byteLength
    }, 201);
  }

  const attachmentMatch = path.match(/^\/api\/attachments\/([A-Za-z0-9_-]+)$/);
  if (method === "GET" && attachmentMatch) {
    if (!user.family_id) return fail(409, "Сначала вступи в семью.");
    const attachment = await first<{
      file_name: string;
      mime_type: string;
      size: number;
    }>(
      DB,
      "SELECT file_name, mime_type, size FROM attachments WHERE id = ? AND family_id = ?",
      attachmentMatch[1],
      user.family_id
    );
    if (!attachment) return fail(404, "Файл не найден.");

    const chunks = await all<{ chunk_index: number; data: ArrayBuffer | Uint8Array }>(
      DB,
      "SELECT chunk_index, data FROM attachment_chunks WHERE attachment_id = ? ORDER BY chunk_index",
      attachmentMatch[1]
    );
    if (chunks.length === 0) return fail(404, "Файл не найден в хранилище.");
    const output = new Uint8Array(attachment.size);
    let offset = 0;
    for (const chunk of chunks) {
      const part = chunk.data instanceof ArrayBuffer
        ? new Uint8Array(chunk.data)
        : new Uint8Array(chunk.data);
      output.set(part, offset);
      offset += part.byteLength;
    }
    if (offset !== attachment.size) return fail(500, "Файл сохранён не полностью.");

    const headers = new Headers(corsHeaders());
    headers.set("Content-Type", attachment.mime_type || "application/octet-stream");
    headers.set("Content-Length", String(attachment.size));
    headers.set("Content-Disposition", "attachment; filename*=UTF-8''" + encodeURIComponent(attachment.file_name));
    headers.set("Cache-Control", "private, no-store");
    return new Response(output, { headers });
  }

  if (path === "/api/reminders" && method === "GET") {
    if (!user.family_id) return fail(409, "Сначала вступи в семью или создай её.");
    if (!(await isFamilyMember(DB, user.family_id, user.id))) return fail(403, "Нет доступа к этой семье.");
    await advanceRecurringReminders(DB);
    const reminders = await all(
      DB,
      `SELECT id, title, due_at, assigned_to_uid, assigned_to_name,
              created_by_uid, created_by_name, status, repeat_days, time_zone, next_due_at
       FROM reminders WHERE family_id = ? ORDER BY due_at ASC, id ASC`,
      user.family_id
    );
    return json(reminders);
  }

  if (path === "/api/reminders" && method === "POST") {
    const body = await readBody(request);
    if (!body) return fail(400, "Некорректные данные.");
    if (!user.family_id) return fail(409, "Сначала вступи в семью или создай её.");
    const title = text(body.title);
    const requestedDueAt = Number(body.due_at);
    const assignedToUid = text(body.assigned_to_uid);
    const repeatDays = Number(body.repeat_days ?? 0);
    const timeZone = text(body.time_zone) || "UTC";
    if (!title || title.length > 100 || !Number.isSafeInteger(requestedDueAt) || requestedDueAt <= 0 ||
        !assignedToUid || !Number.isInteger(repeatDays) || repeatDays < 0 || repeatDays > 127) {
      return fail(422, "Проверь название, время, участника и дни повтора.");
    }
    let dueAt = requestedDueAt;
    let nextDueAt: number | null = null;
    if (repeatDays > 0) {
      if (timeZone.length > 100) return fail(422, "Некорректный часовой пояс.");
      try {
        new Intl.DateTimeFormat("en-US", { timeZone }).format(new Date());
        dueAt = firstRepeatOccurrence(requestedDueAt, repeatDays, timeZone, Date.now());
        nextDueAt = nextRepeatOccurrence(dueAt, repeatDays, timeZone);
      } catch {
        return fail(422, "Не удалось рассчитать повтор. Проверь выбранные дни и часовой пояс.");
      }
    }
    if (!(await isFamilyMember(DB, user.family_id, user.id))) return fail(403, "Нет доступа к этой семье.");
    const target = await first<{ id: string; display_name: string }>(
      DB,
      `SELECT u.id, u.display_name FROM users u
       JOIN members m ON m.user_id = u.id
       WHERE m.family_id = ? AND u.id = ?`,
      user.family_id,
      assignedToUid
    );
    if (!target) return fail(404, "Участник семьи не найден.");
    if (user.role === "CHILD" && target.id !== user.id) {
      return fail(403, "Ребёнок может создавать задачу только себе.");
    }
    const now = Date.now();
    const inserted = await first<{ id: number }>(
      DB,
      `INSERT INTO reminders
       (family_id, title, due_at, assigned_to_uid, assigned_to_name,
        created_by_uid, created_by_name, status, created_at, updated_at,
        repeat_days, time_zone, next_due_at)
       VALUES (?, ?, ?, ?, ?, ?, ?, 'Ожидает', ?, ?, ?, ?, ?)
       RETURNING id`,
      user.family_id,
      title,
      dueAt,
      target.id,
      target.display_name,
      user.id,
      user.display_name,
      now,
      now,
      repeatDays,
      timeZone,
      nextDueAt
    );
    if (!inserted) return fail(500, "Не удалось создать напоминание.");
    const reminder = await first(
      DB,
      `SELECT id, title, due_at, assigned_to_uid, assigned_to_name,
              created_by_uid, created_by_name, status, repeat_days, time_zone, next_due_at
       FROM reminders WHERE id = ?`,
      inserted.id
    );
    return json(reminder, 201);
  }

  const reminderMatch = path.match(/^\/api\/reminders\/(\d+)$/);
  if (method === "DELETE" && reminderMatch) {
    if (!user.family_id) return fail(409, "Сначала вступи в семью.");
    if (!(await isFamilyMember(DB, user.family_id, user.id))) return fail(403, "Нет доступа к этой семье.");
    const reminderId = Number(reminderMatch[1]);
    const reminder = await first<{ assigned_to_uid: string }>(
      DB,
      "SELECT assigned_to_uid FROM reminders WHERE id = ? AND family_id = ?",
      reminderId,
      user.family_id
    );
    if (!reminder) return fail(404, "Напоминание не найдено.");
    if (user.role !== "PARENT" && reminder.assigned_to_uid !== user.id) {
      return fail(403, "Удалить это напоминание может родитель или назначенный участник.");
    }
    await run(DB, "DELETE FROM reminders WHERE id = ? AND family_id = ?", reminderId, user.family_id);
    return json({ ok: true });
  }

  if (method === "PATCH" && reminderMatch) {
    const body = await readBody(request);
    if (!body) return fail(400, "Некорректные данные.");
    if (!user.family_id) return fail(409, "Сначала вступи в семью или создай её.");
    const reminderId = Number(reminderMatch[1]);
    const status = text(body.status);
    if (!STATUSES.has(status)) return fail(422, "Неизвестный этап напоминания.");
    if (!(await isFamilyMember(DB, user.family_id, user.id))) return fail(403, "Нет доступа к этой семье.");
    const reminder = await first<{ assigned_to_uid: string; status: string; title: string }>(
      DB,
      "SELECT assigned_to_uid, status, title FROM reminders WHERE id = ? AND family_id = ?",
      reminderId,
      user.family_id
    );
    if (!reminder) return fail(404, "Напоминание не найдено.");
    if (user.role !== "CHILD") return fail(403, "Менять этапы напоминаний может только ребёнок.");
    if (reminder.assigned_to_uid !== user.id) {
      return fail(403, "Это напоминание назначено другому участнику.");
    }
    await run(
      DB,
      "UPDATE reminders SET status = ?, updated_at = ? WHERE id = ? AND family_id = ?",
      status,
      Date.now(),
      reminderId,
      user.family_id
    );
    const updated = await first(
      DB,
      `SELECT id, title, due_at, assigned_to_uid, assigned_to_name,
              created_by_uid, created_by_name, status
       FROM reminders WHERE id = ?`,
      reminderId
    );
    if (user.role === "CHILD" && status === "В процессе" && reminder.status !== status) {
      await pushToParents(DB, env, user.family_id, user.id, "Family · Напоминание принято", user.display_name + " нажал(а) «Сделаю»: " + reminder.title);
    }
    return json(updated);
  }

  if (path === "/api/messages" && method === "GET") {
    if (!user.family_id) return fail(409, "Сначала вступи в семью или создай её.");
    if (!(await isFamilyMember(DB, user.family_id, user.id))) return fail(403, "Нет доступа к этой семье.");
    const afterId = Math.max(0, Number(url.searchParams.get("after_id") ?? "0") || 0);
    const rows = await all(
      DB,
      `SELECT m.id, m.sender_uid, m.sender_name, m.text, m.created_at, m.edited_at,
              a.id AS attachment_id, a.file_name AS attachment_name,
              a.mime_type AS attachment_mime_type, a.size AS attachment_size
       FROM messages m LEFT JOIN attachments a ON a.id = m.attachment_id
       WHERE m.family_id = ? AND m.id > ?
       ORDER BY m.id DESC LIMIT 100`,
      user.family_id,
      afterId
    );
    return json(rows.reverse());
  }

  const messageMatch = path.match(/^\/api\/messages\/(\d+)$/);
  if (method === "PATCH" && messageMatch) {
    const body = await readBody(request);
    if (!body) return fail(400, "Некорректные данные.");
    if (!user.family_id) return fail(409, "Сначала вступи в семью.");
    if (!(await isFamilyMember(DB, user.family_id, user.id))) return fail(403, "Нет доступа к этой семье.");
    const messageId = Number(messageMatch[1]);
    const messageText = text(body.text);
    if (!messageText || messageText.length > 1000) {
      return fail(422, "Сообщение должно содержать от 1 до 1000 символов.");
    }
    const message = await first<{ sender_uid: string; attachment_id: string | null }>(
      DB,
      "SELECT sender_uid, attachment_id FROM messages WHERE id = ? AND family_id = ?",
      messageId,
      user.family_id
    );
    if (!message) return fail(404, "Сообщение не найдено.");
    if (message.sender_uid !== user.id) return fail(403, "Изменять можно только свои сообщения.");
    if (message.attachment_id) return fail(400, "Сообщение с вложением нельзя редактировать.");
    await run(
      DB,
      "UPDATE messages SET text = ?, edited_at = ? WHERE id = ? AND family_id = ? AND sender_uid = ?",
      messageText,
      Date.now(),
      messageId,
      user.family_id,
      user.id
    );
    return json({ ok: true });
  }

  if (method === "DELETE" && messageMatch) {
    if (!user.family_id) return fail(409, "Сначала вступи в семью.");
    if (!(await isFamilyMember(DB, user.family_id, user.id))) return fail(403, "Нет доступа к этой семье.");
    const messageId = Number(messageMatch[1]);
    const message = await first<{ sender_uid: string; attachment_id: string | null }>(
      DB,
      "SELECT sender_uid, attachment_id FROM messages WHERE id = ? AND family_id = ?",
      messageId,
      user.family_id
    );
    if (!message) return fail(404, "Сообщение не найдено.");
    if (message.sender_uid !== user.id) return fail(403, "Удалять можно только свои сообщения.");
    await run(
      DB,
      "DELETE FROM messages WHERE id = ? AND family_id = ? AND sender_uid = ?",
      messageId,
      user.family_id,
      user.id
    );
    if (message.attachment_id) {
      const stillUsed = await first<{ id: number }>(
        DB,
        "SELECT id FROM messages WHERE attachment_id = ? LIMIT 1",
        message.attachment_id
      );
      if (!stillUsed) {
        await run(
          DB,
          "DELETE FROM attachments WHERE id = ? AND family_id = ?",
          message.attachment_id,
          user.family_id
        );
      }
    }
    return json({ ok: true });
  }

  if (path === "/api/messages" && method === "POST") {
    const body = await readBody(request);
    if (!body) return fail(400, "Некорректные данные.");
    if (!user.family_id) return fail(409, "Сначала вступи в семью или создай её.");
    const messageText = text(body.text);
    const attachmentId = text(body.attachment_id) || null;
    if ((!messageText && !attachmentId) || messageText.length > 1000) {
      return fail(422, "Добавь текст сообщения или файл.");
    }
    if (!(await isFamilyMember(DB, user.family_id, user.id))) return fail(403, "Нет доступа к этой семье.");
    let attachmentName = "";
    if (attachmentId) {
      const attachment = await first<{ file_name: string }>(
        DB,
        "SELECT file_name FROM attachments WHERE id = ? AND family_id = ?",
        attachmentId,
        user.family_id
      );
      if (!attachment) return fail(404, "Вложение не найдено в этой семье.");
      attachmentName = attachment.file_name;
    }
    const inserted = await first<{ id: number }>(
      DB,
      `INSERT INTO messages (family_id, sender_uid, sender_name, text, created_at, attachment_id)
       VALUES (?, ?, ?, ?, ?, ?) RETURNING id`,
      user.family_id,
      user.id,
      user.display_name,
      messageText,
      Date.now(),
      attachmentId
    );
    if (!inserted) return fail(500, "Не удалось отправить сообщение.");
    const message = await first(
      DB,
      `SELECT m.id, m.sender_uid, m.sender_name, m.text, m.created_at, m.edited_at,
              a.id AS attachment_id, a.file_name AS attachment_name,
              a.mime_type AS attachment_mime_type, a.size AS attachment_size
       FROM messages m LEFT JOIN attachments a ON a.id = m.attachment_id
       WHERE m.id = ?`,
      inserted.id
    );
    await pushToParents(
      DB, env, user.family_id, user.id,
      "Family · Новое сообщение от " + user.display_name,
      messageText || ("Отправлен файл: " + attachmentName)
    );
    return json(message, 201);
  }

  return fail(404, "Маршрут не найден.");
}

export default {
  async fetch(request: Request, env: Env): Promise<Response> {
    if (request.method === "OPTIONS") {
      return new Response(null, { status: 204, headers: corsHeaders() });
    }
    try {
      return await handleApi(request, env);
    } catch (error) {
      console.error("Family Worker error:", error);
      return fail(500, "Внутренняя ошибка сервера. Попробуй позже.");
    }
  },
  async scheduled(_controller: unknown, env: Env): Promise<void> {
    await advanceRecurringReminders(env.DB);
  }
};