package com.kai.assistant.standalone.evolution

/**
 * Sleep-time quiet path. When consolidation/night quiet is active, the assistant
 * must not speak a chat reply — callers return [NO_REPLY] and stay silent.
 */
object QuietPath {
    const val NO_REPLY = "NO_REPLY"

    /** Default quiet window: 00:00–05:59 local clock (hour of day). */
    const val DEFAULT_QUIET_START_HOUR = 0
    const val DEFAULT_QUIET_END_HOUR = 6

    fun isQuietHour(
        hourOfDay: Int,
        startHour: Int = DEFAULT_QUIET_START_HOUR,
        endHour: Int = DEFAULT_QUIET_END_HOUR,
    ): Boolean {
        require(hourOfDay in 0..23)
        return if (startHour == endHour) {
            false
        } else if (startHour < endHour) {
            hourOfDay in startHour until endHour
        } else {
            // Window wraps midnight, e.g. 23 → 6
            hourOfDay >= startHour || hourOfDay < endHour
        }
    }

    fun shouldStayQuiet(
        quietEnabled: Boolean,
        hourOfDay: Int,
        consolidating: Boolean = false,
        startHour: Int = DEFAULT_QUIET_START_HOUR,
        endHour: Int = DEFAULT_QUIET_END_HOUR,
    ): Boolean {
        if (consolidating) return true
        if (!quietEnabled) return false
        return isQuietHour(hourOfDay, startHour, endHour)
    }

    fun replyOrQuiet(
        quiet: Boolean,
        normalReply: String,
    ): String = if (quiet) NO_REPLY else normalReply
}
