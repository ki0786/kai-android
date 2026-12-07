package com.kai.assistant.arenahub

import com.kai.assistant.tools.LocalCommand
import com.kai.assistant.tools.LocalIntentRouter
import com.kai.assistant.tools.staysOnDevice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ArenaHubIntentTest {
    private val router = LocalIntentRouter()

    @Test
    fun buildAppRoutesToArenaWithoutConfirmation() {
        val match = router.match("build me an app for a sofa showroom quiz")
        assertNotNull(match)
        assertFalse(match!!.requiresConfirmation)
        val command = match.command as LocalCommand.ArenaHubLaunch
        assertEquals(ArenaModality.App, command.modality)
        assertTrue(command.idea.contains("sofa", ignoreCase = true))
        assertTrue(command.staysOnDevice())
    }

    @Test
    fun videoAndImageModalities() {
        val video = router.match("make a video about KGN delivery day")
        assertEquals(ArenaModality.Video, (video!!.command as LocalCommand.ArenaHubLaunch).modality)

        val image = router.match("generate an image of a teak dining set")
        assertEquals(ArenaModality.Image, (image!!.command as LocalCommand.ArenaHubLaunch).modality)
    }

    @Test
    fun researchAndBuildGoesToArena() {
        val match = router.match("research and build a playable furniture catalog")
        assertNotNull(match)
        assertTrue(match!!.command is LocalCommand.ArenaHubLaunch)
        assertFalse(match.requiresConfirmation)
    }

    @Test
    fun explicitArenaPhrase() {
        val match = router.match("use arena hub to create a landing page for KGN")
        assertNotNull(match)
        val command = match!!.command as LocalCommand.ArenaHubLaunch
        assertTrue(command.idea.contains("landing", ignoreCase = true))
    }

    @Test
    fun phoneAndBooksStayHigherPriority() {
        assertTrue(router.match("call kaif")!!.command is LocalCommand.CallContact)
        assertTrue(router.match("turn on the flashlight")!!.command is LocalCommand.Flashlight)
        assertTrue(router.match("sold a sofa for 25000")!!.command is LocalCommand.Books)
        assertNull(matchArenaHubIntent("call kaif"))
        assertNull(matchArenaHubIntent("what time is it"))
    }

    @Test
    fun ordinaryChatAndWebSearchDoNotMatchArena() {
        assertNull(router.match("explain quantum entanglement simply"))
        assertNull(router.match("search the web for the supplier"))
        assertNull(matchArenaHubIntent("write a haiku about rain"))
    }

    @Test
    fun matcherInfersModalityDirectly() {
        val spec = matchArenaHubIntent("create a game about factory safety")
        assertNotNull(spec)
        assertEquals(ArenaModality.App, spec!!.modality)
    }
}
