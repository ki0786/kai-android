package com.kai.assistant.uiagent.service

import com.kai.assistant.uiagent.UiNodeSnapshot
import com.kai.assistant.uiagent.UiTreeJson
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/**
 * Prunes and redacts an accessibility tree into compact JSON for the planner.
 * Password fields and UPI/PIN values are never emitted in clear text.
 */
object UiTreeSerializer {
    const val MAX_DEPTH = 12
    const val MAX_NODES = 80
    const val MAX_TEXT_LEN = 120

    private val sensitiveText = Regex(
        """\b(upi|pin|otp|cvv|password|passwd|passcode|one[\s-]?time|verification\s+code)\b""",
        RegexOption.IGNORE_CASE,
    )

    private val noisyClass = Regex(
        """(ViewGroup|FrameLayout|LinearLayout|RelativeLayout|ConstraintLayout|""" +
            """CoordinatorLayout|RecyclerView|ScrollView|NestedScrollView|ViewPager)""" +
            """(\$|$)""",
        RegexOption.IGNORE_CASE,
    )

    fun serialize(
        root: UiNodeSnapshot?,
        appLabel: String? = null,
        packageName: String? = null,
    ): UiTreeJson {
        if (root == null) {
            return UiTreeJson(
                packageName = packageName,
                appLabel = appLabel,
                nodeCount = 0,
                pruned = 0,
                redacted = 0,
                json = """{"package":${jsonString(packageName)},"nodes":[]}""",
                contentHash = sha1("empty"),
            )
        }
        val counter = Counter()
        val nodes = JSONArray()
        walk(root, depth = 0, out = nodes, counter = counter)
        val payload = JSONObject()
            .put("package", packageName ?: root.packageName)
            .put("app", appLabel)
            .put("nodes", nodes)
        val json = payload.toString()
        return UiTreeJson(
            packageName = packageName ?: root.packageName,
            appLabel = appLabel,
            nodeCount = counter.kept,
            pruned = counter.pruned,
            redacted = counter.redacted,
            json = json,
            contentHash = sha1(json),
        )
    }

    private fun walk(
        node: UiNodeSnapshot,
        depth: Int,
        out: JSONArray,
        counter: Counter,
    ) {
        if (depth > MAX_DEPTH || counter.kept >= MAX_NODES) {
            counter.pruned++
            return
        }
        val useful = isUseful(node)
        if (!useful) {
            counter.pruned++
            node.children.forEach { walk(it, depth + 1, out, counter) }
            return
        }
        val obj = JSONObject()
        obj.put("id", node.id)
        node.className?.substringAfterLast('.')?.takeIf { it.isNotBlank() }?.let { obj.put("cls", it) }
        node.viewId?.substringAfterLast('/')?.takeIf { it.isNotBlank() }?.let { obj.put("rid", it) }
        putText(obj, "text", node.text, node.password, counter)
        putText(obj, "desc", node.contentDescription, node.password, counter)
        if (node.clickable) obj.put("click", true)
        if (node.editable) obj.put("edit", true)
        if (node.scrollable) obj.put("scroll", true)
        if (node.password) obj.put("pwd", true)
        if (node.checked != null) obj.put("checked", node.checked)
        if (!node.enabled) obj.put("enabled", false)
        node.bounds?.let { obj.put("bounds", it) }
        out.put(obj)
        counter.kept++
        node.children.forEach { walk(it, depth + 1, out, counter) }
    }

    private fun putText(
        obj: JSONObject,
        key: String,
        value: String?,
        password: Boolean,
        counter: Counter,
    ) {
        if (value.isNullOrBlank()) return
        val redacted = when {
            password -> {
                counter.redacted++
                "[REDACTED_PASSWORD]"
            }
            sensitiveText.containsMatchIn(value) || looksLikeSecret(value) -> {
                counter.redacted++
                "[REDACTED_SENSITIVE]"
            }
            else -> value.take(MAX_TEXT_LEN)
        }
        obj.put(key, redacted)
    }

    private fun looksLikeSecret(value: String): Boolean {
        val trimmed = value.trim()
        if (trimmed.length in 4..8 && trimmed.all { it.isDigit() }) return true
        if (Regex("""^\d{4,6}$""").matches(trimmed)) return true
        if (Regex("""^[a-zA-Z0-9.\-_]{2,}@[a-zA-Z0-9.\-_]+$""").matches(trimmed) &&
            trimmed.contains("upi", ignoreCase = true)
        ) {
            return true
        }
        return false
    }

    private fun isUseful(node: UiNodeSnapshot): Boolean {
        if (node.clickable || node.editable || node.scrollable || node.password) return true
        if (!node.text.isNullOrBlank() || !node.contentDescription.isNullOrBlank()) return true
        if (!node.viewId.isNullOrBlank()) return true
        val simple = node.className?.substringAfterLast('.') ?: return false
        return !noisyClass.containsMatchIn(simple)
    }

    private fun jsonString(value: String?): String =
        if (value == null) "null" else JSONObject.quote(value)

    private fun sha1(value: String): String {
        val digest = MessageDigest.getInstance("SHA-1").digest(value.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    private class Counter {
        var kept: Int = 0
        var pruned: Int = 0
        var redacted: Int = 0
    }
}
