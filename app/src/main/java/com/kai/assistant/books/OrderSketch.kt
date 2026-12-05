package com.kai.assistant.books

/**
 * A sketch stored in the books file. Each stroke is a colour (or "eraser") and points "x,y x,y".
 * Nothing is uploaded.
 */
object OrderSketch {
    fun encode(strokes: List<Pair<String, String>>): String =
        strokes.mapNotNull { (color, points) ->
            val ink = color.trim()
            val path = points.trim()
            if (ink.isEmpty() || path.isEmpty()) null else "$ink:$path"
        }.joinToString("|")

    fun decode(raw: String): List<Pair<String, String>> =
        raw.split('|').mapNotNull { part ->
            val split = part.indexOf(':')
            if (split <= 0 || split == part.lastIndex) null
            else part.substring(0, split) to part.substring(split + 1)
        }
}
