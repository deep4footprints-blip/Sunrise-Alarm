package com.deep.sunrisealarm

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val ringAt = i.getLongExtra("ringAt", 0L)
        val test = i.getBooleanExtra("test", false)
        when (i.action) {
            Scheduler.A_SUNRISE -> {
                if (Store.handledRingAt(c) != ringAt) AlarmService.start(c, AlarmService.MODE_SUNRISE, ringAt)
            }
            Scheduler.A_RING -> {
                // Skip if already dismissed during the sunrise phase.
                if (Store.handledRingAt(c) != ringAt) {
                    Scheduler.scheduleBackup(c, ringAt) // safety net first, before anything can fail
                    AlarmService.start(c, AlarmService.MODE_RING, ringAt)
                }
                Scheduler.scheduleAll(c) // next morning
            }
            Scheduler.A_BACKUP -> {
                val unhandled = Store.handledRingAt(c) != ringAt ||
                    Store.activeMode(c) == AlarmService.MODE_RING
                if (unhandled) {
                    Scheduler.scheduleBackup(c, ringAt)
                    if (!AlarmService.state.value.active) AlarmService.start(c, AlarmService.MODE_RING, ringAt)
                }
            }
            Scheduler.A_CHECK -> AlarmService.start(c, AlarmService.MODE_CHECK, ringAt, test)
            Scheduler.A_CHECK_TIMEOUT -> {
                // Check not passed and the service isn't handling it (killed): escalate.
                if (Store.pendingCheck(c) != 0L && !AlarmService.state.value.active) {
                    AlarmService.start(c, AlarmService.MODE_ESCALATE, ringAt, test)
                }
            }
            Scheduler.A_WINDDOWN -> Notifs.windDown(c, ringAt)
            Scheduler.A_BEDTIME -> Notifs.bedtime(c, ringAt)
            Scheduler.A_LOG_BED -> {
                Logs.logBedtime(c, System.currentTimeMillis())
                Notifs.cancel(c, Notifs.ID_BED)
            }
        }
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        Scheduler.scheduleAll(c)
        // Resume an alarm that was ringing when the phone restarted.
        val mode = Store.activeMode(c)
        if (mode != 0) AlarmService.start(c, AlarmService.MODE_RING, Store.activeRingAt(c))
    }
}

object Notifs {
    const val CH_ALARM = "alarm"
    const val CH_BED = "bedtime"
    const val ID_ALARM = 1
    const val ID_BED = 2

    private val fmt = DateTimeFormatter.ofPattern("h:mm a")

    fun ensureChannels(c: Context) {
        val nm = c.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CH_ALARM) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CH_ALARM, "Alarm", NotificationManager.IMPORTANCE_HIGH).apply {
                    setSound(null, null) // the service plays the sound
                    description = "Wake-up alarm and checks"
                }
            )
        }
        if (nm.getNotificationChannel(CH_BED) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CH_BED, "Bedtime", NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "Wind-down and bedtime reminders"
                }
            )
        }
    }

    private fun canPost(c: Context) = Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(c, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun timeStr(ms: Long) = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).format(fmt)

    private fun openApp(c: Context) = PendingIntent.getActivity(
        c, 10, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
    )

    fun windDown(c: Context, ringAt: Long) {
        if (!canPost(c)) return
        ensureChannels(c)
        val bed = ringAt - Store.sleepWindowFor(c, Logs.dateOf(ringAt)) * 60_000L
        val warn = Health.warnings(c)
        val n = NotificationCompat.Builder(c, CH_BED)
            .setSmallIcon(R.drawable.ic_sun)
            .setContentTitle(if (warn.isEmpty()) "Wind down: bed at ${timeStr(bed)}" else "⚠ ${warn.first()}")
            .setContentText(
                (warn.drop(1) + "Bed at ${timeStr(bed)}. Dim the lights, phone on charge outside the bedroom.")
                    .joinToString(" · ")
            )
            .setStyle(NotificationCompat.BigTextStyle().bigText(
                (warn + "Bed at ${timeStr(bed)}. Dim the lights, phone on charge outside the bedroom.").joinToString("\n")
            ))
            .setContentIntent(openApp(c))
            .setAutoCancel(true)
            .build()
        c.getSystemService(NotificationManager::class.java).notify(ID_BED, n)
    }

    fun bedtime(c: Context, ringAt: Long) {
        if (!canPost(c)) return
        ensureChannels(c)
        val logPi = PendingIntent.getBroadcast(
            c, 11,
            Intent(c, AlarmReceiver::class.java).setAction(Scheduler.A_LOG_BED),
            PendingIntent.FLAG_IMMUTABLE
        )
        val warn = Health.warnings(c)
        val n = NotificationCompat.Builder(c, CH_BED)
            .setSmallIcon(R.drawable.ic_sun)
            .setContentTitle(if (warn.isEmpty()) "Bedtime. Alarm at ${timeStr(ringAt)}" else "⚠ ${warn.first()}")
            .setContentText("Alarm at ${timeStr(ringAt)}. Tap \"Going to bed\" so tonight is logged.")
            .setStyle(NotificationCompat.BigTextStyle().bigText(
                (warn + "Alarm at ${timeStr(ringAt)}. Tap \"Going to bed\" so tonight is logged.").joinToString("\n")
            ))
            .setContentIntent(openApp(c))
            .addAction(0, "Going to bed", logPi)
            .setAutoCancel(true)
            .build()
        c.getSystemService(NotificationManager::class.java).notify(ID_BED, n)
    }

    fun cancel(c: Context, id: Int) = c.getSystemService(NotificationManager::class.java).cancel(id)
}
