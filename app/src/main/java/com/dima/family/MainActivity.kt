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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject
import android.media.AudioManager
import android.os.IBinder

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

private val familyColors = lightColorScheme(
    primary = Color(0xFF355C7D),
    secondary = Color(0xFF5B8E7D),
    background = Color(0xFFF4F6FA),
    surface = Color(0xFFFFFFFF)
)

@Composable
private fun FamilyApp() {
    val context = LocalContext.current
    val preferences = remember {
        context.getSharedPreferences("family_profile", Context.MODE_PRIVATE)
    }

    var role by remember { mutableStateOf(preferences.getString("role", null)) }
    var displayName by remember { mutableStateOf(preferences.getString("display_name", "") ?: "") }

    MaterialTheme(colorScheme = familyColors) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background
        ) {
            when {
                role == null -> RoleScreen(
                    onRoleSelected = { selectedRole ->
                        preferences.edit().putString("role", selectedRole).apply()
                        role = selectedRole
                    }
                )

                displayName.isBlank() -> NameScreen(
                    role = role ?: "CHILD",
                    onContinue = { enteredName ->
                        preferences.edit().putString("display_name", enteredName).apply()
                        displayName = enteredName
                    }
                )

                else -> HomeScreen(
                    role = role ?: "CHILD",
                    displayName = displayName,
                    onChangeProfile = {
                        preferences.edit().remove("role").remove("display_name").apply()
                        role = null
                        displayName = ""
                    }
                )
            }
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
    role: String,
    displayName: String,
    onChangeProfile: () -> Unit
) {
    val context = LocalContext.current
    val repository = remember { ReminderRepository(context) }
    var reminders by remember { mutableStateOf(repository.getAll()) }
    var selectedTab by remember { mutableStateOf(0) }
    var showAddDialog by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        while (true) {
            kotlinx.coroutines.delay(1500)
            reminders = repository.getAll()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Family")
                        Text(
                            text = if (role == "PARENT") "Родитель · $displayName" else "Ребёнок · $displayName",
                            fontSize = 12.sp,
                            color = Color.Gray
                        )
                    }
                }
            )
        },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    icon = { Text("✓") },
                    label = { Text("Задачи") }
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    icon = { Text("✉") },
                    label = { Text("Чат") }
                )
                NavigationBarItem(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    icon = { Text("⌂") },
                    label = { Text("Семья") }
                )
            }
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            when (selectedTab) {
                0 -> ReminderListScreen(
                    reminders = reminders,
                    role = role,
                    onAdd = { showAddDialog = true },
                    onStatusChange = { reminder, status ->
                        repository.setStatus(reminder.id, status)
                        reminders = repository.getAll()
                        if (status == "В процессе") {
                            ReminderNotifications.showProgress(context, reminder.copy(status = status))
                        } else if (status == "Готово") {
                            context.getSystemService(NotificationManager::class.java)
                                .cancel(ReminderNotifications.notificationId(reminder.id))
                            context.stopService(Intent(context, ReminderAlarmService::class.java))
                        }
                    },
                    onOpenAlarmSettings = {
                        if (Build.VERSION.SDK_INT >= 31) {
                            val intent = Intent(
                                Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                                android.net.Uri.parse("package:${context.packageName}")
                            )
                            context.startActivity(intent)
                        }
                    }
                )

                1 -> PlaceholderScreen(
                    title = "Семейный чат",
                    message = "Здесь будут сообщения между родителями и ребёнком. Для переписки между разными телефонами нужно подключить семейную синхронизацию."
                )

                else -> FamilyPlaceholderScreen(
                    role = role,
                    displayName = displayName,
                    onChangeProfile = onChangeProfile
                )
            }
        }
    }

    if (showAddDialog) {
        ReminderDialog(
            role = role,
            displayName = displayName,
            onDismiss = { showAddDialog = false },
            onSave = { title, dueAt, assignedTo ->
                val reminder = repository.add(title, dueAt, assignedTo)
                ReminderScheduler.schedule(context, reminder)
                reminders = repository.getAll()
                showAddDialog = false
            }
        )
    }
}

@Composable
private fun ReminderListScreen(
    reminders: List<FamilyReminder>,
    role: String,
    onAdd: () -> Unit,
    onStatusChange: (FamilyReminder, String) -> Unit,
    onOpenAlarmSettings: () -> Unit
) {
    val context = LocalContext.current
    val needsExactAlarmAccess = remember {
        Build.VERSION.SDK_INT >= 31 &&
            !(context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms())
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
                Text("Локальный режим", fontWeight = FontWeight.Bold)
                Text(
                    "Напоминания сохраняются на этом телефоне и могут срабатывать без интернета. На другие устройства они пока не передаются.",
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
                        onStatusChange = { status -> onStatusChange(reminder, status) }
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
    onStatusChange: (String) -> Unit
) {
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
            Text(
                text = "Этап: ${reminder.status}",
                color = when (reminder.status) {
                    "Готово" -> Color(0xFF2E7D32)
                    "В процессе" -> Color(0xFFB26A00)
                    else -> MaterialTheme.colorScheme.primary
                },
                fontWeight = FontWeight.Medium
            )

            when (reminder.status) {
                "Ожидает" -> Button(
                    onClick = { onStatusChange("В процессе") },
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
        }
    }
}

@Composable
private fun ReminderDialog(
    role: String,
    displayName: String,
    onDismiss: () -> Unit,
    onSave: (String, Long, String) -> Unit
) {
    val context = LocalContext.current
    var title by remember { mutableStateOf("") }
    var assignedTo by remember { mutableStateOf(if (role == "PARENT") "" else displayName) }
    var dueAt by remember { mutableLongStateOf(System.currentTimeMillis() + 60 * 60 * 1000L) }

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
                    OutlinedTextField(
                        value = assignedTo,
                        onValueChange = { assignedTo = it.take(32) },
                        label = { Text("Кому (имя ребёнка)") },
                        modifier = Modifier.fillMaxWidth()
                    )
                } else {
                    Text("Напоминание будет для тебя: $displayName")
                }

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
                        onSave(title.trim(), dueAt, finalAssignee)
                    }
                },
                enabled = title.trim().isNotEmpty() &&
                    (role != "PARENT" || assignedTo.trim().isNotEmpty())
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

data class FamilyReminder(
    val id: Long,
    val title: String,
    val dueAt: Long,
    val assignedTo: String,
    val status: String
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
                    status = item.optString("status", "Ожидает")
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun add(title: String, dueAt: Long, assignedTo: String): FamilyReminder {
        val reminder = FamilyReminder(
            id = System.currentTimeMillis(),
            title = title,
            dueAt = dueAt,
            assignedTo = assignedTo,
            status = "Ожидает"
        )
        save(getAll() + reminder)
        return reminder
    }

    fun setStatus(id: Long, status: String) {
        save(getAll().map { if (it.id == id) it.copy(status = status) else it })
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
            )
        }
        preferences.edit().putString("items", array.toString()).apply()
    }
}

private object ReminderScheduler {
    @SuppressLint("ScheduleExactAlarm")
    fun schedule(context: Context, reminder: FamilyReminder) {
        val alarmManager = context.getSystemService(AlarmManager::class.java)
        val intent = Intent(context, ReminderAlarmReceiver::class.java)
            .putExtra("reminder_id", reminder.id)

        val pendingIntent = PendingIntent.getBroadcast(
            context,
            ReminderNotifications.notificationId(reminder.id),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val triggerAt = maxOf(reminder.dueAt, System.currentTimeMillis() + 1000L)

        if (Build.VERSION.SDK_INT < 31 || alarmManager.canScheduleExactAlarms()) {
            alarmManager.setExactAndAllowWhileIdle(
                AlarmManager.RTC_WAKEUP,
                triggerAt,
                pendingIntent
            )
        } else {
            alarmManager.setAndAllowWhileIdle(
                AlarmManager.RTC_WAKEUP,
                triggerAt,
                pendingIntent
            )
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
            .addAction(
                0,
                "Сделаю",
                actionPendingIntent(context, reminder.id, "START")
            )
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
            .addAction(
                0,
                "Готово",
                actionPendingIntent(context, reminder.id, "DONE")
            )
            .build()

        context.getSystemService(NotificationManager::class.java)
            .notify(notificationId(reminder.id), notification)
    }
}

class ReminderAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getLongExtra("reminder_id", -1L)
        if (id <= 0L) return

        val reminder = ReminderRepository(context).getAll().firstOrNull { it.id == id } ?: return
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
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return

        ReminderRepository(context)
            .getAll()
            .filter { it.status == "Ожидает" }
            .forEach { reminder ->
                ReminderScheduler.schedule(context, reminder)
            }
    }
}
