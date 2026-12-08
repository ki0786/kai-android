package com.kai.assistant.standalone.local

import android.content.ComponentCallbacks2

/** Pure helpers for idle unload + trimMemory decisions (unit-testable). */
object IdleUnloadPolicy {
    fun shouldUnloadForIdle(
        loaded: Boolean,
        lastUsedMs: Long,
        nowMs: Long,
        timeoutMs: Long?,
    ): Boolean {
        if (!loaded || timeoutMs == null || lastUsedMs <= 0L) return false
        return nowMs - lastUsedMs >= timeoutMs
    }

    fun shouldUnloadForTrim(level: Int): Boolean {
        return level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
            level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN ||
            level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND
    }
}
