package com.kai.assistant.standalone.evolution.forge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class JavaScriptSandboxTest {
    private val sandbox = JavaScriptSandbox(timeoutMs = 5_000)

    @Test
    fun runScriptReturnsJson() {
        val result = sandbox.runScript(
            """
            function run(input) {
              return { sum: input.a + input.b };
            }
            """.trimIndent(),
            """{"a":2,"b":3}""",
        )
        assertTrue(result.ok)
        assertTrue(result.outputJson.contains("5"))
    }

    @Test
    fun runTestsPassesMatchingCases() {
        val script = """
            function run(input) { return { n: input.x * 2 }; }
        """.trimIndent()
        val tests = """
            var cases = [
              { name: "double", input: { x: 4 }, expected: { n: 8 } }
            ];
        """.trimIndent()
        val results = sandbox.runTests(script, tests)
        assertEquals(1, results.size)
        assertTrue(results[0].passed)
    }

    @Test
    fun runTestsFailsOnMismatch() {
        val script = """
            function run(input) { return { n: 1 }; }
        """.trimIndent()
        val tests = """
            var cases = [
              { name: "bad", input: { x: 1 }, expected: { n: 2 } }
            ];
        """.trimIndent()
        val results = sandbox.runTests(script, tests)
        assertFalse(results[0].passed)
    }

    @Test
    fun javaAccessBlocked() {
        val result = sandbox.runScript(
            """
            function run(input) {
              return java.lang.System.getProperty("user.home");
            }
            """.trimIndent(),
            "{}",
        )
        assertFalse(result.ok)
    }
}
