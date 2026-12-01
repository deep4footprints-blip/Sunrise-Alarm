package com.deep.sunrisealarm

import android.Manifest
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.random.Random

class AlarmActivity : ComponentActivity(), SensorEventListener {

    // Steps = max(own real-time accelerometer detection, Android's batched step sensor).
    private var accelSteps by mutableStateOf(0)
    private var detectorSteps by mutableStateOf(0)
    private val stepEvents: Int get() = maxOf(accelSteps, detectorSteps)
    private val counter = StepCounter { accelSteps = it }
    private var sensorManager: SensorManager? = null
    private var stepSensor: Sensor? = null
    private var accel: Sensor? = null
    private var torchId: String? = null
    private var torchOn = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            )
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onBackPressedDispatcher.addCallback(this) { /* no escape */ }

        sensorManager = getSystemService(SensorManager::class.java)
        stepSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR)
        accel = sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        accel?.let { sensorManager?.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
        if (detectorPermitted()) {
            stepSensor?.let { sensorManager?.registerListener(this, it, SensorManager.SENSOR_DELAY_FASTEST, 0) }
        }

        torchId = try {
            val cm = getSystemService(CameraManager::class.java)
            cm.cameraIdList.firstOrNull { id ->
                cm.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            }
        } catch (_: Exception) { null }

        setContent { AlarmScreen() }
    }

    override fun onDestroy() {
        sensorManager?.unregisterListener(this)
        setTorch(false)
        super.onDestroy()
    }

    override fun onSensorChanged(event: SensorEvent) {
        when (event.sensor.type) {
            Sensor.TYPE_ACCELEROMETER ->
                counter.onSample(event.values[0], event.values[1], event.values[2], event.timestamp / 1_000_000L)
            Sensor.TYPE_STEP_DETECTOR -> detectorSteps += 1
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    private fun detectorPermitted(): Boolean = stepSensor != null && (Build.VERSION.SDK_INT < 29 ||
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACTIVITY_RECOGNITION) == PackageManager.PERMISSION_GRANTED)

    /** Accelerometer needs no permission and exists on every phone. */
    private fun stepsAvailable(): Boolean = accel != null || detectorPermitted()

    private fun setBrightness(b: Float) {
        val lp = window.attributes
        lp.screenBrightness = b.coerceIn(0.01f, 1f)
        window.attributes = lp
    }

    private fun setTorch(on: Boolean) {
        val id = torchId ?: return
        if (torchOn == on) return
        try {
            getSystemService(CameraManager::class.java).setTorchMode(id, on)
            torchOn = on
        } catch (_: Exception) {
        }
    }

    @Composable
    private fun AlarmScreen() {
        val s by AlarmService.state.collectAsState()
        var now by remember { mutableStateOf(System.currentTimeMillis()) }
        LaunchedEffect(Unit) {
            while (true) {
                now = System.currentTimeMillis()
                delay(250)
            }
        }
        LaunchedEffect(s.active) {
            if (!s.active) {
                delay(300)
                if (!AlarmService.state.value.active) finish()
            }
        }

        // ---- light ----
        val sunriseProgress = when (s.mode) {
            AlarmService.MODE_SUNRISE -> {
                val span = (s.ringAt - s.sunriseStart).coerceAtLeast(1L)
                ((now - s.sunriseStart).toFloat() / span).coerceIn(0f, 1f)
            }
            else -> 1f
        }
        LaunchedEffect(sunriseProgress, s.mode) {
            setBrightness(if (s.mode == AlarmService.MODE_SUNRISE) 0.02f + 0.98f * sunriseProgress else 1f)
            setTorch(s.mode == AlarmService.MODE_RING)
        }
        val night = Color(0xFF0B1026)
        val dawn = Color(0xFFFF7A3D)
        val day = Color(0xFFFFE6B0)
        val top = if (sunriseProgress < 0.5f) lerp(night, dawn, sunriseProgress * 2) else lerp(dawn, day, (sunriseProgress - 0.5f) * 2)
        val bottom = lerp(night, dawn, sunriseProgress)
        val textColor = if (sunriseProgress > 0.7f) Color(0xFF1A1206) else Color.White

        // ---- mission ----
        // The mission restarts whenever the phase changes (ring, check, re-ring after a failed check).
        val missionKey = "${s.mode}-${s.escalated}"
        var missionStarted by remember(missionKey) { mutableStateOf(s.mode != AlarmService.MODE_SUNRISE) }
        var missionStartAt by remember(missionKey) { mutableStateOf(System.currentTimeMillis()) }
        var baseSteps by remember(missionKey) { mutableStateOf(stepEvents) }
        var useMath by remember(missionKey) { mutableStateOf(false) }
        var dismissed by remember(missionKey) { mutableStateOf(false) }

        val required = if (s.mode == AlarmService.MODE_CHECK && !s.escalated)
            Store.checkSteps(this) else Store.stepsRequired(this)
        val walked = if (missionStarted) (stepEvents - baseSteps).coerceAtLeast(0) else 0
        val canSteps = stepsAvailable()
        // Math only if steps can't be counted, or nothing has registered for 2 minutes.
        val mathAllowed = !canSteps || (missionStarted && walked == 0 && now - missionStartAt > 120_000L)

        fun done(method: String) {
            if (dismissed) return
            dismissed = true
            setTorch(false)
            AlarmService.dismiss(this, method)
        }

        LaunchedEffect(walked, required, missionStarted) {
            if (missionStarted && canSteps && walked >= required) done("steps")
        }

        val timeFmt = remember { DateTimeFormatter.ofPattern("h:mm") }
        val ringFmt = remember { DateTimeFormatter.ofPattern("h:mm a") }
        fun fmt(ms: Long, f: DateTimeFormatter) = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).format(f)

        Box(
            Modifier
                .fillMaxSize()
                .background(Brush.verticalGradient(listOf(top, bottom)))
                .padding(24.dp)
        ) {
            Column(
                Modifier.fillMaxSize(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Text(fmt(now, timeFmt), color = textColor, fontSize = 84.sp, fontWeight = FontWeight.Light)
                Spacer(Modifier.height(8.dp))

                val (title, sub) = when {
                    s.mode == AlarmService.MODE_SUNRISE ->
                        "Sunrise" to "Alarm at ${fmt(s.ringAt, ringFmt)}. Already awake? Start walking now."
                    s.mode == AlarmService.MODE_CHECK && !s.escalated -> {
                        val left = ((s.checkDeadline - now) / 1000).coerceAtLeast(0)
                        "Still up?" to "Walk $required steps within ${left / 60}:${"%02d".format(left % 60)} or the alarm comes back and your contact gets a message."
                    }
                    s.escalated -> "You missed the check" to "Walk $required steps to switch it off."
                    else -> "Get up." to "Walk $required steps. Out of the bedroom."
                }
                Text(title, color = textColor, fontSize = 34.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(8.dp))
                Text(sub, color = textColor.copy(alpha = 0.85f), fontSize = 16.sp, textAlign = TextAlign.Center)
                if (s.test) {
                    Text("TEST MODE", color = textColor.copy(alpha = 0.6f), fontSize = 12.sp)
                }
                Spacer(Modifier.height(32.dp))

                when {
                    !missionStarted -> {
                        Button(
                            onClick = {
                                missionStarted = true
                                missionStartAt = System.currentTimeMillis()
                                baseSteps = stepEvents
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFF9F43), contentColor = Color.Black)
                        ) { Text("I'm up. Start walking", fontSize = 18.sp) }
                    }
                    useMath || !canSteps -> MathMission(textColor) { done("math") }
                    else -> {
                        Box(contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(
                                progress = { (walked.toFloat() / required).coerceIn(0f, 1f) },
                                modifier = Modifier.size(200.dp),
                                color = Color(0xFFFF9F43),
                                trackColor = textColor.copy(alpha = 0.15f),
                                strokeWidth = 12.dp
                            )
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text("$walked", color = textColor, fontSize = 56.sp, fontWeight = FontWeight.Bold)
                                Text("of $required steps", color = textColor.copy(alpha = 0.8f))
                            }
                        }
                        if (mathAllowed) {
                            Spacer(Modifier.height(16.dp))
                            TextButton(onClick = { useMath = true }) {
                                Text("Steps not counting? 1-minute maths instead", color = textColor)
                            }
                        }
                    }
                }
            }
        }
    }

    private data class Problem(val text: String, val answer: Int)

    private fun newProblem(): Problem = when (Random.nextInt(3)) {
        0 -> { val a = Random.nextInt(23, 90); val b = Random.nextInt(12, 80); Problem("$a + $b", a + b) }
        1 -> { val a = Random.nextInt(50, 100); val b = Random.nextInt(11, a - 4); Problem("$a − $b", a - b) }
        else -> { val a = Random.nextInt(6, 20); val b = Random.nextInt(3, 10); Problem("$a × $b", a * b) }
    }

    /** 60 seconds of active solving; every wrong answer adds 10 seconds. */
    @Composable
    private fun MathMission(textColor: Color, onDone: () -> Unit) {
        var remainingMs by remember { mutableStateOf(60_000L) }
        var problem by remember { mutableStateOf(newProblem()) }
        var input by remember { mutableStateOf("") }
        var solved by remember { mutableStateOf(0) }
        var flash by remember { mutableStateOf("") }

        LaunchedEffect(Unit) {
            while (remainingMs > 0) {
                delay(100)
                remainingMs -= 100
            }
            onDone()
        }

        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
            LinearProgressIndicator(
                progress = { (1f - remainingMs / 60_000f).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().height(8.dp),
                color = Color(0xFFFF9F43),
                trackColor = textColor.copy(alpha = 0.15f)
            )
            Spacer(Modifier.height(6.dp))
            Text("${(remainingMs / 1000).coerceAtLeast(0)}s left · solved $solved $flash", color = textColor.copy(alpha = 0.8f))
            Spacer(Modifier.height(12.dp))
            Text("${problem.text} = ${input.ifEmpty { "?" }}", color = textColor, fontSize = 40.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(16.dp))
            val rows = listOf(listOf("1", "2", "3"), listOf("4", "5", "6"), listOf("7", "8", "9"), listOf("⌫", "0", "✓"))
            rows.forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    row.forEach { k ->
                        Button(
                            onClick = {
                                when (k) {
                                    "⌫" -> input = input.dropLast(1)
                                    "✓" -> {
                                        if (input.toIntOrNull() == problem.answer) {
                                            solved += 1
                                            flash = ""
                                        } else {
                                            remainingMs += 10_000L
                                            flash = "· wrong, +10s"
                                        }
                                        input = ""
                                        problem = newProblem()
                                    }
                                    else -> if (input.length < 4) input += k
                                }
                            },
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier.size(width = 88.dp, height = 60.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color.Black.copy(alpha = 0.35f), contentColor = Color.White
                            )
                        ) { Text(k, fontSize = 24.sp) }
                    }
                }
                Spacer(Modifier.height(10.dp))
            }
        }
    }
}
