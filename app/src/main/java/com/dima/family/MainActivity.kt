package com.dima.family

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.DatePickerDialog
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.TimePickerDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.provider.OpenableColumns
import android.media.AudioAttributes
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import org.json.JSONArray
import org.json.JSONObject
import android.media.AudioManager
import android.os.IBinder
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.material3.CircularProgressIndicator
import androidx.core.content.FileProvider
import com.google.firebase.messaging.FirebaseMessaging
import java.io.File
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        ReminderNotifications.ensureChannel(this)

        if (
            Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 101)
        }

        setContent {
            FamilyApp()
        }
    }
}

private const val DEFAULT_FAMILY_SERVER_URL = "https://family-api.dimafamily.workers.dev"

private val familyColors = lightColorScheme(
    primary = Color(0xFF355C7D),
    secondary = Color(0xFF5B8E7D),
    background = Color(0xFFF4F6FA),
    surface = Color(0xFFFFFFFF)
)

@Composable
private fun FamilyApp() {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("family_profile", Context.MODE_PRIVATE) }

    var role by remember { mutableStateOf(prefs.getString("role", null)) }
    var serverUrl by remember { mutableStateOf((prefs.getString("server_url", null)?.takeIf { it.isNotBlank() }) ?: DEFAULT_FAMILY_SERVER_URL) }
    var token by remember { mutableStateOf(prefs.getString("session_token", "") ?: "") }
    var account by remember { mutableStateOf<FamilyAccount?>(null) }
    var family by remember { mutableStateOf<FamilySession?>(null) }
    var loading by remember { mutableStateOf(token.isNotBlank()) }
    var restoreError by remember { mutableStateOf("") }

    LaunchedEffect(serverUrl, token) {
        if (serverUrl.isBlank() || token.isBlank()) {
            account = null
            family = null
            loading = false
            return@LaunchedEffect
        }

        loading = true
        restoreError = ""
        try {
            val restoredAccount = FamilyServerApi.me(serverUrl, token)
            account = restoredAccount
            role = restoredAccount.role
            prefs.edit().putString("role", restoredAccount.role).apply()
            family = if (!restoredAccount.familyId.isNullOrBlank()) {
                FamilyServerApi.familyInfo(serverUrl, token).session
            } else {
                null
            }
            family?.let { session ->
                prefs.edit().putString("family_id", session.familyId).apply()
            }
        } catch (e: Exception) {
            restoreError = e.localizedMessage ?: "Не удалось восстановить вход. Проверь адрес сервера и подключение."
            prefs.edit().remove("session_token").remove("family_id").apply()
            token = ""
            account = null
            family = null
        } finally {
            loading = false
        }
    }

    MaterialTheme(colorScheme = familyColors) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            when {
                role == null -> RoleScreen { selected ->
                    prefs.edit().putString("role", selected).apply()
                    role = selected
                }
                loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
                account == null -> AccountScreen(
                    role = role ?: "CHILD",
                    initialServerUrl = serverUrl,
                    initialError = restoreError,
                    onAuthenticated = { address, result ->
                        val cleanAddress = address.trim().removeSuffix("/")
                        serverUrl = cleanAddress
                        token = result.token
                        account = result.account
                        restoreError = ""
                        prefs.edit()
                            .putString("server_url", cleanAddress)
                            .putString("session_token", result.token)
                            .putString("role", result.account.role)
                            .putString("display_name", result.account.displayName)
                            .apply()
                    }
                )
                family == null -> FamilySetupScreen(
                    serverUrl = serverUrl,
                    token = token,
                    account = account!!,
                    onReady = { session ->
                        family = session
                        account = account!!.copy(familyId = session.familyId)
                        prefs.edit().putString("family_id", session.familyId).apply()
                    }
                )
                else -> HomeScreen(
                    session = family!!,
                    currentUid = account!!.uid,
                    serverUrl = serverUrl,
                    token = token,
                    onSignOut = {
                        prefs.edit()
                            .remove("session_token")
                            .remove("family_id")
                            .apply()
                        token = ""
                        account = null
                        family = null
                        restoreError = ""
                    }
                )
            }
        }
    }
}

@Composable
private fun AccountScreen(
    role: String,
    initialServerUrl: String,
    initialError: String,
    onAuthenticated: (String, FamilyAuthResult) -> Unit
) {
    val scope = rememberCoroutineScope()
    var serverUrl by remember { mutableStateOf(initialServerUrl) }
    var username by remember { mutableStateOf("") }
    var displayName by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var isRegister by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(initialError) }

    Column(
        Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text("Family", fontSize = 38.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Text(if (role == "PARENT") "Режим: родитель" else "Режим: ребёнок")
        Spacer(Modifier.height(18.dp))
        OutlinedTextField(
            value = serverUrl,
            onValueChange = { serverUrl = it.take(200) },
            label = { Text("Адрес облачного сервера") },
            placeholder = { Text("https://family-api....workers.dev") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = username,
            onValueChange = { username = it.take(24) },
            label = { Text("Логин") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true
        )
        if (isRegister) {
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = displayName,
                onValueChange = { displayName = it.take(32) },
                label = { Text("Твоё имя") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )
        }
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = password,
            onValueChange = { password = it.take(128) },
            label = { Text("Пароль Family (от 8 символов)") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            visualTransformation = PasswordVisualTransformation()
        )
        Spacer(Modifier.height(14.dp))
        Button(
            onClick = {
                scope.launch {
                    busy = true
                    error = ""
                    try {
                        val cleanAddress = serverUrl.trim().removeSuffix("/")
                        require(cleanAddress.startsWith("https://")) {
                            "Укажи HTTPS-адрес Cloudflare Worker."
                        }
                        val result = if (isRegister) {
                            FamilyServerApi.register(
                                cleanAddress,
                                role,
                                displayName.trim(),
                                username.trim(),
                                password
                            )
                        } else {
                            FamilyServerApi.login(cleanAddress, username.trim(), password)
                        }
                        onAuthenticated(cleanAddress, result)
                    } catch (e: Exception) {
                        error = e.localizedMessage ?: "Не удалось подключиться к серверу."
                    } finally {
                        busy = false
                    }
                }
            },
            enabled = !busy && serverUrl.isNotBlank() && username.isNotBlank() &&
                password.length >= 8 && (!isRegister || displayName.isNotBlank()),
            modifier = Modifier.fillMaxWidth()
        ) {
            if (busy) CircularProgressIndicator() else Text(if (isRegister) "Создать аккаунт" else "Войти")
        }
        TextButton(onClick = {
            isRegister = !isRegister
            error = ""
        }) {
            Text(if (isRegister) "Уже есть аккаунт? Войти" else "Нет аккаунта? Зарегистрироваться")
        }
        if (error.isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            Text(error, color = MaterialTheme.colorScheme.error)
        }
    }
}

@Composable
private fun FamilySetupScreen(
    serverUrl: String,
    token: String,
    account: FamilyAccount,
    onReady: (FamilySession) -> Unit
) {
    val scope = rememberCoroutineScope()
    var familyName by remember { mutableStateOf("Моя семья") }
    var code by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }

    Column(
        Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.Center
    ) {
        Text("Семья", fontSize = 27.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Text("Аккаунт: ${account.displayName}")
        if (account.role == "PARENT") {
            Spacer(Modifier.height(14.dp))
            OutlinedTextField(
                value = familyName,
                onValueChange = { familyName = it.take(40) },
                label = { Text("Название семьи") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )
            Spacer(Modifier.height(8.dp))
            Button(
                onClick = {
                    scope.launch {
                        busy = true
                        error = ""
                        try {
                            onReady(FamilyServerApi.createFamily(serverUrl, token, familyName.trim()))
                        } catch (e: Exception) {
                            error = e.localizedMessage ?: "Не удалось создать семью."
                        } finally {
                            busy = false
                        }
                    }
                },
                enabled = !busy && familyName.isNotBlank(),
                modifier = Modifier.fillMaxWidth()
            ) { Text("Создать семью") }
            Spacer(Modifier.height(14.dp))
            Text("Или введи код приглашения в существующую семью.")
        } else {
            Spacer(Modifier.height(14.dp))
            Text("Попроси родителя прислать код приглашения ребёнка.")
        }
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = code,
            onValueChange = { value -> code = value.uppercase().filter { it.isLetterOrDigit() }.take(10) },
            label = { Text("Код приглашения") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true
        )
        Spacer(Modifier.height(8.dp))
        OutlinedButton(
            onClick = {
                scope.launch {
                    busy = true
                    error = ""
                    try {
                        onReady(FamilyServerApi.joinFamily(serverUrl, token, code))
                    } catch (e: Exception) {
                        error = e.localizedMessage ?: "Не удалось вступить в семью."
                    } finally {
                        busy = false
                    }
                }
            },
            enabled = !busy && code.length >= 8,
            modifier = Modifier.fillMaxWidth()
        ) { Text("Вступить по коду") }
        if (error.isNotBlank()) {
            Spacer(Modifier.height(12.dp))
            Text(error, color = MaterialTheme.colorScheme.error)
        }
    }
}


@Composable
private fun RoleScreen(onRoleSelected: (String) -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = "Family",
            fontSize = 38.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary
        )
        Spacer(Modifier.height(12.dp))
        Text("Кто будет пользоваться приложением?")
        Spacer(Modifier.height(28.dp))

        Button(
            onClick = { onRoleSelected("PARENT") },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Я родитель")
        }

        OutlinedButton(
            onClick = { onRoleSelected("CHILD") },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Я ребёнок")
        }

        Spacer(Modifier.height(20.dp))
        Text(
            text = "Пока это локальная демонстрационная версия. Вход через Google подключим вместе с семейной синхронизацией.",
            color = Color.Gray,
            fontSize = 13.sp
        )
    }
}

@Composable
private fun NameScreen(role: String, onContinue: (String) -> Unit) {
    var name by remember { mutableStateOf("") }
    val roleTitle = if (role == "PARENT") "родителя" else "ребёнка"

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            text = "Как вас зовут?",
            fontSize = 28.sp,
            fontWeight = FontWeight.Bold
        )
        Spacer(Modifier.height(8.dp))
        Text("Введите имя для профиля $roleTitle.")
        Spacer(Modifier.height(20.dp))
        OutlinedTextField(
            value = name,
            onValueChange = { name = it.take(32) },
            label = { Text("Имя") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(16.dp))
        Button(
            onClick = { onContinue(name.trim()) },
            enabled = name.trim().isNotEmpty(),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Продолжить")
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HomeScreen(
    session: FamilySession,
    currentUid: String,
    serverUrl: String,
    token: String,
    onSignOut: () -> Unit
) {
    val context = LocalContext.current
    val local = remember { ReminderRepository(context) }
    val scope = rememberCoroutineScope()
    var reminders by remember { mutableStateOf(local.getAll()) }
    var members by remember { mutableStateOf<List<FamilyMember>>(emptyList()) }
    var messages by remember { mutableStateOf<List<FamilyMessage>>(emptyList()) }
    var tab by remember { mutableStateOf(0) }
    var addDialog by remember { mutableStateOf(false) }
    var inviteCode by remember { mutableStateOf(session.inviteCode) }
    var error by remember { mutableStateOf("") }

    LaunchedEffect(serverUrl, token, currentUid) {
        try {
            val savedToken = context.getSharedPreferences("family_profile", Context.MODE_PRIVATE)
                .getString("fcm_token", null)
            if (!savedToken.isNullOrBlank()) {
                FamilyServerApi.registerPushToken(serverUrl, token, savedToken)
            }
            FirebaseMessaging.getInstance().token.addOnSuccessListener { pushToken ->
                scope.launch {
                    runCatching { FamilyServerApi.registerPushToken(serverUrl, token, pushToken) }
                }
            }
        } catch (_: Exception) {
            // Firebase is optional until google-services.json is configured.
        }
    }

    LaunchedEffect(serverUrl, token, session.familyId) {
        fun restoreLocalAlarms() {
            if (session.role != "CHILD") return
            local.getAll()
                .filter { it.assignedToUid == currentUid }
                .filter { it.status == "Ожидает" || it.repeatDays > 0 }
                .forEach { ReminderScheduler.schedule(context, it, force = true) }
        }

        restoreLocalAlarms()
        while (true) {
            try {
                val familyInfo = FamilyServerApi.familyInfo(serverUrl, token)
                val remoteReminders = FamilyServerApi.reminders(serverUrl, token)
                val remoteMessages = FamilyServerApi.messages(serverUrl, token)
                members = familyInfo.members
                messages = remoteMessages
                val oldReminderIds = local.getAll().map { it.id }.toSet()
                val remoteReminderIds = remoteReminders.map { it.id }.toSet()
                (oldReminderIds - remoteReminderIds).forEach { removedId ->
                    ReminderScheduler.cancel(context, removedId)
                    context.getSystemService(NotificationManager::class.java)
                        .cancel(ReminderNotifications.notificationId(removedId))
                }
                reminders = remoteReminders
                local.replaceAll(remoteReminders)
                if (session.role == "CHILD") {
                    remoteReminders
                        .filter { it.assignedToUid == currentUid }
                        .filter { it.status == "Ожидает" || it.repeatDays > 0 }
                        .forEach { ReminderScheduler.schedule(context, it) }
                }
                error = ""
            } catch (e: Exception) {
                error = e.localizedMessage ?: "Нет связи с облачным сервером. Показываю сохранённые данные."
            }
            kotlinx.coroutines.delay(30000L)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Family")
                        Text("${session.familyName} · ${session.displayName}", fontSize = 12.sp, color = Color.Gray)
                    }
                }
            )
        },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(tab == 0, { tab = 0 }, icon = { Text("✓") }, label = { Text("Задачи") })
                NavigationBarItem(tab == 1, { tab = 1 }, icon = { Text("✉") }, label = { Text("Чат") })
                NavigationBarItem(tab == 2, { tab = 2 }, icon = { Text("⌂") }, label = { Text("Семья") })
            }
        }
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when (tab) {
                0 -> ReminderListScreen(
                    reminders = reminders,
                    role = session.role,
                    currentUid = currentUid,
                    onAdd = { addDialog = true },
                    onDelete = { reminder ->
                        scope.launch {
                            try {
                                FamilyServerApi.deleteReminder(serverUrl, token, reminder.id)
                                local.remove(reminder.id)
                                reminders = local.getAll()
                                ReminderScheduler.cancel(context, reminder.id)
                                context.getSystemService(NotificationManager::class.java)
                                    .cancel(ReminderNotifications.notificationId(reminder.id))
                                ReminderAlarmService.stopSound()
                                context.stopService(Intent(context, ReminderAlarmService::class.java))
                            } catch (e: Exception) {
                                error = e.localizedMessage ?: "Не удалось удалить напоминание."
                            }
                        }
                    },
                    onStatusChange = { reminder, status ->
                        local.setStatus(reminder.id, status)
                        reminders = local.getAll()
                        if (status == "В процессе") {
                            ReminderAlarmService.stopSound()
                            ReminderNotifications.showProgress(context, reminder.copy(status = status))
                        } else if (status == "Готово") {
                            context.getSystemService(NotificationManager::class.java)
                                .cancel(ReminderNotifications.notificationId(reminder.id))
                            context.stopService(Intent(context, ReminderAlarmService::class.java))
                        }
                        scope.launch {
                            runCatching {
                                FamilyServerApi.updateReminderStatus(serverUrl, token, reminder.id, status)
                            }.onFailure {
                                error = it.localizedMessage ?: "Изменение сохранено на телефоне, но пока не отправлено."
                            }
                        }
                    },
                    onOpenAlarmSettings = {
                        if (Build.VERSION.SDK_INT >= 31) {
                            context.startActivity(
                                Intent(
                                    Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                                    android.net.Uri.parse("package:${context.packageName}")
                                )
                            )
                        }
                    }
                )
                1 -> FamilyChatScreen(
                    messages = messages,
                    currentUid = currentUid,
                    onSend = { messageText ->
                        scope.launch {
                            runCatching {
                                FamilyServerApi.sendMessage(serverUrl, token, messageText)
                                messages = FamilyServerApi.messages(serverUrl, token)
                            }.onFailure {
                                error = it.localizedMessage ?: "Не удалось отправить сообщение."
                            }
                        }
                    },
                    onEditMessage = { message, newText ->
                        scope.launch {
                            runCatching {
                                FamilyServerApi.editMessage(serverUrl, token, message.id, newText)
                                messages = FamilyServerApi.messages(serverUrl, token)
                            }.onFailure {
                                error = it.localizedMessage ?: "Не удалось изменить сообщение."
                            }
                        }
                    },
                    onDeleteMessage = { message ->
                        scope.launch {
                            runCatching {
                                FamilyServerApi.deleteMessage(serverUrl, token, message.id)
                                messages = FamilyServerApi.messages(serverUrl, token)
                            }.onFailure {
                                error = it.localizedMessage ?: "Не удалось удалить сообщение."
                            }
                        }
                    },
                    onSendAttachment = { uri ->
                        scope.launch {
                            try {
                                val resolver = context.contentResolver
                                val fileName = resolver.query(
                                    uri,
                                    arrayOf(OpenableColumns.DISPLAY_NAME),
                                    null,
                                    null,
                                    null
                                )?.use { cursor ->
                                    if (cursor.moveToFirst()) {
                                        val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                                        if (index >= 0) cursor.getString(index) else null
                                    } else null
                                } ?: "family_file"
                                val mimeType = resolver.getType(uri) ?: "application/octet-stream"
                                val bytes = resolver.openInputStream(uri)?.use { input ->
                                    val output = java.io.ByteArrayOutputStream()
                                    val buffer = ByteArray(8192)
                                    var total = 0
                                    while (true) {
                                        val count = input.read(buffer)
                                        if (count < 0) break
                                        total += count
                                        require(total <= 10 * 1024 * 1024) { "Максимальный размер файла — 10 МБ." }
                                        output.write(buffer, 0, count)
                                    }
                                    output.toByteArray()
                                } ?: throw IllegalStateException("Не удалось прочитать файл.")
                                val attachment = FamilyServerApi.uploadAttachment(
                                    serverUrl, token, fileName, mimeType, bytes
                                )
                                FamilyServerApi.sendMessage(
                                    serverUrl, token, "", attachment.id
                                )
                                messages = FamilyServerApi.messages(serverUrl, token)
                            } catch (e: Exception) {
                                error = e.localizedMessage ?: "Не удалось отправить файл."
                            }
                        }
                    },
                    onLoadImage = { message ->
                        val attachmentId = message.attachmentId ?: throw IllegalStateException("Вложение не найдено.")
                        FamilyServerApi.downloadAttachment(serverUrl, token, attachmentId)
                    },
                    onOpenAttachment = { message ->
                        scope.launch {
                            try {
                                val attachmentId = message.attachmentId
                                    ?: throw IllegalStateException("Вложение не найдено.")
                                val bytes = FamilyServerApi.downloadAttachment(serverUrl, token, attachmentId)
                                val safeName = (message.attachmentName ?: "family_file")
                                    .replace(Regex("[^A-Za-zА-Яа-яЁё0-9._ -]"), "_")
                                    .take(120)
                                val file = File(context.cacheDir, "family_${attachmentId}_${safeName}")
                                file.writeBytes(bytes)
                                val uri = FileProvider.getUriForFile(
                                    context,
                                    "${context.packageName}.fileprovider",
                                    file
                                )
                                val mime = message.attachmentMimeType ?: "application/octet-stream"
                                val openIntent = Intent(Intent.ACTION_VIEW)
                                    .setDataAndType(uri, mime)
                                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                context.startActivity(Intent.createChooser(openIntent, "Открыть файл"))
                            } catch (e: Exception) {
                                error = e.localizedMessage ?: "Не удалось открыть файл."
                            }
                        }
                    }
                )
                else -> FamilyMembersScreen(session, members, inviteCode, { inviteRole ->
                    scope.launch {
                        runCatching {
                            inviteCode = FamilyServerApi.createInvite(serverUrl, token, inviteRole)
                        }.onFailure {
                            error = it.localizedMessage ?: "Не удалось создать код."
                        }
                    }
                }, {
                    scope.launch {
                        runCatching { FamilyServerApi.logout(serverUrl, token) }
                        onSignOut()
                    }
                })
            }
        }
    }

    if (error.isNotBlank()) {
        AlertDialog(
            onDismissRequest = { error = "" },
            title = { Text("Family") },
            text = { Text(error) },
            confirmButton = { TextButton(onClick = { error = "" }) { Text("Понятно") } }
        )
    }

    if (addDialog) {
        ReminderDialog(
            role = session.role,
            displayName = session.displayName,
            members = members,
            onDismiss = { addDialog = false },
            onSave = { title, dueAt, assignedTo, repeatDays, timeZone ->
                val target = if (session.role == "CHILD") {
                    members.firstOrNull { it.uid == currentUid }
                } else {
                    members.firstOrNull { it.displayName.equals(assignedTo, ignoreCase = true) }
                }
                if (target == null) {
                    error = "Выбери участника из списка семьи."
                } else {
                    scope.launch {
                        try {
                            val created = FamilyServerApi.addReminder(
                                serverUrl, token, title, dueAt, target.uid, repeatDays, timeZone
                            )
                            local.replaceAll((local.getAll().filter { it.id != created.id }) + created)
                            reminders = local.getAll()
                            if (session.role == "CHILD" && target.uid == currentUid) ReminderScheduler.schedule(context, created)
                            addDialog = false
                        } catch (e: Exception) {
                            error = e.localizedMessage ?: "Не удалось отправить напоминание на сервер."
                        }
                    }
                }
            }
        )
    }
}


private fun decodeChatPreview(bytes: ByteArray): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (bounds.outWidth / sample > 1600 || bounds.outHeight / sample > 1600) sample *= 2
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
}

@Composable
private fun FamilyChatScreen(
    messages: List<FamilyMessage>,
    currentUid: String,
    onSend: (String) -> Unit,
    onEditMessage: (FamilyMessage, String) -> Unit,
    onDeleteMessage: (FamilyMessage) -> Unit,
    onSendAttachment: (Uri) -> Unit,
    onLoadImage: suspend (FamilyMessage) -> ByteArray,
    onOpenAttachment: (FamilyMessage) -> Unit
) {
    var input by remember { mutableStateOf("") }
    var editingMessage by remember { mutableStateOf<FamilyMessage?>(null) }
    var editText by remember { mutableStateOf("") }
    var deletingMessage by remember { mutableStateOf<FamilyMessage?>(null) }
    var openedImage by remember { mutableStateOf<Bitmap?>(null) }
    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri?.let(onSendAttachment)
    }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(onSendAttachment)
    }
    Column(Modifier.fillMaxSize().padding(14.dp)) {
        Text("Семейный чат", fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        if (messages.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text("Пока нет сообщений")
            }
        } else {
            LazyColumn(
                Modifier.weight(1f).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(messages, key = { it.id }) { message ->
                    Card(
                        Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(
                            containerColor = if (message.senderUid == currentUid) Color(0xFFEAF0F7) else Color.White
                        )
                    ) {
                        Column(Modifier.padding(12.dp)) {
                            Text(message.senderName, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                            if (message.text.isNotBlank()) Text(message.text)
                            if (!message.attachmentId.isNullOrBlank()) {
                                if (message.attachmentMimeType?.startsWith("image/") == true) {
                                    var imageBitmap by remember(message.attachmentId) { mutableStateOf<Bitmap?>(null) }
                                    var imageLoading by remember(message.attachmentId) { mutableStateOf(true) }
                                    var imageFailed by remember(message.attachmentId) { mutableStateOf(false) }
                                    LaunchedEffect(message.attachmentId) {
                                        try {
                                            imageBitmap = decodeChatPreview(onLoadImage(message))
                                            imageFailed = imageBitmap == null
                                        } catch (_: Exception) { imageFailed = true }
                                        finally { imageLoading = false }
                                    }
                                    if (imageBitmap != null) {
                                        Image(
                                            bitmap = imageBitmap!!.asImageBitmap(),
                                            contentDescription = message.attachmentName ?: "Фотография",
                                            modifier = Modifier.fillMaxWidth().height(230.dp).clickable { openedImage = imageBitmap },
                                            contentScale = ContentScale.Crop
                                        )
                                        TextButton(onClick = { onOpenAttachment(message) }) {
                                            Text("Открыть оригинал · ${(message.attachmentSize / 1024).coerceAtLeast(1)} КБ")
                                        }
                                    } else {
                                        Text(if (imageLoading) "Загружаем фотографию…" else "Не удалось показать фото", color = Color.Gray)
                                        if (!imageLoading) OutlinedButton(onClick = { onOpenAttachment(message) }) { Text("Открыть фото") }
                                    }
                                } else {
                                    OutlinedButton(onClick = { onOpenAttachment(message) }, modifier = Modifier.fillMaxWidth()) {
                                        Text("📎 ${message.attachmentName ?: "Вложение"} · ${(message.attachmentSize / 1024).coerceAtLeast(1)} КБ")
                                    }
                                }
                            }
                            Text(
                                SimpleDateFormat("dd.MM HH:mm", Locale.getDefault()).format(message.createdAt) +
                                    if (message.editedAt != null) " · изменено" else "",
                                color = Color.Gray,
                                fontSize = 11.sp
                            )
                            if (message.senderUid == currentUid) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    if (message.attachmentId.isNullOrBlank() && message.text.isNotBlank()) {
                                        TextButton(onClick = {
                                            editingMessage = message
                                            editText = message.text
                                        }) {
                                            Text("Изменить")
                                        }
                                    }
                                    TextButton(onClick = { deletingMessage = message }) {
                                        Text("Удалить")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { imagePicker.launch("image/*") }) {
                Text("Выбрать фото")
            }
            OutlinedButton(onClick = { filePicker.launch(arrayOf("*/*")) }) {
                Text("Открыть файлы")
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = input,
                onValueChange = { input = it.take(1000) },
                label = { Text("Сообщение") },
                modifier = Modifier.weight(1f)
            )
            Button(
                onClick = {
                    val text = input.trim()
                    if (text.isNotEmpty()) {
                        onSend(text)
                        input = ""
                    }
                },
                enabled = input.isNotBlank()
            ) { Text("Отправить") }
        }
        editingMessage?.let { message ->
            AlertDialog(
                onDismissRequest = { editingMessage = null },
                title = { Text("Изменить сообщение") },
                text = {
                    OutlinedTextField(
                        value = editText,
                        onValueChange = { editText = it.take(1000) },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Текст сообщения") }
                    )
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            val updatedText = editText.trim()
                            if (updatedText.isNotEmpty()) onEditMessage(message, updatedText)
                            editingMessage = null
                        },
                        enabled = editText.trim().isNotEmpty()
                    ) { Text("Сохранить") }
                },
                dismissButton = {
                    TextButton(onClick = { editingMessage = null }) { Text("Отмена") }
                }
            )
        }
        deletingMessage?.let { message ->
            AlertDialog(
                onDismissRequest = { deletingMessage = null },
                title = { Text("Удалить сообщение?") },
                text = { Text("Сообщение будет удалено у всех участников семьи.") },
                confirmButton = {
                    TextButton(onClick = { onDeleteMessage(message); deletingMessage = null }) { Text("Удалить") }
                },
                dismissButton = { TextButton(onClick = { deletingMessage = null }) { Text("Отмена") } }
            )
        }
    }
    openedImage?.let { bitmap ->
        AlertDialog(
            onDismissRequest = { openedImage = null },
            title = { Text("Фотография") },
            text = { Image(bitmap = bitmap.asImageBitmap(), contentDescription = "Фотография", modifier = Modifier.fillMaxWidth().height(420.dp), contentScale = ContentScale.Fit) },
            confirmButton = { TextButton(onClick = { openedImage = null }) { Text("Закрыть") } }
        )
    }
}

@Composable
private fun FamilyMembersScreen(
    session: FamilySession,
    members: List<FamilyMember>,
    inviteCode: String,
    onInvite: (String) -> Unit,
    onSignOut: () -> Unit
) {
    val context = LocalContext.current
    Column(
        Modifier.fillMaxSize().padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(session.familyName, fontSize = 24.sp, fontWeight = FontWeight.Bold)
        Text("Участники семьи", fontWeight = FontWeight.SemiBold)
        if (members.isEmpty()) Text("Загружаем участников…")
        members.forEach { member ->
            Card(Modifier.fillMaxWidth()) {
                Row(
                    Modifier.fillMaxWidth().padding(14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(member.displayName)
                    Text(if (member.role == "PARENT") "Родитель" else "Ребёнок")
                }
            }
        }
        if (session.role == "PARENT") {
            Text("Создать приглашение")
            Button(onClick = { onInvite("CHILD") }, modifier = Modifier.fillMaxWidth()) {
                Text("Код для ребёнка")
            }
            OutlinedButton(onClick = { onInvite("PARENT") }, modifier = Modifier.fillMaxWidth()) {
                Text("Код для родителя")
            }
            if (inviteCode.isNotBlank()) {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp)) {
                        Text("Код приглашения", fontWeight = FontWeight.Bold)
                        Text(inviteCode, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                        OutlinedButton(
                            onClick = {
                                val clipboard = android.content.ClipData.newPlainText("Family invite code", inviteCode)
                                val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                                manager.setPrimaryClip(clipboard)
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("Скопировать код") }
                    }
                }
            } else {
                Text("Создай код для ребёнка или родителя.")
            }
        }
        OutlinedButton(onClick = onSignOut, modifier = Modifier.fillMaxWidth()) {
            Text("Выйти из аккаунта")
        }
    }
}

@Composable
private fun ReminderListScreen(
    reminders: List<FamilyReminder>,
    role: String,
    currentUid: String,
    onAdd: () -> Unit,
    onStatusChange: (FamilyReminder, String) -> Unit,
    onDelete: (FamilyReminder) -> Unit,
    onOpenAlarmSettings: () -> Unit
) {
    val context = LocalContext.current
    var needsExactAlarmAccess by remember {
        mutableStateOf(
            Build.VERSION.SDK_INT >= 31 &&
                !context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()
        )
    }

    LaunchedEffect(role) {
        while (true) {
            needsExactAlarmAccess = Build.VERSION.SDK_INT >= 31 &&
                !context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()
            kotlinx.coroutines.delay(2000L)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 12.dp)
    ) {
        Card(
            colors = CardDefaults.cardColors(containerColor = Color(0xFFEAF0F7)),
            shape = RoundedCornerShape(16.dp)
        ) {
            Column(Modifier.padding(14.dp)) {
                Text("Семейная синхронизация", fontWeight = FontWeight.Bold)
                Text(
                    "Сохранённые задачи и этапы доступны офлайн и синхронизируются между участниками при подключении к сети.",
                    fontSize = 13.sp
                )
            }
        }

        if (needsExactAlarmAccess) {
            Spacer(Modifier.height(10.dp))
            OutlinedButton(
                onClick = onOpenAlarmSettings,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Разрешить точное время напоминаний")
            }
        }

        Spacer(Modifier.height(14.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Напоминания", fontSize = 22.sp, fontWeight = FontWeight.Bold)
            Button(onClick = onAdd) {
                Text("+ Добавить")
            }
        }
        Spacer(Modifier.height(8.dp))

        if (reminders.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center
            ) {
                Text("Пока нет напоминаний")
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(reminders, key = { it.id }) { reminder ->
                    ReminderCard(
                        reminder = reminder,
                        role = role,
                        currentUid = currentUid,
                        onStatusChange = { status -> onStatusChange(reminder, status) },
                        onDelete = { onDelete(reminder) }
                    )
                }
            }
        }
    }
}

@Composable
private fun ReminderCard(
    reminder: FamilyReminder,
    role: String,
    currentUid: String,
    onStatusChange: (String) -> Unit,
    onDelete: () -> Unit
) {
    var showDeleteConfirmation by remember(reminder.id) { mutableStateOf(false) }
    var currentTime by remember(reminder.id) { mutableLongStateOf(System.currentTimeMillis()) }

    LaunchedEffect(reminder.id) {
        while (true) {
            currentTime = System.currentTimeMillis()
            kotlinx.coroutines.delay(1000L)
        }
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = Color.White)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(reminder.title, fontWeight = FontWeight.Bold, fontSize = 17.sp)
            Text("Кому: ${reminder.assignedTo}", fontSize = 13.sp)
            Text("Когда: ${formatDate(reminder.dueAt)}", fontSize = 13.sp)
            if (reminder.repeatDays > 0) {
                Text("Повтор: ${repeatDaysLabel(reminder.repeatDays)}", fontSize = 13.sp, color = MaterialTheme.colorScheme.primary)
            }
            Text(
                text = "Этап: ${reminder.status}",
                color = when (reminder.status) {
                    "Готово" -> Color(0xFF2E7D32)
                    "В процессе" -> Color(0xFFB26A00)
                    else -> MaterialTheme.colorScheme.primary
                },
                fontWeight = FontWeight.Medium
            )

            if (role == "CHILD" && reminder.assignedToUid == currentUid) when (reminder.status) {
                "Ожидает" -> Button(
                    onClick = { onStatusChange("В процессе") },
                    enabled = isReminderDue(reminder, currentTime),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Сделаю")
                }

                "В процессе" -> Button(
                    onClick = { onStatusChange("Готово") },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Готово")
                }

                else -> Text("Напоминание выполнено")
            }

            if (role == "PARENT" || reminder.assignedToUid == currentUid) {
                TextButton(
                    onClick = { showDeleteConfirmation = true },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Удалить напоминание", color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }

    if (showDeleteConfirmation) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirmation = false },
            title = { Text("Удалить напоминание?") },
            text = { Text("Оно исчезнет у всех участников семьи. Это действие нельзя отменить.") },
            confirmButton = {
                TextButton(onClick = {
                    showDeleteConfirmation = false
                    onDelete()
                }) { Text("Удалить", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirmation = false }) { Text("Отмена") }
            }
        )
    }
}

private val reminderWeekDays = listOf(
    "Пн" to 1,
    "Вт" to 2,
    "Ср" to 4,
    "Чт" to 8,
    "Пт" to 16,
    "Сб" to 32,
    "Вс" to 64
)

private fun repeatDaysLabel(mask: Int): String =
    reminderWeekDays.filter { (mask and it.second) != 0 }.joinToString(", ") { it.first }

@Composable
private fun ReminderDialog(
    role: String,
    displayName: String,
    members: List<FamilyMember>,
    onDismiss: () -> Unit,
    onSave: (String, Long, String, Int, String) -> Unit
) {
    val context = LocalContext.current
    var title by remember { mutableStateOf("") }
    var assignedTo by remember { mutableStateOf(if (role == "PARENT") "" else displayName) }
    var dueAt by remember { mutableLongStateOf(System.currentTimeMillis() + 60 * 60 * 1000L) }
    var repeatDays by remember { mutableStateOf(0) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Новое напоминание") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it.take(100) },
                    label = { Text("Что нужно сделать?") },
                    modifier = Modifier.fillMaxWidth()
                )

                if (role == "PARENT") {
                    Text("Участники: ${members.joinToString(", ") { it.displayName }}")
                    OutlinedTextField(
                        value = assignedTo,
                        onValueChange = { assignedTo = it.take(32) },
                        label = { Text("Кому (имя участника)") },
                        modifier = Modifier.fillMaxWidth()
                    )
                } else {
                    Text("Напоминание будет для тебя: $displayName")
                }

                Text("Повторять по дням недели")
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    reminderWeekDays.take(4).forEach { (label, bit) ->
                        FilterChip(
                            selected = (repeatDays and bit) != 0,
                            onClick = { repeatDays = repeatDays xor bit },
                            label = { Text(label) }
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    reminderWeekDays.drop(4).forEach { (label, bit) ->
                        FilterChip(
                            selected = (repeatDays and bit) != 0,
                            onClick = { repeatDays = repeatDays xor bit },
                            label = { Text(label) }
                        )
                    }
                }
                Text(
                    if (repeatDays == 0) "Не повторять" else "Каждую неделю: ${repeatDaysLabel(repeatDays)}",
                    fontSize = 13.sp,
                    color = Color.Gray
                )

                OutlinedButton(
                    onClick = {
                        val current = Calendar.getInstance().apply { timeInMillis = dueAt }
                        DatePickerDialog(
                            context,
                            { _, year, month, day ->
                                val selected = Calendar.getInstance().apply {
                                    timeInMillis = dueAt
                                    set(Calendar.YEAR, year)
                                    set(Calendar.MONTH, month)
                                    set(Calendar.DAY_OF_MONTH, day)
                                }
                                TimePickerDialog(
                                    context,
                                    { _, hour, minute ->
                                        selected.set(Calendar.HOUR_OF_DAY, hour)
                                        selected.set(Calendar.MINUTE, minute)
                                        selected.set(Calendar.SECOND, 0)
                                        dueAt = selected.timeInMillis
                                    },
                                    selected.get(Calendar.HOUR_OF_DAY),
                                    selected.get(Calendar.MINUTE),
                                    true
                                ).show()
                            },
                            current.get(Calendar.YEAR),
                            current.get(Calendar.MONTH),
                            current.get(Calendar.DAY_OF_MONTH)
                        ).show()
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Время: ${formatDate(dueAt)}")
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val finalAssignee = if (role == "PARENT") assignedTo.trim() else displayName
                    if (title.trim().isNotEmpty() && finalAssignee.isNotEmpty()) {
                        onSave(title.trim(), dueAt, finalAssignee, repeatDays, TimeZone.getDefault().id)
                    }
                },
                enabled = title.trim().isNotEmpty() &&
                    (role != "PARENT" || members.any { it.displayName.equals(assignedTo.trim(), ignoreCase = true) })
            ) {
                Text("Создать")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Отмена")
            }
        }
    )
}

@Composable
private fun PlaceholderScreen(title: String, message: String) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(title, fontSize = 25.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(12.dp))
        Text(message)
    }
}

@Composable
private fun FamilyPlaceholderScreen(
    role: String,
    displayName: String,
    onChangeProfile: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center
    ) {
        Text("Моя семья", fontSize = 25.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(12.dp))
        Text("Профиль: $displayName")
        Text("Роль: ${if (role == "PARENT") "Родитель" else "Ребёнок"}")
        Spacer(Modifier.height(16.dp))
        Text(
            "Создание семьи, приглашения по коду и список участников появятся после подключения Google-входа и облачной синхронизации."
        )
        Spacer(Modifier.height(20.dp))
        OutlinedButton(onClick = onChangeProfile) {
            Text("Сменить профиль")
        }
    }
}

private fun formatDate(timestamp: Long): String {
    return SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault()).format(Date(timestamp))
}

private fun isReminderDue(reminder: FamilyReminder, nowMillis: Long): Boolean {
    if (reminder.repeatDays <= 0) return reminder.dueAt <= nowMillis

    val zone = runCatching { java.time.ZoneId.of(reminder.timeZone) }
        .getOrElse { java.time.ZoneId.systemDefault() }
    val scheduled = java.time.Instant.ofEpochMilli(reminder.dueAt).atZone(zone)
    val now = java.time.Instant.ofEpochMilli(nowMillis).atZone(zone)

    // Weekday bits: Monday=1, Tuesday=2, ..., Sunday=64.
    val todayBit = 1 shl (now.dayOfWeek.value - 1)
    val todayIsSelected = (reminder.repeatDays and todayBit) != 0
    val scheduledTimeHasPassed = !now.toLocalTime().isBefore(scheduled.toLocalTime())

    return todayIsSelected && scheduledTimeHasPassed
}

data class FamilyReminder(
    val id: Long,
    val title: String,
    val dueAt: Long,
    val assignedTo: String,
    val status: String,
    val assignedToUid: String = "",
    val repeatDays: Int = 0,
    val timeZone: String = "UTC",
    val nextDueAt: Long? = null
)

class ReminderRepository(context: Context) {
    private val preferences = context.getSharedPreferences("family_reminders", Context.MODE_PRIVATE)

    fun getAll(): List<FamilyReminder> {
        val json = preferences.getString("items", "[]") ?: "[]"
        return try {
            val array = JSONArray(json)
            (0 until array.length()).mapNotNull { index ->
                val item = array.optJSONObject(index) ?: return@mapNotNull null
                FamilyReminder(
                    id = item.optLong("id"),
                    title = item.optString("title"),
                    dueAt = item.optLong("dueAt"),
                    assignedTo = item.optString("assignedTo"),
                    status = item.optString("status", "Ожидает"),
                    assignedToUid = item.optString("assignedToUid", ""),
                    repeatDays = item.optInt("repeatDays", 0),
                    timeZone = item.optString("timeZone", "UTC"),
                    nextDueAt = item.optLong("nextDueAt").takeIf { it > 0L }
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun add(title: String, dueAt: Long, assignedTo: String, assignedToUid: String = ""): FamilyReminder {
        val reminder = FamilyReminder(
            id = System.currentTimeMillis(),
            title = title,
            dueAt = dueAt,
            assignedTo = assignedTo,
            status = "Ожидает",
            assignedToUid = assignedToUid
        )
        save(getAll() + reminder)
        return reminder
    }

    fun setStatus(id: Long, status: String) {
        save(getAll().map { if (it.id == id) it.copy(status = status) else it })
    }

    fun remove(id: Long) {
        save(getAll().filterNot { it.id == id })
    }

    fun setOccurrence(id: Long, dueAt: Long, nextDueAt: Long?): FamilyReminder? {
        val updated = getAll().map {
            if (it.id == id) it.copy(dueAt = dueAt, nextDueAt = nextDueAt, status = "Ожидает") else it
        }
        save(updated)
        return updated.firstOrNull { it.id == id }
    }

    fun replaceAll(items: List<FamilyReminder>) {
        save(items)
    }

    private fun save(items: List<FamilyReminder>) {
        val array = JSONArray()
        items.forEach { reminder ->
            array.put(
                JSONObject()
                    .put("id", reminder.id)
                    .put("title", reminder.title)
                    .put("dueAt", reminder.dueAt)
                    .put("assignedTo", reminder.assignedTo)
                    .put("status", reminder.status)
                    .put("assignedToUid", reminder.assignedToUid)
                    .put("repeatDays", reminder.repeatDays)
                    .put("timeZone", reminder.timeZone)
                    .put("nextDueAt", reminder.nextDueAt ?: 0L)
            )
        }
        preferences.edit().putString("items", array.toString()).apply()
    }
}

private object ReminderScheduler {
    private const val STATE_PREFS = "family_alarm_state"

    private fun state(context: Context) =
        context.getSharedPreferences(STATE_PREFS, Context.MODE_PRIVATE)

    private fun pendingIntent(context: Context, id: Long, flags: Int): PendingIntent? {
        val intent = Intent(context, ReminderAlarmReceiver::class.java)
        return PendingIntent.getBroadcast(
            context,
            ReminderNotifications.notificationId(id),
            intent,
            flags or PendingIntent.FLAG_IMMUTABLE
        )
    }

    fun cancel(context: Context, id: Long) {
        val alarmManager = context.getSystemService(AlarmManager::class.java)
        pendingIntent(context, id, PendingIntent.FLAG_NO_CREATE)?.let {
            alarmManager.cancel(it)
            it.cancel()
        }
        state(context).edit().remove("scheduled_$id").remove("exact_$id").apply()
    }

    private fun lastFiredAt(context: Context, id: Long): Long =
        state(context).getLong("fired_$id", 0L)

    fun markDelivered(context: Context, id: Long, occurrenceAt: Long) {
        state(context).edit()
            .putLong("fired_$id", occurrenceAt)
            .remove("scheduled_$id")
            .remove("exact_$id")
            .apply()
    }

    private fun nextOccurrenceAt(afterAt: Long, repeatDays: Int, timeZone: String): Long? {
        if (repeatDays <= 0) return null
        val zone = TimeZone.getTimeZone(timeZone)
        val calendar = Calendar.getInstance(zone).apply {
            timeInMillis = afterAt
            set(Calendar.MILLISECOND, 0)
        }
        val now = System.currentTimeMillis()
        repeat(370) {
            calendar.add(Calendar.DAY_OF_MONTH, 1)
            val bit = when (calendar.get(Calendar.DAY_OF_WEEK)) {
                Calendar.MONDAY -> 1
                Calendar.TUESDAY -> 2
                Calendar.WEDNESDAY -> 4
                Calendar.THURSDAY -> 8
                Calendar.FRIDAY -> 16
                Calendar.SATURDAY -> 32
                else -> 64
            }
            val candidate = calendar.timeInMillis
            if ((repeatDays and bit) != 0 && candidate > now) return candidate
        }
        return null
    }

    /**
     * Reconciles the alarm for this reminder with the expected occurrence.
     * Android has no public API to enumerate arbitrary AlarmManager entries, so
     * we verify both the PendingIntent and our persisted target timestamp. On
     * app start and reboot, force=true re-registers the alarm regardless.
     */
    fun schedule(context: Context, reminder: FamilyReminder, force: Boolean = false) {
        val now = System.currentTimeMillis()
        val firedAt = lastFiredAt(context, reminder.id)

        val targetAt: Long? = if (reminder.repeatDays > 0) {
            val currentOccurrenceHandled =
                reminder.status == "В процессе" ||
                reminder.status == "Готово" ||
                firedAt >= reminder.dueAt

            if (currentOccurrenceHandled) {
                reminder.nextDueAt?.takeIf { it > 0L }
                    ?: nextOccurrenceAt(reminder.dueAt, reminder.repeatDays, reminder.timeZone)
            } else {
                reminder.dueAt
            }
        } else {
            if (reminder.status != "Ожидает" ||
                (reminder.dueAt <= now && firedAt >= reminder.dueAt)
            ) null else reminder.dueAt
        }

        if (targetAt == null) {
            if (reminder.repeatDays <= 0) cancel(context, reminder.id)
            return
        }

        val existing = pendingIntent(context, reminder.id, PendingIntent.FLAG_NO_CREATE)
        val recordedAt = state(context).getLong("scheduled_${reminder.id}", 0L)
        val exactAllowed = Build.VERSION.SDK_INT < 31 ||
            context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()
        val recordedExact = state(context).getBoolean("exact_${reminder.id}", false)
        val isRegisteredForTarget =
            existing != null && recordedAt == targetAt && recordedExact == exactAllowed

        if (force || !isRegisteredForTarget) {
            scheduleAt(context, reminder.id, targetAt, reminder.repeatDays, reminder.timeZone)
        }
    }

    fun scheduleNext(context: Context, id: Long, afterAt: Long, repeatDays: Int, timeZone: String): Long? {
        val nextAt = nextOccurrenceAt(afterAt, repeatDays, timeZone) ?: return null
        scheduleAt(context, id, nextAt, repeatDays, timeZone)
        return nextAt
    }

    @SuppressLint("ScheduleExactAlarm")
    fun scheduleAt(context: Context, id: Long, dueAt: Long, repeatDays: Int, timeZone: String) {
        val alarmManager = context.getSystemService(AlarmManager::class.java)
        val intent = Intent(context, ReminderAlarmReceiver::class.java)
            .putExtra("reminder_id", id)
            .putExtra("occurrence_due_at", dueAt)
            .putExtra("repeat_days", repeatDays)
            .putExtra("repeat_time_zone", timeZone)

        val operation = PendingIntent.getBroadcast(
            context,
            ReminderNotifications.notificationId(id),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val triggerAt = maxOf(dueAt, System.currentTimeMillis() + 1000L)
        try {
            val exactAllowed = Build.VERSION.SDK_INT < 31 || alarmManager.canScheduleExactAlarms()
            if (exactAllowed) {
                alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, operation)
            } else {
                // Fallback only: Android may delay an inexact alarm while the device is idle.
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, operation)
            }
            state(context).edit()
                .putLong("scheduled_$id", dueAt)
                .putBoolean("exact_$id", exactAllowed)
                .apply()
        } catch (_: SecurityException) {
            // Permission may have been revoked between the permission check and setExact.
            runCatching {
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, operation)
                state(context).edit()
                    .putLong("scheduled_$id", dueAt)
                    .putBoolean("exact_$id", false)
                    .apply()
            }
        }
    }
}

private object ReminderNotifications {
    const val CHANNEL_ID = "family_reminders"

    fun notificationId(id: Long): Int = (id % Int.MAX_VALUE).toInt().coerceAtLeast(1)

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= 26) {
            val manager = context.getSystemService(NotificationManager::class.java)
            if (manager.getNotificationChannel(CHANNEL_ID) == null) {
                val alarmSound = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                val audioAttributes = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()

                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "Семейные напоминания",
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "Сигналы о семейных напоминаниях"
                    enableVibration(true)
                    setSound(alarmSound, audioAttributes)
                }
                manager.createNotificationChannel(channel)
            }
        }
    }

    private fun actionPendingIntent(
        context: Context,
        reminderId: Long,
        action: String
    ): PendingIntent {
        val intent = Intent(context, ReminderActionReceiver::class.java)
            .setAction(action)
            .putExtra("reminder_id", reminderId)

        val requestCode = notificationId(reminderId) + if (action == "START") 100000 else 200000
        return PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun openAppPendingIntent(context: Context): PendingIntent? {
        val launchIntent = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?: return null
        return PendingIntent.getActivity(
            context,
            0,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    fun buildAlarmNotification(context: Context, reminder: FamilyReminder): Notification {
        ensureChannel(context)
        return Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle("Family · Время напоминания")
            .setContentText(reminder.title)
            .setCategory(Notification.CATEGORY_ALARM)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setAutoCancel(false)
            .setContentIntent(openAppPendingIntent(context))
                .build()
    }

    fun showProgress(context: Context, reminder: FamilyReminder) {
        ensureChannel(context)
        val notification = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle("Family · В процессе")
            .setContentText(reminder.title)
            .setCategory(Notification.CATEGORY_REMINDER)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setAutoCancel(false)
            .setContentIntent(openAppPendingIntent(context))
            .build()

        context.getSystemService(NotificationManager::class.java)
            .notify(notificationId(reminder.id), notification)
    }
}

class ReminderAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getLongExtra("reminder_id", -1L)
        if (id <= 0L) return

        val occurrenceAt = intent.getLongExtra("occurrence_due_at", 0L)
        val role = context.getSharedPreferences("family_profile", Context.MODE_PRIVATE)
            .getString("role", null)
        if (role != "CHILD") return

        val repository = ReminderRepository(context)
        var reminder = repository.getAll().firstOrNull { it.id == id } ?: return
        if (occurrenceAt > 0L) ReminderScheduler.markDelivered(context, id, occurrenceAt)
        if (reminder.repeatDays > 0) {
            val occurrenceAt = intent.getLongExtra("occurrence_due_at", reminder.dueAt)
            val nextAt = ReminderScheduler.scheduleNext(
                context, reminder.id, occurrenceAt, reminder.repeatDays, reminder.timeZone
            )
            reminder = repository.setOccurrence(id, occurrenceAt, nextAt) ?: reminder.copy(
                dueAt = occurrenceAt,
                nextDueAt = nextAt,
                status = "Ожидает"
            )
        }
        if (reminder.status != "Ожидает") return

        val serviceIntent = Intent(context, ReminderAlarmService::class.java)
            .putExtra("reminder_id", reminder.id)

        if (Build.VERSION.SDK_INT >= 26) {
            context.startForegroundService(serviceIntent)
        } else {
            context.startService(serviceIntent)
        }
    }
}

class ReminderActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getLongExtra("reminder_id", -1L)
        if (id <= 0L) return

        val role = context.getSharedPreferences("family_profile", Context.MODE_PRIVATE)
            .getString("role", null)
        if (role != "CHILD") return
        val repository = ReminderRepository(context)
        val reminder = repository.getAll().firstOrNull { it.id == id } ?: return

        when (intent.action) {
            "START" -> {
                repository.setStatus(id, "В процессе")
                ReminderAlarmService.stopSound()
                ReminderNotifications.showProgress(
                    context,
                    reminder.copy(status = "В процессе")
                )
            }

            "DONE" -> {
                repository.setStatus(id, "Готово")
                context.stopService(Intent(context, ReminderAlarmService::class.java))
                context.getSystemService(NotificationManager::class.java)
                    .cancel(ReminderNotifications.notificationId(id))
            }
        }
    }
}

class ReminderAlarmService : android.app.Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val id = intent?.getLongExtra("reminder_id", -1L) ?: -1L
        val reminder = ReminderRepository(this).getAll().firstOrNull { it.id == id }

        if (reminder == null || reminder.status != "Ожидает") {
            stopSelf()
            return START_NOT_STICKY
        }

        ReminderNotifications.ensureChannel(this)
        startForeground(
            ReminderNotifications.notificationId(id),
            ReminderNotifications.buildAlarmNotification(this, reminder)
        )

        try {
            val alarmUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            ringingTone = RingtoneManager.getRingtone(applicationContext, alarmUri)
            if (Build.VERSION.SDK_INT >= 28) {
                ringingTone?.isLooping = true
            }
            ringingTone?.play()
        } catch (_: Exception) {
            // Android sound settings may prevent playback; the notification remains available.
        }

        return START_NOT_STICKY
    }

    override fun onDestroy() {
        stopSound()
        super.onDestroy()
    }

    companion object {
        @Volatile
        private var ringingTone: Ringtone? = null

        fun stopSound() {
            try {
                ringingTone?.stop()
            } catch (_: Exception) {
                // Ignore sound shutdown errors.
            }
            ringingTone = null
        }
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in setOf(
                Intent.ACTION_BOOT_COMPLETED,
                Intent.ACTION_MY_PACKAGE_REPLACED,
                Intent.ACTION_TIME_CHANGED,
                Intent.ACTION_TIMEZONE_CHANGED,
                AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED
            )
        ) return
        val role = context.getSharedPreferences("family_profile", Context.MODE_PRIVATE)
            .getString("role", null)
        if (role != "CHILD") return

        ReminderRepository(context)
            .getAll()
            .filter { it.status == "Ожидает" || it.repeatDays > 0 }
            .forEach { reminder -> ReminderScheduler.schedule(context, reminder, force = true) }
    }
}
