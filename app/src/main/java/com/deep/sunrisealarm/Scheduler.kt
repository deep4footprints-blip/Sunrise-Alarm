package com.deep.sunrisealarm

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

object Scheduler {
    const val A_SUNRISE = "com.deep.sunrisealarm.SUNRISE"
    const val A_RING = "com.deep.sunrisealarm.RING"
    const val A_CHECK = "com.deep.sunrisealarm.CHECK"
    const val A_WINDDOWN = "com.deep.sunrisealarm.WINDDOWN"
    const val A_BEDTIME = "com.deep.sunrisealarm.BEDTIME"
    const val A_LOG_BED = "com.deep.sunrisealarm.LOG_BED"

    const val SUNRISE_MIN = 10L
    const val WINDDOWN_MIN = 30L

    private fun am(c: Context) = c.getSystemService(Context.ALARM_SERVICE) as AlarmManager

    /** Next wake time strictly more than a minute after [from]. */
    fun nextRingTime(c: Context, from: Long = System.currentTimeMillis()): ZonedDateTime {
        val zone = ZoneId.systemDefault()
        var t = ZonedDateTime.ofInstant(Instant.ofEpochMilli(from), zone)
            .withHour(Store.wakeHour(c)).withMinute(Store.wakeMinute(c))
            .withSecond(0).withNano(0)
        if (!t.toInstant().isAfter(Instant.ofEpochMilli(from + 60_000L))) t = t.plusDays(1)
        return t
    }

    fun bedtimeFor(c: Context, ring: ZonedDateTime): ZonedDateTime =
        ring.minusMinutes(Store.sleepWindowFor(c, ring.toLocalDate()).toLong())

    private fun pi(c: Context, action: String, ringAt: Long, test: Boolean = false, create: Boolean = true): PendingIntent? {
        val i = Intent(c, AlarmReceiver::class.java).setAction(action)
            .putExtra("ringAt", ringAt).putExtra("test", test)
        val flags = PendingIntent.FLAG_IMMUTABLE or
            (if (create) PendingIntent.FLAG_UPDATE_CURRENT else PendingIntent.FLAG_NO_CREATE)
        return PendingIntent.getBroadcast(c, action.hashCode(), i, flags)
    }

    private fun cancel(c: Context, action: String) {
        val p = PendingIntent.getBroadcast(
            c, action.hashCode(),
            Intent(c, AlarmReceiver::class.java).setAction(action),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE
        )
        if (p != null) am(c).cancel(p)
    }

    private fun setClock(c: Context, at: Long, action: String, ringAt: Long, test: Boolean = false) {
        val op = pi(c, action, ringAt, test) ?: return
        val show = PendingIntent.getActivity(
            c, 0, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        try {
            am(c).setAlarmClock(AlarmManager.AlarmClockInfo(at, show), op)
        } catch (e: SecurityException) {
            am(c).setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, op)
        }
    }

    private fun setExact(c: Context, at: Long, action: String, ringAt: Long) {
        val op = pi(c, action, ringAt) ?: return
        val am = am(c)
        try {
            if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, op)
            } else {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, op)
            }
        } catch (e: SecurityException) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, op)
        }
    }

    /** (Re)schedule sunrise, ring and bedtime reminders for the next morning. */
    fun scheduleAll(c: Context) {
        listOf(A_SUNRISE, A_RING, A_WINDDOWN, A_BEDTIME).forEach { cancel(c, it) }
        if (!Store.enabled(c)) return
        val now = System.currentTimeMillis()
        val ring = nextRingTime(c)
        val ringMs = ring.toInstant().toEpochMilli()
        val sunriseMs = ringMs - SUNRISE_MIN * 60_000L
        if (sunriseMs > now) setClock(c, sunriseMs, A_SUNRISE, ringMs)
        setClock(c, ringMs, A_RING, ringMs)

        val bedMs = bedtimeFor(c, ring).toInstant().toEpochMilli()
        val windMs = bedMs - WINDDOWN_MIN * 60_000L
        if (windMs > now) setExact(c, windMs, A_WINDDOWN, ringMs)
        if (bedMs > now) setExact(c, bedMs, A_BEDTIME, ringMs)
    }

    fun scheduleCheck(c: Context, at: Long, ringAt: Long, test: Boolean) =
        setClock(c, at, A_CHECK, ringAt, test)

    /** Fires at the check deadline even if the service was killed in between. */
    fun scheduleCheckTimeout(c: Context, at: Long, ringAt: Long, test: Boolean) =
        setClock(c, at, A_CHECK_TIMEOUT, ringAt, test)

    fun cancelCheckTimeout(c: Context) = cancel(c, A_CHECK_TIMEOUT)

    /** Re-fires every 3 min until the ring is handled, in case the service died or never started. */
    fun scheduleBackup(c: Context, ringAt: Long) {
        val next = System.currentTimeMillis() + BACKUP_EVERY_MS
        if (next - ringAt > 90 * 60_000L) return // give up after 90 minutes
        setClock(c, next, A_BACKUP, ringAt)
    }

    fun cancelBackup(c: Context) = cancel(c, A_BACKUP)

    const val A_BACKUP = "com.deep.sunrisealarm.BACKUP"
    const val A_CHECK_TIMEOUT = "com.deep.sunrisealarm.CHECK_TIMEOUT"
    const val BACKUP_EVERY_MS = 3 * 60_000L

    /** Is the system's next alarm clock ours, at the expected time? */
    fun armedStatus(c: Context): Pair<Boolean, String> {
        if (!Store.enabled(c)) return false to "Alarm is switched off"
        val next = am(c).nextAlarmClock
            ?: return false to "Not armed. Open the app again; if it repeats, fix Setup"
        val ring = nextRingTime(c).toInstant().toEpochMilli()
        val sunrise = ring - SUNRISE_MIN * 60_000L
        val ours = next.showIntent?.creatorPackage == c.packageName
        return when {
            ours && (next.triggerTime == ring || next.triggerTime == sunrise) -> true to "Armed with Android"
            !ours && next.triggerTime < sunrise -> true to "Armed (another app's alarm is earlier)"
            else -> false to "Not armed. Open the app again; if it repeats, fix Setup"
        }
    }
}
