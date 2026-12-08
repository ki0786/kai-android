package com.kai.assistant.standalone

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private class FakeBrain(
    override val id: String,
    private val reply: String,
    private val loaded: Boolean = true,
) : LlmBrain {
    var calls = 0
        private set

    override suspend fun generate(request: BrainRequest): BrainResponse {
        calls++
        return BrainResponse(text = reply, ok = true, offlineBadge = id.startsWith("local"))
    }

    override fun generateStream(request: BrainRequest): Flow<String> = flowOf(reply)

    override fun isLoaded(): Boolean = loaded
}

class HybridBrainRouterTest {

    private val request = BrainRequest(messages = listOf(BrainMessage("user", "hi")))

    @Test
    fun autoUsesLocalForEverydayChat() {
        val decision = HybridBrainRouter.decide(
            mode = BrainRouteMode.AUTO_HYBRID,
            capability = BrainCapability.EVERYDAY_CHAT,
            localReady = true,
            cloudReady = true,
            networkOnline = true,
        )
        assertTrue(decision.useLocal)
        assertFalse(decision.useCloud)
    }

    @Test
    fun autoEscalatesArenaToCloud() {
        val decision = HybridBrainRouter.decide(
            mode = BrainRouteMode.AUTO_HYBRID,
            capability = BrainCapability.ARENA_BUILD,
            localReady = true,
            cloudReady = true,
            networkOnline = true,
        )
        assertFalse(decision.useLocal)
        assertTrue(decision.useCloud)
        assertEquals("auto_escalate_cloud", decision.reason)
    }

    @Test
    fun autoFallsBackToLocalWhenCloudOffline() = runBlocking {
        val local = FakeBrain("local", "local-hi")
        val cloud = FakeBrain("cloud", "cloud-hi")
        val response = HybridBrainRouter.generate(
            mode = BrainRouteMode.AUTO_HYBRID,
            capability = BrainCapability.GROUNDING_SEARCH,
            request = request,
            local = local,
            cloud = cloud,
            networkOnline = false,
        )
        assertTrue(response.ok)
        assertEquals("local-hi", response.text)
        assertTrue(response.offlineBadge)
        assertEquals(1, local.calls)
        assertEquals(0, cloud.calls)
    }

    @Test
    fun localOnlyNeverCallsCloud() = runBlocking {
        val local = FakeBrain("local", "only-local")
        val cloud = FakeBrain("cloud", "nope")
        val response = HybridBrainRouter.generate(
            mode = BrainRouteMode.LOCAL_ONLY,
            capability = BrainCapability.ARENA_BUILD,
            request = request,
            local = local,
            cloud = cloud,
            networkOnline = true,
        )
        assertEquals("only-local", response.text)
        assertEquals(0, cloud.calls)
        assertEquals(1, local.calls)
    }

    @Test
    fun cloudFirstPrefersCloudWhenOnline() = runBlocking {
        val local = FakeBrain("local", "local")
        val cloud = FakeBrain("cloud", "cloud")
        val response = HybridBrainRouter.generate(
            mode = BrainRouteMode.CLOUD_FIRST,
            capability = BrainCapability.EVERYDAY_CHAT,
            request = request,
            local = local,
            cloud = cloud,
            networkOnline = true,
        )
        assertEquals("cloud", response.text)
        assertEquals(1, cloud.calls)
        assertEquals(0, local.calls)
    }
}
