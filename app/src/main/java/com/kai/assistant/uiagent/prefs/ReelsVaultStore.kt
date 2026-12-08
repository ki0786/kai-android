package com.kai.assistant.uiagent.prefs

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * On-device Reels Vault metadata. Personal only — never touches kai_books.json / biz_*.
 */
class ReelsVaultStore(context: Context) {
    private val dir = File(context.applicationContext.filesDir, "kai_reels_vault").also { it.mkdirs() }
    private val file = File(dir, "entries.json")

    data class Entry(
        val id: String,
        val url: String,
        val title: String,
        val source: String,
        val note: String,
        val savedAtMs: Long,
    )

    fun save(
        url: String,
        title: String = "",
        source: String = "ui_agent",
        note: String = "",
    ): Entry {
        val entry = Entry(
            id = UUID.randomUUID().toString().take(8),
            url = url.trim(),
            title = title.trim(),
            source = source.trim().ifBlank { "ui_agent" },
            note = note.trim().take(1_000),
            savedAtMs = System.currentTimeMillis(),
        )
        val arr = loadArray()
        val next = JSONArray()
        next.put(entryToJson(entry))
        for (i in 0 until minOf(arr.length(), 199)) {
            next.put(arr.getJSONObject(i))
        }
        file.writeText(next.toString())
        return entry
    }

    fun list(): List<Entry> {
        val arr = loadArray()
        return buildList {
            for (i in 0 until arr.length()) {
                runCatching { entryFromJson(arr.getJSONObject(i)) }.getOrNull()?.let { add(it) }
            }
        }
    }

    private fun loadArray(): JSONArray {
        if (!file.exists()) return JSONArray()
        return try {
            JSONArray(file.readText())
        } catch (_: Exception) {
            JSONArray()
        }
    }

    private fun entryToJson(entry: Entry): JSONObject = JSONObject()
        .put("id", entry.id)
        .put("url", entry.url)
        .put("title", entry.title)
        .put("source", entry.source)
        .put("note", entry.note)
        .put("savedAtMs", entry.savedAtMs)

    private fun entryFromJson(obj: JSONObject): Entry = Entry(
        id = obj.optString("id"),
        url = obj.optString("url"),
        title = obj.optString("title"),
        source = obj.optString("source"),
        note = obj.optString("note"),
        savedAtMs = obj.optLong("savedAtMs"),
    )
}
