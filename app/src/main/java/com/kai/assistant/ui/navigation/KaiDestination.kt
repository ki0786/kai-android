package com.kai.assistant.ui.navigation

sealed class KaiDestination(val route: String) {
    data object Home : KaiDestination("home")
    data object Voice : KaiDestination("voice")
    data object Chat : KaiDestination("chat")
    data object Settings : KaiDestination("settings")
    data object EnquiryInbox : KaiDestination("enquiry_inbox")
    data object BusinessInfo : KaiDestination("business_info")
    data object Books : KaiDestination("books")
    data object Business : KaiDestination("business")
    data object UltimateHub : KaiDestination("ultimate_hub")
    data object Driving : KaiDestination("driving")
}
