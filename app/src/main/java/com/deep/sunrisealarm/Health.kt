package com.deep.sunrisealarm

import android.app.AlarmManager
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager

/** Things that can make tomorrow's alarm skip or go silent. */
object Health {

    fun batteryPct(c: Context): Int {
        val i = c.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return 100
        val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        return if (level < 0 || scale <= 0) 100 else level * 100 / scale
    }

    fun charging(c: Context): Boolean {
        val i = c.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return true
        val status = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        return status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
    }

    /** Total-silence DND blocks alarms unless we have DND access to override it. */
    fun dndBlocksAlarm(c: Context): Boolean {
        val nm = c.getSystemService(NotificationManager::class.java)
        return nm.currentInterruptionFilter == NotificationManager.INTERRUPTION_FILTER_NONE &&
            !nm.isNotificationPolicyAccessGranted
    }

    fun warnings(c: Context): List<String> {
        val w = mutableListOf<String>()
        val pct = batteryPct(c)
        if (pct < 40 && !charging(c)) w += "Battery $pct%: plug in or the alarm may die overnight"
        if (dndBlocksAlarm(c)) w += "Do Not Disturb (total silence) will mute the alarm"
        if (!Scheduler.armedStatus(c).first) w += "Alarm is NOT armed: open Sunrise"
        if (Build.VERSION.SDK_INT >= 31 && !c.getSystemService(AlarmManager::class.java).canScheduleExactAlarms())
            w += "Exact alarms are off: open Sunrise → Setup"
        if (!c.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(c.packageName))
            w += "Battery optimisation is on for Sunrise: open Setup"
        return w
    }

    // ---- OEM background-kill settings (Xiaomi, Oppo, Vivo, OnePlus, Samsung, Huawei) ----

    private val oemBrands = setOf(
        "xiaomi", "redmi", "poco", "oppo", "realme", "oneplus", "vivo", "iqoo", "samsung", "huawei", "honor"
    )

    fun needsOemStep(): Boolean = Build.MANUFACTURER.lowercase() in oemBrands ||
        Build.BRAND.lowercase() in oemBrands

    private val oemIntents = listOf(
        ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"),
        ComponentName("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"),
        ComponentName("com.coloros.safecenter", "com.coloros.safecenter.startupapp.StartupAppListActivity"),
        ComponentName("com.oplus.safecenter", "com.oplus.safecenter.startupapp.StartupAppListActivity"),
        ComponentName("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"),
        ComponentName("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity"),
        ComponentName("com.oneplus.security", "com.oneplus.security.chainlaunch.view.ChainLaunchAppListActivity"),
        ComponentName("com.samsung.android.lool", "com.samsung.android.sm.ui.battery.BatteryActivity"),
        ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity")
    )

    /** Opens the manufacturer's autostart screen; returns false if none exists. */
    fun openOemAutostart(c: Context): Boolean {
        for (cn in oemIntents) {
            try {
                c.startActivity(Intent().setComponent(cn).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return true
            } catch (_: Exception) {
            }
        }
        return false
    }
}
