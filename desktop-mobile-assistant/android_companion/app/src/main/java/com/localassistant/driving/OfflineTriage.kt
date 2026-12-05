package com.localassistant.driving

object OfflineTriage {
    private val urgent = Regex("\\b(?:urgent|emergency|hospital|accident|police|call\\s+immediately|stuck|fire)\\b", RegexOption.IGNORE_CASE)
    private val otp = Regex("\\b(?:otp|one[ -]time (?:password|passcode|code)|verification code|security code)\\b", RegexOption.IGNORE_CASE)
    private val promo = Regex("\\b(?:unsubscribe|promotional offer|limited time offer|special discount|sale ends)\\b", RegexOption.IGNORE_CASE)
    fun classify(number: String, text: String, recent: Boolean, vips: List<String>): Pair<String, String> {
        val urgency = when {
            number.isNotEmpty() && number in vips -> "urgent"
            urgent.containsMatchIn(text) -> "urgent"
            recent -> "urgent"
            otp.containsMatchIn(text) -> "info"
            promo.containsMatchIn(text) -> "spam"
            else -> "normal"
        }
        val summary = if (otp.containsMatchIn(text)) "Verification code received" else text.replace(Regex("[\\p{Cntrl}]+"), " ").trim().split(Regex("\\s+")).take(22).joinToString(" ").take(300).ifBlank { "New message" }
        return urgency to summary
    }
}
