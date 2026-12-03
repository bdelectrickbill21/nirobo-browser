package org.nirobo.browser

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import java.util.Calendar

/**
 * Changes the app's icon for national days (the day itself and the day before).
 * Each icon is an "activity-alias" in the manifest; exactly one is switched on.
 */
internal object DayIcon {
    private val ALL = listOf("IconNormal", "IconLanguage", "IconIndependence", "IconNewYear", "IconVictory")

    private fun wanted(now: Calendar): String {
        val month = now.get(Calendar.MONTH) + 1
        val day = now.get(Calendar.DAY_OF_MONTH)
        return when {
            month == 2 && day in 20..21 -> "IconLanguage"
            month == 3 && day in 25..26 -> "IconIndependence"
            month == 4 && day in 13..14 -> "IconNewYear"
            month == 12 && day in 15..16 -> "IconVictory"
            else -> "IconNormal"
        }
    }

    fun apply(ctx: Context) {
        try {
            val pm = ctx.packageManager
            fun part(name: String) = ComponentName(ctx.packageName, "org.nirobo.browser.$name")
            fun isOn(name: String): Boolean {
                val s = pm.getComponentEnabledSetting(part(name))
                return s == PackageManager.COMPONENT_ENABLED_STATE_ENABLED ||
                    (s == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT && name == "IconNormal")
            }
            val want = wanted(Calendar.getInstance())
            if (isOn(want) && ALL.none { it != want && isOn(it) }) return
            // the new one goes on first, so there is never a moment with no icon at all
            pm.setComponentEnabledSetting(
                part(want), PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP
            )
            for (name in ALL) {
                if (name != want) pm.setComponentEnabledSetting(
                    part(name), PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP
                )
            }
        } catch (e: Exception) {
        }
    }
}
