package com.kai.assistant.standalone

/**
 * Phase-1 phone-first routing: Standalone Brain handles non-Windows work without a PC bridge.
 * Windows-only intents still need the laptop; offline yields a clean message.
 */
const val LAPTOP_OFFLINE = "Laptop is offline"

enum class PhoneRouteTarget {
    STANDALONE_BRAIN,
    PC_BRIDGE,
    LOCAL_DEVICE,
}

data class PhoneRouteDecision(
    val target: PhoneRouteTarget,
    val message: String? = null,
)

/**
 * Pure function so unit tests need no Android runtime.
 */
fun resolvePhoneFirstRoute(
    standalonePhoneMode: Boolean,
    windowsOnly: Boolean,
    laptopReachable: Boolean,
    hasStandaloneBrain: Boolean,
): PhoneRouteDecision {
    if (windowsOnly) {
        return if (laptopReachable) {
            PhoneRouteDecision(PhoneRouteTarget.PC_BRIDGE)
        } else {
            PhoneRouteDecision(PhoneRouteTarget.PC_BRIDGE, message = LAPTOP_OFFLINE)
        }
    }
    if (standalonePhoneMode && hasStandaloneBrain) {
        return PhoneRouteDecision(PhoneRouteTarget.STANDALONE_BRAIN)
    }
    if (standalonePhoneMode && !hasStandaloneBrain) {
        // Stay on-phone for device work; chat will surface key-missing errors from Gemini client.
        return PhoneRouteDecision(PhoneRouteTarget.STANDALONE_BRAIN)
    }
    return if (laptopReachable) {
        PhoneRouteDecision(PhoneRouteTarget.PC_BRIDGE)
    } else {
        PhoneRouteDecision(PhoneRouteTarget.LOCAL_DEVICE, message = LAPTOP_OFFLINE)
    }
}

fun isWindowsOnlyIntent(label: String): Boolean {
    val t = label.lowercase()
    return t.contains("arena hub") ||
        t.contains("arenahub") ||
        t.contains("windows only") ||
        t.contains("pc bridge") ||
        t.contains("desktop file") ||
        t.contains("powershell") ||
        t.startsWith("win:")
}
