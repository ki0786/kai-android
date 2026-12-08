package com.kai.assistant.standalone.evolution

import android.content.Context

/** Non-secret evolution prefs (quiet hours / consolidation). Not Keystore — no API keys here. */
class EvolutionPrefs(context: Context) {
    private val prefs =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    companion object {
        private const val PREFS = "kai_evolution_prefs"
    }

    var quietPathEnabled: Boolean
        get() = prefs.getBoolean("quiet_path_enabled", true)
        set(v) {
            prefs.edit().putBoolean("quiet_path_enabled", v).apply()
        }

    var quietStartHour: Int
        get() = prefs.getInt("quiet_start_hour", QuietPath.DEFAULT_QUIET_START_HOUR)
        set(v) {
            prefs.edit().putInt("quiet_start_hour", v.coerceIn(0, 23)).apply()
        }

    var quietEndHour: Int
        get() = prefs.getInt("quiet_end_hour", QuietPath.DEFAULT_QUIET_END_HOUR)
        set(v) {
            prefs.edit().putInt("quiet_end_hour", v.coerceIn(0, 23)).apply()
        }

    var consolidating: Boolean
        get() = prefs.getBoolean("consolidating", false)
        set(v) {
            prefs.edit().putBoolean("consolidating", v).apply()
        }

    var lastConsolidationAtMs: Long
        get() = prefs.getLong("last_consolidation_at", 0L)
        set(v) {
            prefs.edit().putLong("last_consolidation_at", v).apply()
        }

    fun shouldStayQuiet(hourOfDay: Int): Boolean =
        QuietPath.shouldStayQuiet(
            quietEnabled = quietPathEnabled,
            hourOfDay = hourOfDay,
            consolidating = consolidating,
            startHour = quietStartHour,
            endHour = quietEndHour,
        )
}
