package com.dima.family

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.Date

data class FamilyAccount(
    val uid: String,
    val username: String,
    val displayName: String,
    val role: String,
    val familyId: String?
)

data class FamilyAuthResult(
    val token: String,
    val account: FamilyAccount
)

data class FamilySession(
    val familyId: String,
    val familyName: String,
    val role: String,
    val displayName: String,
    val inviteCode: String = ""
)

data class FamilyMember(
    val uid: String,
    val displayName: String,
    val role: String
)

data class FamilyInfo(
    val session: FamilySession,
    val members: List<FamilyMember>
)

data class FamilyMessage(
    val id: String,
    val senderUid: String,
    val senderName: String,
    val text: String,
    val createdAt: Date,
    val attachmentId: String? = null,
    val attachmentName: String? = null,
    val attachmentMimeType: String? = null,
    val attachmentSize: Long = 0L,
    val editedAt: Date? = null
)

data class FamilyAttachment(
    val id: String,
    val name: String,
    val mimeType: String,
    val size: Long
)

object FamilyServerApi {
    private fun baseUrl(value: String): String {
        val clean = value.trim().removeSuffix("/")
        require(clean.startsWith("https://") || clean.startsWith("http://")) {
            "Адрес сервера должен начинаться с http:// или https://."
        }
        return clean
    }

    private suspend fun request(
        serverUrl: String,
        path: String,
        method: String = "GET",
        token: String? = null,
        body: JSONObject? = null
    ): String = withContext(Dispatchers.IO) {
        val connection = (URL(baseUrl(serverUrl) + path).openConnection() as HttpURLConnection)
        try {
            connection.requestMethod = method
            connection.connectTimeout = 12000
            connection.readTimeout = 15000
            connection.setRequestProperty("Accept", "application/json")
            if (!token.isNullOrBlank()) {
                connection.setRequestProperty("Authorization", "Bearer $token")
            }
            if (body != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                connection.outputStream.use { output ->
                    output.write(body.toString().toByteArray(Charsets.UTF_8))
                }
            }

            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.use { input ->
                BufferedReader(InputStreamReader(input, Charsets.UTF_8)).readText()
            }.orEmpty()

            if (code !in 200..299) {
                val message = runCatching {
                    JSONObject(text).optString("detail").ifBlank { "Ошибка сервера ($code)." }
                }.getOrDefault("Ошибка сервера ($code).")
                throw IllegalStateException(message)
            }
            text
        } finally {
            connection.disconnect()
        }
    }

    private fun json(
        username: String,
        password: String,
        displayName: String? = null,
        role: String? = null
    ) = JSONObject().apply {
        put("username", username)
        put("password", password)
        if (displayName != null) put("display_name", displayName)
        if (role != null) put("role", role)
    }

    private fun parseAccount(value: JSONObject): FamilyAccount = FamilyAccount(
        uid = value.optString("uid"),
        username = value.optString("username"),
        displayName = value.optString("display_name"),
        role = value.optString("role", "CHILD"),
        familyId = value.optString("family_id").takeIf { it.isNotBlank() && it != "null" }
    )

    private fun parseAuth(value: JSONObject) = FamilyAuthResult(
        token = value.getString("access_token"),
        account = parseAccount(value.getJSONObject("user"))
    )

    suspend fun register(
        serverUrl: String,
        role: String,
        displayName: String,
        username: String,
        password: String
    ): FamilyAuthResult {
        val body = json(username, password, displayName, role)
        return parseAuth(JSONObject(request(serverUrl, "/api/auth/register", "POST", body = body)))
    }

    suspend fun login(
        serverUrl: String,
        username: String,
        password: String
    ): FamilyAuthResult {
        return parseAuth(
            JSONObject(request(serverUrl, "/api/auth/login", "POST", body = json(username, password)))
        )
    }

    suspend fun me(serverUrl: String, token: String): FamilyAccount {
        return parseAccount(JSONObject(request(serverUrl, "/api/me", token = token)))
    }

    suspend fun logout(serverUrl: String, token: String) {
        request(serverUrl, "/api/auth/logout", "POST", token)
    }

    suspend fun createFamily(
        serverUrl: String,
        token: String,
        familyName: String
    ): FamilySession {
        val value = JSONObject(
            request(
                serverUrl,
                "/api/families",
                "POST",
                token,
                JSONObject().put("family_name", familyName)
            )
        )
        return FamilySession(
            value.getString("family_id"),
            value.getString("family_name"),
            value.getString("role"),
            value.getString("display_name"),
            value.optString("invite_code")
        )
    }

    suspend fun joinFamily(
        serverUrl: String,
        token: String,
        inviteCode: String
    ): FamilySession {
        val value = JSONObject(
            request(
                serverUrl,
                "/api/families/join",
                "POST",
                token,
                JSONObject().put("invite_code", inviteCode)
            )
        )
        return FamilySession(
            value.getString("family_id"),
            value.getString("family_name"),
            value.getString("role"),
            value.getString("display_name"),
            value.optString("invite_code")
        )
    }

    suspend fun familyInfo(serverUrl: String, token: String): FamilyInfo {
        val value = JSONObject(request(serverUrl, "/api/families/me", token = token))
        val session = FamilySession(
            value.getString("family_id"),
            value.getString("family_name"),
            value.getString("role"),
            value.getString("display_name")
        )
        val array = value.optJSONArray("members") ?: JSONArray()
        val members = (0 until array.length()).mapNotNull { index ->
            val member = array.optJSONObject(index) ?: return@mapNotNull null
            FamilyMember(
                member.optString("uid"),
                member.optString("display_name", "Участник"),
                member.optString("role", "CHILD")
            )
        }
        return FamilyInfo(session, members)
    }

    suspend fun createInvite(
        serverUrl: String,
        token: String,
        role: String
    ): String {
        val value = JSONObject(
            request(
                serverUrl,
                "/api/families/invites",
                "POST",
                token,
                JSONObject().put("role", role)
            )
        )
        return value.getString("invite_code")
    }

    private fun parseReminder(value: JSONObject): FamilyReminder {
        return FamilyReminder(
            id = value.getLong("id"),
            title = value.getString("title"),
            dueAt = value.getLong("due_at"),
            assignedTo = value.optString("assigned_to_name"),
            status = value.optString("status", "Ожидает"),
            assignedToUid = value.optString("assigned_to_uid"),
            repeatDays = value.optInt("repeat_days", 0),
            timeZone = value.optString("time_zone", "UTC"),
            nextDueAt = value.optLong("next_due_at").takeIf { it > 0L }
        )
    }

    suspend fun reminders(serverUrl: String, token: String): List<FamilyReminder> {
        val array = JSONArray(request(serverUrl, "/api/reminders", token = token))
        return (0 until array.length()).mapNotNull { index ->
            runCatching { parseReminder(array.getJSONObject(index)) }.getOrNull()
        }
    }

    suspend fun addReminder(
        serverUrl: String,
        token: String,
        title: String,
        dueAt: Long,
        assignedToUid: String,
        repeatDays: Int = 0,
        timeZone: String = "UTC"
    ): FamilyReminder {
        val body = JSONObject()
            .put("title", title)
            .put("due_at", dueAt)
            .put("assigned_to_uid", assignedToUid)
            .put("repeat_days", repeatDays)
            .put("time_zone", timeZone)
        return parseReminder(
            JSONObject(request(serverUrl, "/api/reminders", "POST", token, body))
        )
    }

    suspend fun updateReminderStatus(
        serverUrl: String,
        token: String,
        reminderId: Long,
        status: String
    ) {
        val body = JSONObject().put("status", status)
        request(serverUrl, "/api/reminders/$reminderId", "PATCH", token, body)
    }

    suspend fun deleteReminder(serverUrl: String, token: String, reminderId: Long) {
        request(serverUrl, "/api/reminders/$reminderId", "DELETE", token)
    }

    suspend fun messages(serverUrl: String, token: String): List<FamilyMessage> {
        val array = JSONArray(request(serverUrl, "/api/messages", token = token))
        return (0 until array.length()).mapNotNull { index ->
            val value = array.optJSONObject(index) ?: return@mapNotNull null
            FamilyMessage(
                id = value.optLong("id").toString(),
                senderUid = value.optString("sender_uid"),
                senderName = value.optString("sender_name"),
                text = value.optString("text"),
                createdAt = Date(value.optLong("created_at")),
                attachmentId = value.optString("attachment_id").takeIf { it.isNotBlank() && it != "null" },
                attachmentName = value.optString("attachment_name").takeIf { it.isNotBlank() && it != "null" },
                attachmentMimeType = value.optString("attachment_mime_type").takeIf { it.isNotBlank() && it != "null" },
                attachmentSize = value.optLong("attachment_size"),
                editedAt = value.optLong("edited_at").takeIf { it > 0 }?.let(::Date)
            )
        }
    }

    suspend fun sendMessage(
        serverUrl: String,
        token: String,
        text: String,
        attachmentId: String? = null
    ) {
        val body = JSONObject().put("text", text)
        if (!attachmentId.isNullOrBlank()) body.put("attachment_id", attachmentId)
        request(serverUrl, "/api/messages", "POST", token, body)
    }

    suspend fun editMessage(
        serverUrl: String,
        token: String,
        messageId: String,
        text: String
    ) {
        request(
            serverUrl,
            "/api/messages/$messageId",
            "PATCH",
            token,
            JSONObject().put("text", text)
        )
    }

    suspend fun deleteMessage(serverUrl: String, token: String, messageId: String) {
        request(serverUrl, "/api/messages/$messageId", "DELETE", token)
    }

    suspend fun registerPushToken(serverUrl: String, token: String, pushToken: String) {
        request(
            serverUrl,
            "/api/push/register",
            "POST",
            token,
            JSONObject().put("token", pushToken)
        )
    }

    suspend fun uploadAttachment(
        serverUrl: String,
        token: String,
        fileName: String,
        mimeType: String,
        bytes: ByteArray
    ): FamilyAttachment = withContext(Dispatchers.IO) {
        require(bytes.isNotEmpty()) { "Файл пустой." }
        require(bytes.size <= 10 * 1024 * 1024) { "Максимальный размер файла — 10 МБ." }
        val encodedName = java.net.URLEncoder.encode(fileName, "UTF-8")
        val connection = (URL(baseUrl(serverUrl) + "/api/attachments").openConnection() as HttpURLConnection)
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 20000
            connection.readTimeout = 30000
            connection.doOutput = true
            connection.setRequestProperty("Authorization", "Bearer $token")
            connection.setRequestProperty("Content-Type", mimeType.ifBlank { "application/octet-stream" })
            connection.setRequestProperty("X-File-Name", encodedName)
            connection.setRequestProperty("Accept", "application/json")
            connection.setFixedLengthStreamingMode(bytes.size)
            connection.outputStream.use { it.write(bytes) }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val response = stream?.use { BufferedReader(InputStreamReader(it, Charsets.UTF_8)).readText() }.orEmpty()
            if (code !in 200..299) {
                val detail = runCatching { JSONObject(response).optString("detail") }
                    .getOrDefault("").ifBlank { "Ошибка загрузки файла ($code)." }
                throw IllegalStateException(detail)
            }
            val value = JSONObject(response)
            FamilyAttachment(
                id = value.getString("id"),
                name = value.getString("file_name"),
                mimeType = value.optString("mime_type", mimeType),
                size = value.optLong("size", bytes.size.toLong())
            )
        } finally {
            connection.disconnect()
        }
    }

    suspend fun downloadAttachment(serverUrl: String, token: String, attachmentId: String): ByteArray =
        withContext(Dispatchers.IO) {
            val connection = (URL(baseUrl(serverUrl) + "/api/attachments/" + attachmentId).openConnection() as HttpURLConnection)
            try {
                connection.requestMethod = "GET"
                connection.connectTimeout = 15000
                connection.readTimeout = 30000
                connection.setRequestProperty("Authorization", "Bearer $token")
                val code = connection.responseCode
                if (code !in 200..299) {
                    val body = connection.errorStream?.use {
                        BufferedReader(InputStreamReader(it, Charsets.UTF_8)).readText()
                    }.orEmpty()
                    val detail = runCatching { JSONObject(body).optString("detail") }
                        .getOrDefault("").ifBlank { "Не удалось скачать файл ($code)." }
                    throw IllegalStateException(detail)
                }
                connection.inputStream.use { input ->
                    val output = java.io.ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    var total = 0
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        require(total <= 10 * 1024 * 1024) { "Файл превышает лимит 10 МБ." }
                        output.write(buffer, 0, count)
                    }
                    output.toByteArray()
                }
            } finally {
                connection.disconnect()
            }
        }
}
