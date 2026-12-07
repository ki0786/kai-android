package com.kai.assistant.arenahub

/**
 * Creative build/video/image/research → Arena Hub.
 * Local phone + KGN books stay higher priority via [com.kai.assistant.tools.LocalIntentRouter]
 * matching those first; this only runs when they miss.
 */
data class ArenaHubLaunchSpec(
    val idea: String,
    val modality: ArenaModality,
    val spokenLabel: String,
)

fun matchArenaHubIntent(utterance: String): ArenaHubLaunchSpec? {
    val spoken = utterance.trim().replace(Regex("\\s+"), " ")
    if (spoken.isBlank()) return null
    val text = spoken.lowercase()
        .replace(Regex("""^(?:hey\s+kai|okay|ok|please|kai)[\s,]+"""), "")
        .trim()
    if (text.isBlank()) return null

    // Explicit Arena Hub phrasing.
    Regex(
        """^(?:use\s+)?(?:the\s+)?arena(?:\s+hub)?(?:\s+to)?\s+(.+)$""",
    ).find(text)?.let { match ->
        val rest = match.groupValues[1].trim()
        if (rest.isBlank()) return null
        val modality = inferModality(rest)
        return ArenaHubLaunchSpec(
            idea = originalIdea(spoken, rest),
            modality = modality,
            spokenLabel = spokenLaunchLabel(modality),
        )
    }

    Regex(
        """^(?:launch|start|open)\s+(?:an?\s+)?arena(?:\s+hub)?(?:\s+job)?(?:\s+for)?\s+(.+)$""",
    ).find(text)?.let { match ->
        val rest = match.groupValues[1].trim()
        if (rest.length < 3) return null
        val modality = inferModality(rest)
        return ArenaHubLaunchSpec(
            idea = originalIdea(spoken, rest),
            modality = modality,
            spokenLabel = spokenLaunchLabel(modality),
        )
    }

    // Research → create / deep research for a buildable artifact.
    Regex(
        """^(?:research(?:\s+and)?(?:\s+then)?\s+(?:build|create|make|generate|design)|""" +
            """deep\s+research(?:\s+(?:and\s+)?(?:build|create|make))?)\s+(.+)$""",
    ).find(text)?.let { match ->
        val rest = match.groupValues[1].trim()
        if (rest.length < 3) return null
        return ArenaHubLaunchSpec(
            idea = originalIdea(spoken, text),
            modality = inferModality(rest),
            spokenLabel = spokenLaunchLabel(ArenaModality.Auto),
        )
    }

    // Build / create app or game.
    Regex(
        """^(?:build|create|make|generate|design|spin\s+up|whip\s+up)\s+""" +
            """(?:me\s+)?(?:an?\s+)?(?:(?:simple|quick|small|new)\s+)?""" +
            """(app|application|game|playable|website|web\s*app|web\s*site|landing\s*page)""" +
            """(?:\s+(?:for|about|that|which|to|of)\s+|\s+)(.+)$""" +
            """|^(?:build|create|make|generate|design)\s+(?:me\s+)?(.+?)\s+""" +
            """(app|application|game|playable|website|web\s*app)$""",
    ).find(text)?.let { match ->
        val idea = listOf(match.groupValues.getOrNull(2), match.groupValues.getOrNull(3))
            .firstOrNull { !it.isNullOrBlank() }
            ?.trim()
            .orEmpty()
        if (idea.length < 3) return null
        if (looksLikePhoneNoise(idea)) return null
        return ArenaHubLaunchSpec(
            idea = originalIdea(spoken, idea),
            modality = ArenaModality.App,
            spokenLabel = spokenLaunchLabel(ArenaModality.App),
        )
    }

    // Video.
    Regex(
        """^(?:build|create|make|generate|render|produce)\s+""" +
            """(?:me\s+)?(?:an?\s+)?(?:(?:short|quick|new)\s+)?""" +
            """(video|clip|reel|mp4|animation)""" +
            """(?:\s+(?:for|about|of|on|that)\s+|\s+)(.+)$""",
    ).find(text)?.let { match ->
        val idea = match.groupValues[2].trim()
        if (idea.length < 3 || looksLikePhoneNoise(idea)) return null
        return ArenaHubLaunchSpec(
            idea = originalIdea(spoken, idea),
            modality = ArenaModality.Video,
            spokenLabel = spokenLaunchLabel(ArenaModality.Video),
        )
    }

    // Image.
    Regex(
        """^(?:build|create|make|generate|draw|design)\s+""" +
            """(?:me\s+)?(?:an?\s+)?(?:(?:new|quick)\s+)?""" +
            """(image|picture|photo|illustration|poster|thumbnail)""" +
            """(?:\s+(?:for|about|of|on|that)\s+|\s+)(.+)$""",
    ).find(text)?.let { match ->
        val idea = match.groupValues[2].trim()
        if (idea.length < 3 || looksLikePhoneNoise(idea)) return null
        return ArenaHubLaunchSpec(
            idea = originalIdea(spoken, idea),
            modality = ArenaModality.Image,
            spokenLabel = spokenLaunchLabel(ArenaModality.Image),
        )
    }

    // Text artifact (copy / script) via Arena — keep narrow so chat still handles prose asks.
    Regex(
        """^(?:write|generate|create)\s+(?:me\s+)?(?:an?\s+)?""" +
            """(?:arena\s+)?(script|copy|caption\s+set|product\s+description)""" +
            """(?:\s+(?:for|about|of)\s+|\s+)(.+)$""",
    ).find(text)?.let { match ->
        val idea = match.groupValues[2].trim()
        if (idea.length < 3) return null
        return ArenaHubLaunchSpec(
            idea = originalIdea(spoken, idea),
            modality = ArenaModality.Text,
            spokenLabel = spokenLaunchLabel(ArenaModality.Text),
        )
    }

    return null
}

private fun inferModality(text: String): ArenaModality {
    val t = text.lowercase()
    return when {
        Regex("""\b(video|clip|reel|mp4|animation)\b""").containsMatchIn(t) -> ArenaModality.Video
        Regex("""\b(image|picture|photo|illustration|poster|thumbnail)\b""").containsMatchIn(t) ->
            ArenaModality.Image
        Regex("""\b(app|game|playable|website|web\s*app|landing\s*page)\b""").containsMatchIn(t) ->
            ArenaModality.App
        Regex("""\b(script|copy|caption|description)\b""").containsMatchIn(t) -> ArenaModality.Text
        else -> ArenaModality.Auto
    }
}

private fun spokenLaunchLabel(modality: ArenaModality): String = when (modality) {
    ArenaModality.App -> "Launching Arena Hub for an app"
    ArenaModality.Video -> "Launching Arena Hub for a video"
    ArenaModality.Image -> "Launching Arena Hub for an image"
    ArenaModality.Text -> "Launching Arena Hub for text"
    ArenaModality.Auto -> "Launching Arena Hub"
}

private fun looksLikePhoneNoise(idea: String): Boolean {
    val t = idea.lowercase()
    return Regex(
        """\b(flashlight|torch|wifi|wi-fi|bluetooth|alarm|timer|volume|silent|unmute|""" +
            """brightness|camera|screenshot|whatsapp|call|message|sms|reminder)\b""",
    ).containsMatchIn(t)
}

/** Prefer the user's original casing when the lowered span is unique. */
private fun originalIdea(spoken: String, loweredIdea: String): String {
    val needle = loweredIdea.trim()
    if (needle.isEmpty()) return spoken.trim()
    val index = spoken.lowercase().lastIndexOf(needle.lowercase())
    if (index < 0) return needle
    return spoken.substring(index, index + needle.length).trim()
}
