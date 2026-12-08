package com.kai.assistant.uiagent

import com.kai.assistant.tools.LocalCommand
import com.kai.assistant.tools.LocalIntentRouter
import com.kai.assistant.tools.staysOnDevice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UiAgentIntentTest {
    private val router = LocalIntentRouter()

    @Test
    fun matchesReelsVault() {
        val hit = UiAgentIntent.match("save this reel to vault")
        assertEquals(UiAgentMode.ReelsVault, hit!!.mode)
        val command = router.match("save this reel to reels vault")!!.command as LocalCommand.UiAgentRun
        assertEquals("ReelsVault", command.modeName)
    }

    @Test
    fun matchesReadAndSummarize() {
        val hit = UiAgentIntent.match("read and summarize this screen")
        assertEquals(UiAgentMode.ReadAndSummarize, hit!!.mode)
    }

    @Test
    fun compoundDrivingAndReels() {
        val hit = UiAgentIntent.match("enable driving mode and save this reel to vault")
        assertNotNull(hit)
        assertTrue(hit!!.compoundParts.contains(UiAgentMode.ReelsVault))
    }

    @Test
    fun doesNotStealDescribeScreen() {
        val match = router.match("what's on my screen")
        assertTrue(match!!.command is LocalCommand.DescribeScreen)
    }

    @Test
    fun staysOnDevice() {
        val match = router.match("use the ui agent to follow the onboarding and tap next")
        assertTrue(match!!.command is LocalCommand.UiAgentRun)
        assertTrue(match.command.staysOnDevice())
    }
}
