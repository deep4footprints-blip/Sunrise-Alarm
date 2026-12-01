package com.deep.sunrisealarm

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationManager
import android.app.TimePickerDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.delay
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter

private val Accent = Color(0xFFFF9F43)
private val Good = Color(0xFF4CAF50)
private val Bad = Color(0xFFE5534B)
private val Muted = Color(0xFF8A8A8A)
private val CardBg = Color(0xFF141414)

class MainActivity : ComponentActivity() {
    private var tick by mutableStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Notifs.ensureChannels(this)
        Scheduler.scheduleAll(this)
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Accent, onPrimary = Color.Black,
                    background = Color.Black, surface = CardBg
                )
            ) { Home(tick) { refresh() } }
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
        // If an alarm is in progress, go straight to it.
        if (AlarmService.state.value.active) {
            startActivity(Intent(this, AlarmActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    private fun refresh() {
        Scheduler.scheduleAll(this)
        tick++
    }
}

private val hm = DateTimeFormatter.ofPattern("h:mm a")
private fun isLateNight() = LocalTime.now().let { it.hour >= 22 || it.hour < 5 }

@Composable
private fun Home(tick: Int, refresh: () -> Unit) {
    val c = androidx.compose.ui.platform.LocalContext.current
    // read everything fresh on each tick
    val ring = remember(tick) { Scheduler.nextRingTime(c) }
    val bed = remember(tick) { Scheduler.bedtimeFor(c, ring) }
    val window = remember(tick) { Store.sleepWindowFor(c, ring.toLocalDate()) }
    val enabled = remember(tick) { Store.enabled(c) }

    var guardAction by remember { mutableStateOf<(() -> Unit)?>(null) }

    fun pickWake() {
        TimePickerDialog(c, { _, h, m ->
            Store.setWake(c, h, m)
            refresh()
        }, Store.wakeHour(c), Store.wakeMinute(c), false).show()
    }

    fun guarded(action: () -> Unit) {
        if (isLateNight()) guardAction = action else action()
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .verticalScroll(rememberScrollState())
            .padding(20.dp)
    ) {
        Text("Sunrise", color = Accent, fontSize = 28.sp, fontWeight = FontWeight.Bold)
        Text("One alarm. You walk to stop it.", color = Muted)
        Spacer(Modifier.height(20.dp))

        // ---- wake time ----
        Section {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("WAKE TIME · EVERY DAY", color = Muted, fontSize = 12.sp)
                    Text(
                        ring.toLocalTime().format(hm),
                        color = if (enabled) Color.White else Muted,
                        fontSize = 48.sp, fontWeight = FontWeight.Light
                    )
                    Text(
                        if (enabled) "Sunrise from ${ring.minusMinutes(10).toLocalTime().format(hm)} · ${dayLabel(ring.toLocalDate())}"
                        else "Alarm is OFF",
                        color = Muted, fontSize = 13.sp
                    )
                }
                Switch(checked = enabled, onCheckedChange = { v ->
                    val apply = { Store.setEnabled(c, v); refresh() }
                    if (!v) guarded(apply) else apply()
                })
            }
            val armed = remember(tick) { Scheduler.armedStatus(c) }
            val warnings = remember(tick) { Health.warnings(c).filterNot { it.startsWith("Alarm is NOT armed") } }
            Spacer(Modifier.height(8.dp))
            Text(
                (if (armed.first) "● " else "✗ ") + armed.second,
                color = if (armed.first) Good else Bad, fontSize = 13.sp
            )
            warnings.forEach { Text("⚠ $it", color = Accent, fontSize = 13.sp) }
            Spacer(Modifier.height(12.dp))
            OutlinedButton(onClick = { guarded { pickWake() } }) { Text("Change wake time") }
        }

        // ---- bedtime ----
        Section {
            Text("TONIGHT", color = Muted, fontSize = 12.sp)
            Text("Bed by ${bed.toLocalTime().format(hm)}", color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.SemiBold)
            Text(
                "Wind-down reminder at ${bed.minusMinutes(30).toLocalTime().format(hm)}. " +
                    "Sleep window ${hours(window)} → target ${hours(Store.TARGET_WINDOW_MIN)}, " +
                    "15 min earlier every 3 days.",
                color = Muted, fontSize = 13.sp
            )
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = {
                    Logs.logBedtime(c, System.currentTimeMillis())
                    Notifs.cancel(c, Notifs.ID_BED)
                    refresh()
                }) { Text("Going to bed now") }
                OutlinedButton(onClick = {
                    TimePickerDialog(c, { _, h, m ->
                        val wakeMin = Store.wakeHour(c) * 60 + Store.wakeMinute(c)
                        var w = wakeMin - (h * 60 + m)
                        if (w <= 0) w += 24 * 60
                        Store.setPlan(c, w.coerceIn(180, Store.TARGET_WINDOW_MIN), ring.toLocalDate())
                        refresh()
                    }, 1, 0, false).show()
                }) { Text("Set current bedtime") }
            }
        }

        // ---- 14-day log ----
        Section { History(tick) }

        // ---- mission settings ----
        Section { MissionSettings(refresh) }

        // ---- setup checklist ----
        Section { Checklist(tick, refresh) }

        // ---- test ----
        Section {
            Text("TEST", color = Muted, fontSize = 12.sp)
            Text(
                "Runs the full flow without logging or SMS: 30-second sunrise → ring → walk → check 30 seconds later.",
                color = Muted, fontSize = 13.sp
            )
            Spacer(Modifier.height(10.dp))
            Button(onClick = {
                AlarmService.start(c, AlarmService.MODE_SUNRISE, System.currentTimeMillis() + 30_000L, test = true)
            }) { Text("Test alarm now") }
        }
        Spacer(Modifier.height(40.dp))
    }

    guardAction?.let { action ->
        LateNightGuard(onConfirm = { guardAction = null; action() }, onCancel = { guardAction = null })
    }
}

@Composable
private fun LateNightGuard(onConfirm: () -> Unit, onCancel: () -> Unit) {
    var left by remember { mutableStateOf(10) }
    LaunchedEffect(Unit) {
        while (left > 0) {
            delay(1000)
            left--
        }
    }
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text("It's after 10 PM") },
        text = {
            Text(
                "Late-night edits are usually tomorrow-you negotiating for more sleep. " +
                    "The wake time you set when you were thinking clearly is the one that counts."
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm, enabled = left == 0) {
                Text(if (left > 0) "Change anyway ($left)" else "Change anyway")
            }
        },
        dismissButton = { Button(onClick = onCancel) { Text("Keep it") } }
    )
}

@Composable
private fun Section(content: @Composable () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = CardBg),
        modifier = Modifier.fillMaxWidth().padding(bottom = 14.dp)
    ) {
        Column(Modifier.padding(16.dp)) { content() }
    }
}

private fun hours(min: Int) = "${min / 60}h${if (min % 60 != 0) " ${min % 60}m" else ""}"

private fun dayLabel(d: LocalDate) = when (d) {
    LocalDate.now() -> "today"
    LocalDate.now().plusDays(1) -> "tomorrow"
    else -> d.toString()
}

@Composable
private fun History(tick: Int) {
    val c = androidx.compose.ui.platform.LocalContext.current
    val logs = remember(tick) { Logs.all(c) }
    val days = remember(tick) { (13 downTo 0).map { LocalDate.now().minusDays(it.toLong()) } }
    val entries = days.map { logs[it.toString()] }
    val tracked = entries.filterNotNull().filter { it.ring > 0 }
    val wins = tracked.count { it.success }
    val sleeps = entries.mapNotNull { it?.sleepHours }
    val avgSleep = if (sleeps.isEmpty()) null else sleeps.average()

    Text("LAST 14 DAYS", color = Muted, fontSize = 12.sp)
    Text(
        if (tracked.isEmpty()) "No mornings logged yet" else "On time $wins / ${tracked.size} mornings",
        color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.SemiBold
    )
    Text(
        "Avg sleep ${avgSleep?.let { "%.1f h".format(it) } ?: "—"} · dashed line = 7.5 h",
        color = Muted, fontSize = 13.sp
    )
    Spacer(Modifier.height(12.dp))
    val maxH = 10.0
    Canvas(Modifier.fillMaxWidth().height(140.dp)) {
        val slot = size.width / 14f
        val barW = slot * 0.6f
        val target = (7.5 / maxH).toFloat()
        entries.forEachIndexed { i, e ->
            val color = when {
                e == null || e.ring == 0L -> Color(0xFF2A2A2A)
                e.success -> Good
                else -> Bad
            }
            val h = e?.sleepHours?.coerceAtMost(maxH) ?: (if (e != null && e.ring > 0) 0.6 else 0.3)
            val barH = (h / maxH).toFloat() * size.height
            drawRect(
                color = color,
                topLeft = Offset(i * slot + (slot - barW) / 2, size.height - barH),
                size = Size(barW, barH)
            )
        }
        val y = size.height * (1 - target)
        drawLine(
            color = Color(0x99FFFFFF), start = Offset(0f, y), end = Offset(size.width, y),
            strokeWidth = 2f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f))
        )
    }
    Row(Modifier.fillMaxWidth()) {
        days.forEach { d ->
            Text(
                "${d.dayOfMonth}", color = Muted, fontSize = 10.sp,
                textAlign = TextAlign.Center, modifier = Modifier.weight(1f)
            )
        }
    }
    Spacer(Modifier.height(6.dp))
    Row {
        Legend(Good, "on time + check passed")
        Spacer(Modifier.width(12.dp))
        Legend(Bad, "late / check failed")
    }
    Text("Bar height = hours from \"Going to bed\" to getting up.", color = Muted, fontSize = 11.sp)
}

@Composable
private fun Legend(color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Canvas(Modifier.width(10.dp).height(10.dp)) { drawRect(color) }
        Spacer(Modifier.width(4.dp))
        Text(label, color = Muted, fontSize = 11.sp)
    }
}

@Composable
private fun MissionSettings(refresh: () -> Unit) {
    val c = androidx.compose.ui.platform.LocalContext.current
    var steps by remember { mutableStateOf(Store.stepsRequired(c)) }
    var checkSteps by remember { mutableStateOf(Store.checkSteps(c)) }
    var number by remember { mutableStateOf(Store.contactNumber(c)) }
    var msg by remember { mutableStateOf(Store.contactMessage(c)) }
    var saved by remember { mutableStateOf(false) }

    Text("MISSION", color = Muted, fontSize = 12.sp)
    Stepper("Steps to switch off the alarm", steps, 50, 300, 25) { steps = it; Store.setStepsRequired(c, it) }
    Stepper("Steps for the 10-min check", checkSteps, 15, 100, 5) { checkSteps = it; Store.setCheckSteps(c, it) }
    Text(
        "Fallback: 60 seconds of mental maths (wrong answer = +10 s). Offered only if steps can't be counted, or nothing registers for 2 minutes.",
        color = Muted, fontSize = 12.sp
    )
    Spacer(Modifier.height(14.dp))
    Text("IF YOU FAIL THE CHECK, SMS TO", color = Muted, fontSize = 12.sp)
    OutlinedTextField(
        value = number, onValueChange = { number = it; saved = false },
        label = { Text("Phone number (e.g. wife)") },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
        singleLine = true, modifier = Modifier.fillMaxWidth()
    )
    Spacer(Modifier.height(8.dp))
    OutlinedTextField(
        value = msg, onValueChange = { msg = it; saved = false },
        label = { Text("Message") }, modifier = Modifier.fillMaxWidth()
    )
    Spacer(Modifier.height(8.dp))
    Button(onClick = { Store.setContact(c, number, msg); saved = true; refresh() }) {
        Text(if (saved) "Saved" else "Save contact")
    }
}

@Composable
private fun Stepper(label: String, value: Int, min: Int, max: Int, step: Int, onChange: (Int) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Text(label, color = Color.White, modifier = Modifier.weight(1f))
        OutlinedButton(onClick = { onChange((value - step).coerceAtLeast(min)) }) { Text("−") }
        Text("$value", color = Color.White, fontSize = 18.sp, modifier = Modifier.padding(horizontal = 10.dp))
        OutlinedButton(onClick = { onChange((value + step).coerceAtMost(max)) }) { Text("+") }
    }
}

// ---------------- setup checklist ----------------

private data class Check(val label: String, val ok: Boolean, val why: String, val fix: () -> Unit)

@Composable
private fun Checklist(tick: Int, refresh: () -> Unit) {
    val c = androidx.compose.ui.platform.LocalContext.current
    val pkg = Uri.parse("package:${c.packageName}")
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { refresh() }

    fun granted(p: String) = ContextCompat.checkSelfPermission(c, p) == PackageManager.PERMISSION_GRANTED
    fun open(i: Intent) = try { c.startActivity(i) } catch (_: Exception) {
        c.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg))
    }

    val checks = remember(tick) {
        val list = mutableListOf<Check>()
        if (Build.VERSION.SDK_INT >= 33) list += Check(
            "Notifications", granted(Manifest.permission.POST_NOTIFICATIONS),
            "Needed to show the alarm and bedtime reminders"
        ) { permLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }

        if (Build.VERSION.SDK_INT >= 31) {
            val am = c.getSystemService(AlarmManager::class.java)
            list += Check("Exact alarms", am.canScheduleExactAlarms(), "Rings at the exact minute") {
                open(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, pkg))
            }
        }
        if (Build.VERSION.SDK_INT >= 34) {
            val nm = c.getSystemService(NotificationManager::class.java)
            list += Check("Full-screen alarm", nm.canUseFullScreenIntent(), "Takes over the lock screen") {
                open(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, pkg))
            }
        }
        val sm = c.getSystemService(SensorManager::class.java)
        val hasStep = sm?.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR) != null
        if (Build.VERSION.SDK_INT >= 29) list += Check(
            "Step counting",
            hasStep && granted(Manifest.permission.ACTIVITY_RECOGNITION),
            if (hasStep) "Counts your walking steps" else "No step sensor on this phone; maths fallback will be used"
        ) { permLauncher.launch(Manifest.permission.ACTIVITY_RECOGNITION) }

        list += Check("Send SMS", granted(Manifest.permission.SEND_SMS), "Messages your contact if you fail the check") {
            permLauncher.launch(Manifest.permission.SEND_SMS)
        }
        val nm2 = c.getSystemService(NotificationManager::class.java)
        list += Check(
            "Ring through Do Not Disturb", nm2.isNotificationPolicyAccessGranted,
            "Lets the alarm override total-silence mode"
        ) { open(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)) }

        if (Health.needsOemStep()) list += Check(
            "${Build.MANUFACTURER} autostart & lock screen", Store.oemDone(c),
            "Allow Autostart, 'Show on lock screen' and 'Display pop-up windows while running in background', then lock Sunrise in Recents. Tap Fix, then come back."
        ) {
            if (!Health.openOemAutostart(c)) open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg))
            Store.setOemDone(c, true) // can't be read back from the system; marked done once visited
        }

        val pm = c.getSystemService(PowerManager::class.java)
        list += Check(
            "Battery: unrestricted", pm.isIgnoringBatteryOptimizations(c.packageName),
            "Stops the phone from killing the alarm overnight"
        ) {
            open(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, pkg))
        }
        list
    }

    val missing = checks.count { !it.ok }
    Text("SETUP", color = Muted, fontSize = 12.sp)
    Text(
        if (missing == 0) "All set" else "$missing thing${if (missing > 1) "s" else ""} to fix",
        color = if (missing == 0) Good else Accent, fontSize = 18.sp, fontWeight = FontWeight.SemiBold
    )
    checks.forEach { ch ->
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
            Column(Modifier.weight(1f)) {
                Text((if (ch.ok) "✓ " else "✗ ") + ch.label, color = if (ch.ok) Good else Color.White)
                Text(ch.why, color = Muted, fontSize = 12.sp)
            }
            if (!ch.ok) {
                Button(
                    onClick = ch.fix,
                    colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Color.Black)
                ) { Text("Fix") }
            }
        }
    }
    Spacer(Modifier.height(6.dp))
    Text(
        "Android can't ring if the phone is switched off or the app is force-stopped. Keep the phone charging, and don't swipe Sunrise away on Xiaomi/Oppo/Vivo.",
        color = Muted, fontSize = 12.sp
    )
}
