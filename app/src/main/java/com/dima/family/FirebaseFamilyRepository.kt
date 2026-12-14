package com.dima.family

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.Timestamp
import kotlinx.coroutines.tasks.await
import java.util.Date
import java.util.Locale
import java.util.UUID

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

data class FamilyMessage(
    val id: String,
    val senderUid: String,
    val senderName: String,
    val text: String,
    val createdAt: Date
)

object FirebaseFamilyRepository {
    fun isConfigured(context: Context): Boolean = try {
        FirebaseApp.getApps(context).isNotEmpty() || FirebaseApp.initializeApp(context) != null
    } catch (_: Exception) {
        false
    }

    suspend fun signInWithGoogle(activity: Activity): FirebaseUser {
        val clientIdRes = activity.resources.getIdentifier(
            "default_web_client_id", "string", activity.packageName
        )
        if (clientIdRes == 0) {
            throw IllegalStateException("В Firebase не найден Web client ID. Проверь Google Sign-In и google-services.json.")
        }

        val manager = CredentialManager.create(activity)
        val googleOption = GetGoogleIdOption.Builder()
            .setServerClientId(activity.getString(clientIdRes))
            .setFilterByAuthorizedAccounts(false)
            .build()
        val request = GetCredentialRequest.Builder()
            .addCredentialOption(googleOption)
            .build()
        val result = manager.getCredential(context = activity, request = request)
        val custom = result.credential as? CustomCredential
            ?: throw IllegalStateException("Google не вернул ID-токен.")
        if (custom.type != GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
            throw IllegalStateException("Выбранный способ входа не поддерживается.")
        }
        val idToken = GoogleIdTokenCredential.createFrom(custom.data).idToken
        val credential = GoogleAuthProvider.getCredential(idToken, null)
        return FirebaseAuth.getInstance().signInWithCredential(credential).await().user
            ?: throw IllegalStateException("Firebase не вернул пользователя.")
    }

    suspend fun restoreSession(uid: String): FamilySession? {
        val db = FirebaseFirestore.getInstance()
        val user = db.collection("users").document(uid).get().await()
        val familyId = user.getString("familyId") ?: return null
        val family = db.collection("families").document(familyId).get().await()
        if (!family.exists()) return null
        return FamilySession(
            familyId,
            family.getString("name") ?: "Моя семья",
            user.getString("role") ?: "CHILD",
            user.getString("displayName") ?: "Участник"
        )
    }

    suspend fun createFamily(uid: String, displayName: String, familyName: String): FamilySession {
        val db = FirebaseFirestore.getInstance()
        val familyId = UUID.randomUUID().toString()
        val inviteCode = newCode()
        val familyRef = db.collection("families").document(familyId)
        val batch = db.batch()
        batch.set(familyRef, mapOf(
            "name" to familyName,
            "createdBy" to uid,
            "createdAt" to FieldValue.serverTimestamp()
        ))
        batch.set(familyRef.collection("members").document(uid), mapOf(
            "uid" to uid,
            "displayName" to displayName,
            "role" to "PARENT",
            "joinedAt" to FieldValue.serverTimestamp()
        ))
        batch.set(db.collection("inviteCodes").document(inviteCode), mapOf(
            "familyId" to familyId,
            "familyName" to familyName,
            "role" to "CHILD",
            "createdBy" to uid,
            "createdAt" to FieldValue.serverTimestamp()
        ))
        batch.set(db.collection("users").document(uid), mapOf(
            "familyId" to familyId,
            "displayName" to displayName,
            "role" to "PARENT"
        ))
        batch.commit().await()
        return FamilySession(familyId, familyName, "PARENT", displayName, inviteCode)
    }

    suspend fun joinFamily(code: String, uid: String, displayName: String, expectedRole: String): FamilySession {
        val db = FirebaseFirestore.getInstance()
        val normalized = code.trim().uppercase(Locale.ROOT)
        val invitation = db.collection("inviteCodes").document(normalized).get().await()
        if (!invitation.exists()) throw IllegalArgumentException("Код приглашения не найден.")
        val role = invitation.getString("role") ?: "CHILD"
        if (role != expectedRole) {
            throw IllegalArgumentException(
                "Этот код для роли ${if (role == "PARENT") "родителя" else "ребёнка"}. Выбери соответствующую роль."
            )
        }
        val familyId = invitation.getString("familyId")
            ?: throw IllegalStateException("В приглашении отсутствует семья.")
        val familyName = invitation.getString("familyName") ?: "Моя семья"
        val batch = db.batch()
        batch.set(db.collection("families").document(familyId)
            .collection("members").document(uid), mapOf(
                "uid" to uid,
                "displayName" to displayName,
                "role" to role,
                "inviteCode" to normalized,
                "joinedAt" to FieldValue.serverTimestamp()
            ))
        batch.set(db.collection("users").document(uid), mapOf(
            "familyId" to familyId,
            "displayName" to displayName,
            "role" to role
        ))
        batch.commit().await()
        return FamilySession(familyId, familyName, role, displayName)
    }

    suspend fun createInvite(familyId: String, creatorUid: String, familyName: String, role: String): String {
        require(role == "PARENT" || role == "CHILD")
        val code = newCode()
        FirebaseFirestore.getInstance().collection("inviteCodes").document(code)
            .set(mapOf(
                "familyId" to familyId,
                "familyName" to familyName,
                "role" to role,
                "createdBy" to creatorUid,
                "createdAt" to FieldValue.serverTimestamp()
            )).await()
        return code
    }

    fun listenMembers(familyId: String, onChange: (List<FamilyMember>) -> Unit): ListenerRegistration {
        return FirebaseFirestore.getInstance().collection("families").document(familyId)
            .collection("members").addSnapshotListener { snapshot, error ->
                if (error != null || snapshot == null) return@addSnapshotListener
                onChange(snapshot.documents.map { doc ->
                    FamilyMember(doc.id, doc.getString("displayName") ?: "Участник", doc.getString("role") ?: "CHILD")
                })
            }
    }

    fun listenReminders(familyId: String, onChange: (List<FamilyReminder>) -> Unit): ListenerRegistration {
        return FirebaseFirestore.getInstance().collection("families").document(familyId)
            .collection("reminders").orderBy("dueAt", Query.Direction.ASCENDING)
            .addSnapshotListener { snapshot, error ->
                if (error != null || snapshot == null) return@addSnapshotListener
                val result = snapshot.documents.mapNotNull { doc ->
                    val due = doc.getTimestamp("dueAt")?.toDate()?.time ?: doc.getLong("dueAt")
                        ?: return@mapNotNull null
                    val title = doc.getString("title") ?: return@mapNotNull null
                    FamilyReminder(
                        doc.id.toLongOrNull() ?: doc.id.hashCode().toLong(),
                        title,
                        due,
                        doc.getString("assignedToName") ?: "",
                        doc.getString("status") ?: "Ожидает",
                        doc.getString("assignedToUid") ?: ""
                    )
                }
                onChange(result)
            }
    }

    suspend fun addReminder(familyId: String, creatorUid: String, creatorName: String, reminder: FamilyReminder) {
        FirebaseFirestore.getInstance().collection("families").document(familyId)
            .collection("reminders").document(reminder.id.toString())
            .set(mapOf(
                "title" to reminder.title,
                "dueAt" to Timestamp(Date(reminder.dueAt)),
                "assignedToName" to reminder.assignedTo,
                "assignedToUid" to reminder.assignedToUid,
                "createdByUid" to creatorUid,
                "createdByName" to creatorName,
                "status" to reminder.status,
                "updatedAt" to FieldValue.serverTimestamp()
            )).await()
    }

    suspend fun updateReminderStatus(familyId: String, reminderId: Long, status: String) {
        FirebaseFirestore.getInstance().collection("families").document(familyId)
            .collection("reminders").document(reminderId.toString())
            .update(mapOf("status" to status, "updatedAt" to FieldValue.serverTimestamp()))
            .await()
    }

    fun listenMessages(familyId: String, onChange: (List<FamilyMessage>) -> Unit): ListenerRegistration {
        return FirebaseFirestore.getInstance().collection("families").document(familyId)
            .collection("messages").orderBy("createdAt", Query.Direction.ASCENDING).limitToLast(100)
            .addSnapshotListener { snapshot, error ->
                if (error != null || snapshot == null) return@addSnapshotListener
                onChange(snapshot.documents.map { doc ->
                    FamilyMessage(
                        doc.id,
                        doc.getString("senderUid") ?: "",
                        doc.getString("senderName") ?: "Участник",
                        doc.getString("text") ?: "",
                        doc.getTimestamp("createdAt")?.toDate() ?: Date()
                    )
                })
            }
    }

    suspend fun sendMessage(familyId: String, senderUid: String, senderName: String, text: String) {
        val safe = text.trim().take(1000)
        if (safe.isEmpty()) return
        FirebaseFirestore.getInstance().collection("families").document(familyId)
            .collection("messages").add(mapOf(
                "senderUid" to senderUid,
                "senderName" to senderName,
                "text" to safe,
                "createdAt" to FieldValue.serverTimestamp()
            )).await()
    }

    private fun newCode(): String =
        UUID.randomUUID().toString().replace("-", "").take(10).uppercase(Locale.ROOT)
}

fun Context.findActivity(): Activity {
    var current = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    throw IllegalStateException("Для входа Google требуется Activity.")
}
