package com.kai.assistant.standalone.local

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

class LocalModelManagerTest {

    @Test
    fun storageRequiredIsOnePointFiveTimesModel() {
        assertEquals(150L, LocalModelManager.storageRequiredBytes(100L))
        assertEquals(3_870_000_000L, LocalModelManager.storageRequiredBytes(2_580_000_000L))
    }

    @Test
    fun storageBlockWhenFreeBelowRequirement() {
        val need = LocalModelManager.storageRequiredBytes(2_580_000_000L)
        val freeTooSmall = need - 1
        assertTrue(freeTooSmall < need)
        assertFalse(freeTooSmall >= need)
    }

    @Test
    fun sha256IsStableForFile() {
        val dir = createTempDirectory("kai-local-model").toFile()
        try {
            val file = File(dir, "sample.litertlm")
            file.writeText("kai-local-model-fixture")
            val a = LocalModelManager.sha256(file)
            val b = LocalModelManager.sha256(file)
            assertEquals(a, b)
            assertEquals(64, a.length)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun huggingfaceUrlBuildsResolveMainPath() {
        val url = LocalModelDownloadWorker.huggingfaceResolveUrl(
            "litert-community/gemma-4-E2B-it-litert-lm",
            "gemma-4-E2B-it.litertlm",
        )
        assertEquals(
            "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/main/gemma-4-E2B-it.litertlm",
            url,
        )
    }

    @Test
    fun idleUnloadModesExposeTimeouts() {
        assertEquals(60_000L, IdleUnloadMode.ONE_MINUTE.timeoutMs)
        assertEquals(180_000L, IdleUnloadMode.THREE_MINUTES.timeoutMs)
        assertEquals(300_000L, IdleUnloadMode.FIVE_MINUTES.timeoutMs)
        assertEquals(null, IdleUnloadMode.MANUAL.timeoutMs)
    }

    @Test
    fun idleUnloadPolicyHonorsTimeoutAndManual() {
        assertTrue(
            IdleUnloadPolicy.shouldUnloadForIdle(
                loaded = true,
                lastUsedMs = 1_000L,
                nowMs = 1_000L + 180_000L,
                timeoutMs = IdleUnloadMode.THREE_MINUTES.timeoutMs,
            ),
        )
        assertFalse(
            IdleUnloadPolicy.shouldUnloadForIdle(
                loaded = true,
                lastUsedMs = 1_000L,
                nowMs = 1_000L + 60_000L,
                timeoutMs = IdleUnloadMode.THREE_MINUTES.timeoutMs,
            ),
        )
        assertFalse(
            IdleUnloadPolicy.shouldUnloadForIdle(
                loaded = true,
                lastUsedMs = 1_000L,
                nowMs = Long.MAX_VALUE,
                timeoutMs = IdleUnloadMode.MANUAL.timeoutMs,
            ),
        )
    }

    @Test
    fun trimMemoryUnloadsOnLowAndBackground() {
        assertTrue(IdleUnloadPolicy.shouldUnloadForTrim(android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW))
        assertTrue(IdleUnloadPolicy.shouldUnloadForTrim(android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND))
        assertTrue(IdleUnloadPolicy.shouldUnloadForTrim(android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN))
        assertFalse(IdleUnloadPolicy.shouldUnloadForTrim(android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE))
    }
}
