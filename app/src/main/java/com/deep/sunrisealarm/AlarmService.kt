package com.deep.sunrisealarm

import android.Manifest
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.ToneGenerator
import android.net.Uri
import android.app.NotificationManager
import android.media.RingtoneManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.telephony.SmsManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import java.time.LocalDate

data class AlarmState(
    val active: Boolean = false,
    val mode: Int = 0,
    val sunriseStart: Long = 0L,
    val ringAt: Long = 0L,
    val checkDeadline: Long = 0L,
    val escalated: Boolean = false,
    val test: Boolean = false
)

/**
 * Foreground service that owns the alarm: sunrise phase, ringing, the 10-minute check
 * and escalation (re-ring + SMS). Only a completed mission stops it.
 */
class AlarmService : Service() {

    companion object {
        const val MODE_SUNRISE = 1
        const val MODE_RING = 2
        const val MODE_CHECK = 3
        const val MODE_ESCALATE = 4
        const val ACTION_DISMISS = "com.deep.sunrisealarm.DISMISS"

        const val CHECK_DELAY_MS = 10 * 60_000L
        const val CHECK_WINDOW_MS = 3 * 60_000L
        const val TEST_CHECK_DELAY_MS = 30_000L

        val state = MutableStateFlow(AlarmState())

        fun start(c: Context, mode: Int, ringAt: Long, test: Boolean = false) {
            val i = Intent(c, AlarmService::class.java)
                .putExtra("mode", mode).putExtra("ringAt", ringAt).putExtra("test", test)
            try {
                ContextCompat.startForegroundService(c, i)
            } catch (_: Exception) {
                // Start refused (rare background restriction); the 3-minute backup alarm retries.
            }
        }

        fun dismiss(c: Context, method: String) {
            c.startService(
                Intent(c, AlarmService::class.java).setAction(ACTION_DISMISS).putExtra("method", method)
            )
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private var player: MediaPlayer? = null
    private var wakeLock: PowerManager.WakeLock? = null

    private val ringRunnable = Runnable { beginRing() }
    private val checkTimeoutRunnable = Runnable { onCheckFailed() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        goForeground()
        acquireWakeLock()

        if (intent?.action == ACTION_DISMISS) {
            handleDismiss(intent.getStringExtra("method") ?: "steps")
            return START_NOT_STICKY
        }

        // Restarted by the system after being killed: resume ringing.
        val mode = intent?.getIntExtra("mode", 0) ?: Store.activeMode(this)
        val ringAt = intent?.getLongExtra("ringAt", 0L) ?: Store.activeRingAt(this)
        val test = intent?.getBooleanExtra("test", false) ?: false

        when (mode) {
            MODE_SUNRISE -> beginSunrise(ringAt, test)
            MODE_RING -> {
                if (state.value.mode != MODE_RING || player == null) {
                    state.value = state.value.copy(ringAt = ringAt, test = test || state.value.test)
                    beginRing()
                }
            }
            MODE_CHECK -> beginCheck(ringAt, test)
            MODE_ESCALATE -> {
                state.value = AlarmState(active = true, mode = MODE_CHECK, ringAt = ringAt, test = test)
                onCheckFailed()
            }
            else -> finishAll()
        }
        return START_STICKY
    }

    private fun goForeground() {
        Notifs.ensureChannels(this)
        val open = PendingIntent.getActivity(
            this, 1,
            Intent(this, AlarmActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val n = NotificationCompat.Builder(this, Notifs.CH_ALARM)
            .setSmallIcon(R.drawable.ic_sun)
            .setContentTitle("Sunrise alarm")
            .setContentText("Walk to switch it off.")
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setOngoing(true)
            .setContentIntent(open)
            .setFullScreenIntent(open, true)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(Notifs.ID_ALARM, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } else {
            startForeground(Notifs.ID_ALARM, n)
        }
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(PowerManager::class.java)
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "sunrise:alarm").apply {
            acquire(60 * 60_000L)
        }
    }

    private fun launchScreen() {
        try {
            startActivity(Intent(this, AlarmActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {
            // Background launch blocked; the full-screen notification takes over.
        }
    }

    private fun beginSunrise(ringAt: Long, test: Boolean) {
        val now = System.currentTimeMillis()
        state.value = AlarmState(
            active = true, mode = MODE_SUNRISE, sunriseStart = now, ringAt = ringAt, test = test
        )
        Store.setActive(this, MODE_SUNRISE, ringAt)
        handler.removeCallbacks(ringRunnable)
        handler.postDelayed(ringRunnable, (ringAt - now).coerceAtLeast(0L))
        launchScreen()
    }

    private fun beginRing() {
        handler.removeCallbacks(ringRunnable)
        val now = System.currentTimeMillis()
        val s = state.value
        val ringAt = if (s.ringAt > 0) s.ringAt else now
        state.value = s.copy(active = true, mode = MODE_RING, ringAt = ringAt)
        Store.setActive(this, MODE_RING, ringAt)
        if (!s.test && !s.escalated) {
            Logs.update(this, Logs.dateOf(ringAt)) { if (it.ring == 0L) it.ring = ringAt }
        }
        play(1f)
        vibrate(true)
        launchScreen()
    }

    private fun beginCheck(ringAt: Long, test: Boolean) {
        val now = System.currentTimeMillis()
        state.value = AlarmState(
            active = true, mode = MODE_CHECK, ringAt = ringAt,
            checkDeadline = now + CHECK_WINDOW_MS, test = test
        )
        Store.setActive(this, MODE_CHECK, ringAt)
        val deadline = now + CHECK_WINDOW_MS
        Store.setPendingCheck(this, deadline)
        // Backup in AlarmManager in case this service is killed during the window.
        Scheduler.scheduleCheckTimeout(this, deadline + 20_000L, ringAt, test)
        play(0.35f)
        vibrate(false)
        handler.removeCallbacks(checkTimeoutRunnable)
        handler.postDelayed(checkTimeoutRunnable, CHECK_WINDOW_MS)
        launchScreen()
    }

    /** Check not done in time: full alarm again + message the contact (once a day). */
    private fun onCheckFailed() {
        if (Store.pendingCheck(this) == 0L) return // already passed or already escalated
        Store.setPendingCheck(this, 0L)
        Scheduler.cancelCheckTimeout(this)
        val s = state.value
        if (!s.test) Scheduler.scheduleBackup(this, s.ringAt)
        if (!s.test) {
            Logs.update(this, Logs.dateOf(s.ringAt)) { it.checkFailed = true }
            sendSmsOnce()
        }
        state.value = s.copy(mode = MODE_RING, escalated = true)
        Store.setActive(this, MODE_RING, s.ringAt)
        play(1f)
        vibrate(true)
        launchScreen()
    }

    private fun handleDismiss(method: String) {
        val s = state.value
        val now = System.currentTimeMillis()
        handler.removeCallbacksAndMessages(null)
        stopSound()

        if (!s.active) {
            finishAll()
            return
        }

        Scheduler.cancelBackup(this)

        if (s.mode == MODE_CHECK) {
            Store.setPendingCheck(this, 0L)
            Scheduler.cancelCheckTimeout(this)
            if (!s.test) Logs.update(this, Logs.dateOf(s.ringAt)) { it.checkPassed = true }
            finishAll()
            return
        }

        // Sunrise or ring (incl. escalated ring): mission done -> schedule the check.
        if (s.ringAt > 0 && !s.test) {
            Store.setHandledRingAt(this, s.ringAt)
            Logs.update(this, Logs.dateOf(s.ringAt)) {
                if (it.dismissed == 0L) {
                    it.dismissed = now
                    it.method = method
                }
                if (it.ring == 0L) it.ring = s.ringAt
            }
        }
        val delay = if (s.test) TEST_CHECK_DELAY_MS else CHECK_DELAY_MS
        Scheduler.scheduleCheck(this, now + delay, s.ringAt, s.test)
        finishAll()
    }

    private fun sendSmsOnce() {
        val today = LocalDate.now().toEpochDay()
        if (Store.smsSentDay(this) == today) return
        val number = Store.contactNumber(this)
        if (number.isBlank()) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) return
        try {
            val sms: SmsManager = if (Build.VERSION.SDK_INT >= 31) {
                getSystemService(SmsManager::class.java)
            } else {
                @Suppress("DEPRECATION") SmsManager.getDefault()
            }
            val parts = sms.divideMessage(Store.contactMessage(this))
            sms.sendMultipartTextMessage(number, null, parts, null, null)
            Store.setSmsSentDay(this, today)
        } catch (_: Exception) {
        }
    }

    private var toneGen: ToneGenerator? = null
    private val toneRunnable = object : Runnable {
        override fun run() {
            try { toneGen?.startTone(ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD, 1200) } catch (_: Exception) {}
            handler.postDelayed(this, 1500)
        }
    }

    /**
     * Sound chain: bundled tone (can't be deleted or set to "None") -> system alarm sound
     * -> raw ToneGenerator beeps. Also lifts total-silence DND and forces alarm volume to max.
     */
    private fun play(volume: Float) {
        stopPlayerOnly()
        try {
            val nm = getSystemService(NotificationManager::class.java)
            if (nm.isNotificationPolicyAccessGranted &&
                nm.currentInterruptionFilter == NotificationManager.INTERRUPTION_FILTER_NONE
            ) nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALARMS)
        } catch (_: Exception) {
        }
        try {
            val am = getSystemService(AudioManager::class.java)
            am.setStreamVolume(AudioManager.STREAM_ALARM, am.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0)
        } catch (_: Exception) {
        }
        val sources = listOfNotNull(
            Uri.parse("android.resource://$packageName/${R.raw.alarm_tone}"),
            RingtoneManager.getActualDefaultRingtoneUri(this, RingtoneManager.TYPE_ALARM),
            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
        )
        for (uri in sources) {
            if (startPlayer(uri, volume)) return
        }
        startToneFallback()
    }

    private fun startPlayer(uri: Uri, volume: Float): Boolean = try {
        player = MediaPlayer().apply {
            setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            setDataSource(this@AlarmService, uri)
            isLooping = true
            setVolume(volume, volume)
            setOnErrorListener { _, _, _ ->
                stopPlayerOnly()
                startToneFallback()
                true
            }
            prepare()
            start()
        }
        true
    } catch (_: Exception) {
        try { player?.release() } catch (_: Exception) {}
        player = null
        false
    }

    private fun startToneFallback() {
        try {
            if (toneGen == null) toneGen = ToneGenerator(AudioManager.STREAM_ALARM, ToneGenerator.MAX_VOLUME)
            handler.removeCallbacks(toneRunnable)
            handler.post(toneRunnable)
        } catch (_: Exception) {
        }
    }

    @Suppress("DEPRECATION")
    private fun vibrate(strong: Boolean) {
        try {
            val v = getSystemService(Vibrator::class.java) ?: return
            val pattern = if (strong) longArrayOf(0, 900, 500) else longArrayOf(0, 300, 1700)
            v.vibrate(VibrationEffect.createWaveform(pattern, 0))
        } catch (_: Exception) {
        }
    }

    private fun stopPlayerOnly() {
        handler.removeCallbacks(toneRunnable)
        try { toneGen?.release() } catch (_: Exception) {}
        toneGen = null
        try { player?.stop() } catch (_: Exception) {}
        try { player?.release() } catch (_: Exception) {}
        player = null
    }

    private fun stopSound() {
        stopPlayerOnly()
        try { getSystemService(Vibrator::class.java)?.cancel() } catch (_: Exception) {}
    }

    private fun finishAll() {
        handler.removeCallbacksAndMessages(null)
        stopSound()
        state.value = AlarmState()
        Store.setActive(this, 0, 0L)
        try { if (wakeLock?.isHeld == true) wakeLock?.release() } catch (_: Exception) {}
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        stopSound()
        try { if (wakeLock?.isHeld == true) wakeLock?.release() } catch (_: Exception) {}
        super.onDestroy()
    }
}
