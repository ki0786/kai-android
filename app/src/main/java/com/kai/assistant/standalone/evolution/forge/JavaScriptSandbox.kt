package com.kai.assistant.standalone.evolution.forge

import org.mozilla.javascript.Context
import org.mozilla.javascript.ContextFactory
import org.mozilla.javascript.Scriptable
import org.mozilla.javascript.ScriptableObject
import org.mozilla.javascript.WrappedException
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Isolated Rhino JS runner for skill scripts.
 * Blocks Java package access via ClassShutter; no network/file host APIs injected.
 */
class JavaScriptSandbox(
    private val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
) {
    fun runScript(scriptJs: String, inputJson: String): SkillRunResult {
        return execute(timeoutMs) {
            withContext { cx, scope ->
                cx.evaluateString(scope, scriptJs, "script.js", 1, null)
                val runFn = ScriptableObject.getProperty(scope, "run")
                if (runFn !is org.mozilla.javascript.Function) {
                    return@withContext SkillRunResult(ok = false, error = "script.js must define function run(input)")
                }
                val inputObj = parseJson(cx, scope, inputJson)
                val raw = runFn.call(cx, scope, scope, arrayOf(inputObj))
                val out = stringifyJson(cx, scope, raw)
                SkillRunResult(ok = true, outputJson = out)
            }
        }
    }

    /**
     * Loads script.js then test.js. test.js must define `cases` as an array of
     * `{ name?, input, expected }` objects. Compares JSON-normalized equality.
     */
    fun runTests(scriptJs: String, testJs: String): List<SkillTestResult> {
        val outcome = executeOutcome(timeoutMs) {
            withContext { cx, scope ->
                cx.evaluateString(scope, scriptJs, "script.js", 1, null)
                cx.evaluateString(scope, testJs, "test.js", 1, null)
                val runFn = ScriptableObject.getProperty(scope, "run")
                if (runFn !is org.mozilla.javascript.Function) {
                    return@withContext listOf(
                        SkillTestResult(false, "load", "script.js must define function run(input)"),
                    )
                }
                val casesProp = ScriptableObject.getProperty(scope, "cases")
                if (casesProp !is Scriptable) {
                    return@withContext listOf(
                        SkillTestResult(false, "load", "test.js must define array cases = [{input, expected}, ...]"),
                    )
                }
                val length = ScriptableObject.getProperty(casesProp, "length")
                val n = when (length) {
                    is Number -> length.toInt()
                    else -> 0
                }
                if (n <= 0) {
                    return@withContext listOf(SkillTestResult(false, "load", "cases array is empty"))
                }
                val results = mutableListOf<SkillTestResult>()
                for (i in 0 until n) {
                    val caseObj = ScriptableObject.getProperty(casesProp, i)
                    if (caseObj !is Scriptable) {
                        results += SkillTestResult(false, "case-$i", "invalid case object")
                        continue
                    }
                    val name = ScriptableObject.getProperty(caseObj, "name")?.toString()?.takeIf { it != "undefined" }
                        ?: "case-$i"
                    val input = ScriptableObject.getProperty(caseObj, "input")
                    val expected = ScriptableObject.getProperty(caseObj, "expected")
                    try {
                        val raw = runFn.call(cx, scope, scope, arrayOf(input))
                        val actualJson = stringifyJson(cx, scope, raw)
                        val expectedJson = stringifyJson(cx, scope, expected)
                        if (jsonEquals(actualJson, expectedJson)) {
                            results += SkillTestResult(true, name, "ok", actualJson)
                        } else {
                            results += SkillTestResult(
                                false,
                                name,
                                "expected $expectedJson but got $actualJson",
                                actualJson,
                            )
                        }
                    } catch (t: Throwable) {
                        val msg = unwrap(t)
                        results += SkillTestResult(false, name, msg)
                    }
                }
                results
            }
        }
        return when (outcome) {
            is SandboxOutcome.Ok -> outcome.value
            is SandboxOutcome.Err -> listOf(SkillTestResult(false, "sandbox", outcome.error))
        }
    }

    private sealed class SandboxOutcome<out T> {
        data class Ok<T>(val value: T) : SandboxOutcome<T>()
        data class Err(val error: String) : SandboxOutcome<Nothing>()
    }

    private fun execute(timeoutMs: Long, block: () -> SkillRunResult): SkillRunResult {
        return when (val outcome = executeOutcome(timeoutMs, block)) {
            is SandboxOutcome.Ok -> outcome.value
            is SandboxOutcome.Err -> SkillRunResult(ok = false, error = outcome.error)
        }
    }

    private fun <T> executeOutcome(timeoutMs: Long, block: () -> T): SandboxOutcome<T> {
        val executor = Executors.newSingleThreadExecutor()
        return try {
            val future = executor.submit(Callable {
                try {
                    SandboxOutcome.Ok(block())
                } catch (t: Throwable) {
                    SandboxOutcome.Err(unwrap(t))
                }
            })
            try {
                future.get(timeoutMs, TimeUnit.MILLISECONDS)
            } catch (_: TimeoutException) {
                future.cancel(true)
                SandboxOutcome.Err("script timed out after ${timeoutMs}ms")
            } catch (t: Throwable) {
                SandboxOutcome.Err(unwrap(t))
            }
        } finally {
            executor.shutdownNow()
        }
    }

    private fun <T> withContext(block: (Context, Scriptable) -> T): T {
        val cx = SECURE_FACTORY.enterContext()
        try {
            cx.optimizationLevel = -1
            cx.languageVersion = Context.VERSION_ES6
            val scope = cx.initSafeStandardObjects()
            return block(cx, scope)
        } finally {
            Context.exit()
        }
    }

    private fun parseJson(cx: Context, scope: Scriptable, json: String): Any? {
        val jsonObj = ScriptableObject.getProperty(scope, "JSON") as Scriptable
        val parse = ScriptableObject.getProperty(jsonObj, "parse") as org.mozilla.javascript.Function
        return parse.call(cx, scope, jsonObj, arrayOf(json))
    }

    private fun stringifyJson(cx: Context, scope: Scriptable, value: Any?): String {
        if (value == null || value == Context.getUndefinedValue()) return "null"
        val jsonObj = ScriptableObject.getProperty(scope, "JSON") as Scriptable
        val stringify = ScriptableObject.getProperty(jsonObj, "stringify") as org.mozilla.javascript.Function
        val raw = stringify.call(cx, scope, jsonObj, arrayOf(value))
        return Context.toString(raw)
    }

    private fun jsonEquals(left: String, right: String): Boolean {
        val a = left.trim()
        val b = right.trim()
        if (a == b) return true
        return try {
            deepEquals(org.json.JSONObject(a), org.json.JSONObject(b))
        } catch (_: Throwable) {
            try {
                deepEquals(org.json.JSONArray(a), org.json.JSONArray(b))
            } catch (_: Throwable) {
                false
            }
        }
    }

    private fun deepEquals(left: Any?, right: Any?): Boolean {
        if (left === right) return true
        if (left is org.json.JSONObject && right is org.json.JSONObject) {
            if (left.length() != right.length()) return false
            val keys = left.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                if (!right.has(key)) return false
                if (!deepEquals(left.get(key), right.get(key))) return false
            }
            return true
        }
        if (left is org.json.JSONArray && right is org.json.JSONArray) {
            if (left.length() != right.length()) return false
            for (i in 0 until left.length()) {
                if (!deepEquals(left.get(i), right.get(i))) return false
            }
            return true
        }
        if (left is Number && right is Number) {
            return left.toDouble() == right.toDouble()
        }
        return left == right
    }

    private fun unwrap(t: Throwable): String {
        val root = when (t) {
            is WrappedException -> t.wrappedException ?: t
            else -> t.cause ?: t
        }
        return root.message?.take(400) ?: root.javaClass.simpleName
    }

    companion object {
        const val DEFAULT_TIMEOUT_MS = 3_000L

        private val SECURE_FACTORY = object : ContextFactory() {
            override fun hasFeature(cx: Context, featureIndex: Int): Boolean {
                if (featureIndex == Context.FEATURE_ENABLE_JAVA_MAP_ACCESS) return false
                return super.hasFeature(cx, featureIndex)
            }

            override fun observeInstructionCount(cx: Context, instructionCount: Int) {
                if (Thread.currentThread().isInterrupted) {
                    throw TimeoutException("sandbox interrupted")
                }
            }

            override fun makeContext(): Context {
                val cx = super.makeContext()
                cx.instructionObserverThreshold = 10_000
                cx.setClassShutter { false }
                return cx
            }
        }
    }
}
