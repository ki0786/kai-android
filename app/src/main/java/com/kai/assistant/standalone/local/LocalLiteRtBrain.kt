package com.kai.assistant.standalone.local

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.util.Base64
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.Message
import com.kai.assistant.standalone.BrainMessage
import com.kai.assistant.standalone.BrainRequest
import com.kai.assistant.standalone.BrainResponse
import com.kai.assistant.standalone.LlmBrain
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong

/**
 * On-device LiteRT-LM brain. GPU primary with CPU fallback.
 * Auto-unloads after idle timeout / onTrimMemory — never pins multi-GB forever.
 *
 * Note: litertlm-android 0.18.1 still exposes streaming as [Conversation.sendMessageAsync].
 */
class LocalLiteRtBrain(
    context: Context,
    private val prefs: LocalModelPrefs = LocalModelPrefs(context),
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) : LlmBrain, ComponentCallbacks2 {

    override val id: String = "local-litert"

    private val appContext = context.applicationContext
    private val mutex = Mutex()
    private var engine: Engine? = null
    private val lastUsed = AtomicLong(0L)
    private var idleJob: Job? = null

    init {
        appContext.registerComponentCallbacks(this)
        restartIdleWatcher()
    }

    override fun isLoaded(): Boolean = engine != null

    override fun lastUsedMs(): Long = lastUsed.get()

    override suspend fun warmUp() {
        mutex.withLock {
            ensureEngineLocked()
            touch()
        }
    }

    override suspend fun unload() {
        mutex.withLock {
            closeEngineLocked()
        }
    }

    override suspend fun generate(request: BrainRequest): BrainResponse = withContext(Dispatchers.IO) {
        mutex.withLock {
            val eng = try {
                ensureEngineLocked()
            } catch (t: Throwable) {
                return@withContext BrainResponse(
                    text = "",
                    ok = false,
                    error = "Local model failed to load: ${t.message ?: t.javaClass.simpleName}",
                    offlineBadge = true,
                )
            }
            touch()
            try {
                val config = ConversationConfig(
                    systemInstruction = request.systemInstruction
                        ?.takeIf { it.isNotBlank() }
                        ?.let { Contents.of(it) },
                )
                eng.createConversation(config).use { conversation ->
                    val reply = conversation.sendMessage(toContents(request.messages.lastOrNull()))
                    val text = messageText(reply).trim()
                    touch()
                    if (text.isBlank()) {
                        BrainResponse(
                            text = "",
                            ok = false,
                            error = "Local model returned empty text",
                            offlineBadge = true,
                        )
                    } else {
                        BrainResponse(
                            text = text,
                            ok = true,
                            model = prefs.modelFile().name,
                            offlineBadge = true,
                        )
                    }
                }
            } catch (t: Throwable) {
                BrainResponse(
                    text = "",
                    ok = false,
                    error = "Local inference failed: ${t.message ?: t.javaClass.simpleName}",
                    offlineBadge = true,
                )
            }
        }
    }

    override fun generateStream(request: BrainRequest): Flow<String> = flow {
        val chunks = mutex.withLock {
            val eng = ensureEngineLocked()
            touch()
            val config = ConversationConfig(
                systemInstruction = request.systemInstruction
                    ?.takeIf { it.isNotBlank() }
                    ?.let { Contents.of(it) },
            )
            val conversation = eng.createConversation(config)
            try {
                val collected = mutableListOf<String>()
                conversation.sendMessageAsync(toContents(request.messages.lastOrNull())).collect { chunk ->
                    touch()
                    val text = messageText(chunk)
                    if (text.isNotEmpty()) collected += text
                }
                collected
            } finally {
                conversation.close()
            }
        }
        chunks.forEach { emit(it) }
    }.flowOn(Dispatchers.IO)

    override fun onTrimMemory(level: Int) {
        if (IdleUnloadPolicy.shouldUnloadForTrim(level)) {
            scope.launch { unload() }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) = Unit

    @Deprecated("Deprecated in Java")
    override fun onLowMemory() {
        scope.launch { unload() }
    }

    fun dispose() {
        idleJob?.cancel()
        runCatching { appContext.unregisterComponentCallbacks(this) }
        scope.launch { unload() }
    }

    private fun restartIdleWatcher() {
        idleJob?.cancel()
        idleJob = scope.launch {
            while (isActive) {
                delay(15_000L)
                if (IdleUnloadPolicy.shouldUnloadForIdle(
                        loaded = engine != null,
                        lastUsedMs = lastUsed.get(),
                        nowMs = System.currentTimeMillis(),
                        timeoutMs = prefs.idleUnloadMode.timeoutMs,
                    )
                ) {
                    unload()
                }
            }
        }
    }

    private fun touch() {
        lastUsed.set(System.currentTimeMillis())
    }

    private fun ensureEngineLocked(): Engine {
        engine?.let { return it }
        val model = prefs.modelFile()
        require(model.exists()) {
            "Local model not downloaded. Open Settings → Local On-Phone Model."
        }
        val cacheDir = appContext.cacheDir.resolve("litertlm").apply { mkdirs() }.absolutePath
        val preferGpu = prefs.backendMode == LocalBackendMode.GPU_AUTO
        fun open(backend: Backend, vision: Backend?): Engine {
            val eng = Engine(
                EngineConfig(
                    modelPath = model.absolutePath,
                    backend = backend,
                    visionBackend = vision,
                    cacheDir = cacheDir,
                ),
            )
            eng.initialize()
            return eng
        }
        val eng = try {
            open(
                backend = if (preferGpu) Backend.GPU() else Backend.CPU(),
                vision = if (preferGpu) Backend.GPU() else null,
            )
        } catch (t: Throwable) {
            if (!preferGpu) throw t
            open(backend = Backend.CPU(), vision = null)
        }
        engine = eng
        touch()
        return eng
    }

    private fun closeEngineLocked() {
        try {
            engine?.close()
        } catch (_: Throwable) {
        } finally {
            engine = null
        }
    }

    private fun toContents(msg: BrainMessage?): Contents {
        val text = msg?.text.orEmpty().ifBlank { " " }
        val imageB64 = msg?.imageBase64
        if (imageB64.isNullOrBlank()) {
            return Contents.of(text)
        }
        val bytes = runCatching { Base64.decode(imageB64, Base64.DEFAULT) }.getOrNull()
        return if (bytes != null && bytes.isNotEmpty()) {
            Contents.of(
                Content.ImageBytes(bytes),
                Content.Text(text),
            )
        } else {
            Contents.of(text)
        }
    }

    private fun messageText(message: Message): String {
        val parts = message.contents.contents
        val text = parts.mapNotNull { part ->
            (part as? Content.Text)?.text
        }.joinToString("")
        return text.ifBlank { message.toString().trim() }
    }
}
