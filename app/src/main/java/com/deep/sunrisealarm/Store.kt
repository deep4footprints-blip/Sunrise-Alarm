package com.deep.sunrisealarm

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** All settings and plan state, in SharedPreferences. */
object Store {
    /** Final sleep window goal: 7.5 h sleep + 15 min to fall asleep. */
    const val TARGET_WINDOW_MIN = 465
    const val STEP_FOR_PLAN_MIN = 15
    const val DAYS_PER_STEP = 3

    fun prefs(c: Context): SharedPreferences =
        c.getSharedPreferences("sunrise", Context.MODE_PRIVATE)

    fun wakeHour(c: Context) = prefs(c).getInt("wakeH", 7)
    fun wakeMinute(c: Context) = prefs(c).getInt("wakeM", 0)
    fun setWake(c: Context, h: Int, m: Int) =
        prefs(c).edit().putInt("wakeH", h).putInt("wakeM", m).apply()

    fun enabled(c: Context) = prefs(c).getBoolean("enabled", true)
    fun setEnabled(c: Context, v: Boolean) = prefs(c).edit().putBoolean("enabled", v).apply()

    fun stepsRequired(c: Context) = prefs(c).getInt("steps", 100)
    fun setStepsRequired(c: Context, v: Int) = prefs(c).edit().putInt("steps", v).apply()

    fun checkSteps(c: Context) = prefs(c).getInt("checkSteps", 25)
    fun setCheckSteps(c: Context, v: Int) = prefs(c).edit().putInt("checkSteps", v).apply()

    fun contactNumber(c: Context) = prefs(c).getString("contact", "") ?: ""
    fun contactMessage(c: Context) = prefs(c).getString(
        "contactMsg",
        "I didn't pass my wake-up check this morning. Please call me and make sure I'm up! (Sent automatically by my alarm app)"
    ) ?: ""

    fun setContact(c: Context, number: String, msg: String) =
        prefs(c).edit().putString("contact", number.trim()).putString("contactMsg", msg).apply()

    /** Sleep window (minutes between bedtime and wake) at the start of the plan; 0 = no plan. */
    fun startWindow(c: Context) = prefs(c).getInt("startWindow", 0)
    fun planStartDay(c: Context) = prefs(c).getLong("planStart", 0L)
    fun setPlan(c: Context, startWindowMin: Int, startDay: LocalDate) = prefs(c).edit()
        .putInt("startWindow", startWindowMin)
        .putLong("planStart", startDay.toEpochDay())
        .apply()

    /** Sleep window for the night ending on [wakeDate]; grows 15 min every 3 days until the target. */
    fun sleepWindowFor(c: Context, wakeDate: LocalDate): Int {
        val start = startWindow(c)
        if (start <= 0) return TARGET_WINDOW_MIN
        val days = (wakeDate.toEpochDay() - planStartDay(c)).coerceAtLeast(0)
        val steps = (days / DAYS_PER_STEP).toInt()
        return minOf(TARGET_WINDOW_MIN, start + STEP_FOR_PLAN_MIN * steps)
    }

    // ---- runtime flags ----
    fun handledRingAt(c: Context) = prefs(c).getLong("handledRing", 0L)
    fun setHandledRingAt(c: Context, v: Long) = prefs(c).edit().putLong("handledRing", v).apply()

    fun smsSentDay(c: Context) = prefs(c).getLong("smsDay", -1L)
    fun setSmsSentDay(c: Context, v: Long) = prefs(c).edit().putLong("smsDay", v).apply()

    /** Deadline of a check that hasn't been passed yet; 0 = none pending. */
    fun pendingCheck(c: Context) = prefs(c).getLong("pendingCheck", 0L)
    fun setPendingCheck(c: Context, v: Long) = prefs(c).edit().putLong("pendingCheck", v).commit()

    fun oemDone(c: Context) = prefs(c).getBoolean("oemDone", false)
    fun setOemDone(c: Context, v: Boolean) = prefs(c).edit().putBoolean("oemDone", v).apply()

    fun activeMode(c: Context) = prefs(c).getInt("activeMode", 0)
    fun activeRingAt(c: Context) = prefs(c).getLong("activeRingAt", 0L)
    fun setActive(c: Context, mode: Int, ringAt: Long) =
        prefs(c).edit().putInt("activeMode", mode).putLong("activeRingAt", ringAt).apply()
}

data class DayLog(
    val date: String,
    var bed: Long = 0L,
    var ring: Long = 0L,
    var dismissed: Long = 0L,
    var checkPassed: Boolean = false,
    var checkFailed: Boolean = false,
    var method: String = ""
) {
    /** On time = mission done within 15 min of the alarm AND the 10-minute check passed first time. */
    val success: Boolean
        get() = ring > 0 && dismissed > 0 && dismissed - ring <= 15 * 60_000L && checkPassed && !checkFailed

    val sleepHours: Double?
        get() = if (bed > 0 && dismissed > bed) (dismissed - bed) / 3_600_000.0 else null

    fun toJson(): JSONObject = JSONObject()
        .put("bed", bed).put("ring", ring).put("dismissed", dismissed)
        .put("checkPassed", checkPassed).put("checkFailed", checkFailed).put("method", method)

    companion object {
        fun fromJson(date: String, o: JSONObject) = DayLog(
            date,
            o.optLong("bed"), o.optLong("ring"), o.optLong("dismissed"),
            o.optBoolean("checkPassed"), o.optBoolean("checkFailed"), o.optString("method")
        )
    }
}

/** One record per wake-up date. */
object Logs {
    fun all(c: Context): MutableMap<String, DayLog> {
        val raw = Store.prefs(c).getString("logs", "{}") ?: "{}"
        val o = try { JSONObject(raw) } catch (e: Exception) { JSONObject() }
        val map = mutableMapOf<String, DayLog>()
        o.keys().forEach { k -> map[k] = DayLog.fromJson(k, o.getJSONObject(k)) }
        return map
    }

    private fun save(c: Context, map: Map<String, DayLog>) {
        val o = JSONObject()
        // keep the last 120 days
        map.keys.sorted().takeLast(120).forEach { k -> o.put(k, map.getValue(k).toJson()) }
        Store.prefs(c).edit().putString("logs", o.toString()).apply()
    }

    fun update(c: Context, date: LocalDate, f: (DayLog) -> Unit) {
        val m = all(c)
        val d = m.getOrPut(date.toString()) { DayLog(date.toString()) }
        f(d)
        save(c, m)
    }

    fun dateOf(ms: Long): LocalDate =
        Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalDate()

    /** Bedtime belongs to the next morning's alarm. */
    fun logBedtime(c: Context, t: Long) {
        val ring = Scheduler.nextRingTime(c, t)
        update(c, ring.toLocalDate()) { it.bed = t }
    }
}
