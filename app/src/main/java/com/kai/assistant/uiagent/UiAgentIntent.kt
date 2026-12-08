package com.kai.assistant.uiagent

/**
 * Rule-based matcher for phone-wide UI Agent utterances and compound Driving/Reels goals.
 */
object UiAgentIntent {
    private val readSummarize = Regex(
        """\b(read\s+(?:and\s+)?summarize(?:\s+(this\s+)?(screen|page|chat))?|""" +
            """summarize\s+(this\s+)?(screen|page|chat|messages?|thread)|""" +
            """summary\s+of\s+(this\s+)?(screen|page|chat))\b""",
        RegexOption.IGNORE_CASE,
    )

    private val reelsVault = Regex(
        """\b((save|add|store)\s+(this\s+)?(reel|video|link|post)\s+(to\s+)?(reels?\s+)?vault|""" +
            """save\s+to\s+reels?\s+vault|reels?\s+vault\s+(this|save))\b""",
        RegexOption.IGNORE_CASE,
    )

    private val driving = Regex(
        """\b((enable|turn\s+on|start|activate)\s+(driving\s+mode|drive\s+mode)|driving\s+mode\s+on)\b""",
        RegexOption.IGNORE_CASE,
    )

    private val crossApp = Regex(
        """\b((open|go\s+to|launch)\s+.+\s+and\s+(tap|click|type|find|scroll|send|post|like|follow)|""" +
            """(use|with)\s+(the\s+)?ui\s+agent|phone[- ]wide|across\s+apps?|""" +
            """on\s+(whatsapp|instagram|youtube|chrome|maps|settings)\s+.{0,40}\b(tap|click|open|find|type))\b""",
        RegexOption.IGNORE_CASE,
    )

    private val explicitUiAgent = Regex(
        """\b(ui\s+agent|phone[- ]wide\s+agent|control\s+(the\s+)?(phone|screen)|automate\s+(this|the\s+screen))\b""",
        RegexOption.IGNORE_CASE,
    )

    data class Match(
        val goal: String,
        val mode: UiAgentMode,
        val spokenLabel: String,
        val compoundParts: List<UiAgentMode> = emptyList(),
    )

    fun match(utterance: String): Match? {
        val text = utterance.trim()
        if (text.isBlank()) return null
        val lower = text.lowercase()

        val wantsDriving = driving.containsMatchIn(lower)
        val wantsReels = reelsVault.containsMatchIn(lower)
        val wantsRead = readSummarize.containsMatchIn(lower)

        // Compound: Driving Mode + Reels Vault in one utterance.
        if (wantsDriving && wantsReels) {
            return Match(
                goal = text,
                mode = UiAgentMode.General,
                spokenLabel = "Driving Mode and Reels Vault",
                compoundParts = listOf(UiAgentMode.General, UiAgentMode.ReelsVault),
            )
        }
        if (wantsDriving && (crossApp.containsMatchIn(lower) || explicitUiAgent.containsMatchIn(lower))) {
            return Match(
                goal = text,
                mode = UiAgentMode.General,
                spokenLabel = "UI Agent with Driving Mode",
                compoundParts = listOf(UiAgentMode.General),
            )
        }
        if (wantsReels) {
            return Match(
                goal = text,
                mode = UiAgentMode.ReelsVault,
                spokenLabel = "Saving to Reels Vault",
            )
        }
        if (wantsRead) {
            return Match(
                goal = text,
                mode = UiAgentMode.ReadAndSummarize,
                spokenLabel = "Reading the screen",
            )
        }
        if (wantsDriving) {
            // Pure driving-mode enable still goes through kai_internal via a tiny general run.
            return Match(
                goal = "enable_driving_mode",
                mode = UiAgentMode.General,
                spokenLabel = "Enabling Driving Mode",
            )
        }
        if (explicitUiAgent.containsMatchIn(lower) || crossApp.containsMatchIn(lower)) {
            return Match(
                goal = text,
                mode = UiAgentMode.General,
                spokenLabel = "Running UI Agent",
            )
        }
        return null
    }
}
