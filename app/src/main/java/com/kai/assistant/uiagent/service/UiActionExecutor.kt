package com.kai.assistant.uiagent.service

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import com.kai.assistant.driving.DrivingForegroundService
import com.kai.assistant.uiagent.ActionResult
import com.kai.assistant.uiagent.UiAgentAction
import com.kai.assistant.uiagent.prefs.ReelsVaultStore
import kotlinx.coroutines.delay

/**
 * Executes planner actions against [KaiAccessibilityService].
 * Sensitive clicks are gated by [com.kai.assistant.uiagent.safety.SafetyGate] before this runs.
 */
class UiActionExecutor(
    private val context: Context,
    private val serviceProvider: () -> KaiAccessibilityService? = { KaiAccessibilityService.instance },
    private val reelsVault: ReelsVaultStore = ReelsVaultStore(context),
    private val speak: (String) -> Unit = {},
) {
    suspend fun execute(action: UiAgentAction): ActionResult {
        return when (action) {
            is UiAgentAction.Click -> click(action.nodeId, action.label)
            is UiAgentAction.Type -> type(action.nodeId, action.text)
            is UiAgentAction.Scroll -> scroll(action.direction, action.nodeId)
            UiAgentAction.Back -> global(AccessibilityService.GLOBAL_ACTION_BACK, "Back")
            UiAgentAction.Home -> global(AccessibilityService.GLOBAL_ACTION_HOME, "Home")
            UiAgentAction.Recents -> global(AccessibilityService.GLOBAL_ACTION_RECENTS, "Recents")
            is UiAgentAction.Wait -> {
                delay(action.millis.coerceIn(100L, 5_000L))
                ActionResult(true, "Waited ${action.millis}ms")
            }
            is UiAgentAction.OpenApp -> openApp(action.appName, action.packageName)
            is UiAgentAction.KaiInternal -> kaiInternal(action.name, action.args)
            is UiAgentAction.Done -> ActionResult(true, action.summary.ifBlank { "Done" })
            is UiAgentAction.Fail -> ActionResult(false, action.reason)
        }
    }

    private fun click(nodeId: String, label: String): ActionResult {
        val service = serviceProvider()
            ?: return ActionResult(false, "UI Agent accessibility is off")
        val node = service.findNodeByAgentId(nodeId)
            ?: return ActionResult(false, "Node $nodeId not found")
        return try {
            val ok = clickNode(node)
            ActionResult(ok, if (ok) "Clicked ${label.ifBlank { nodeId }}" else "Click failed on $nodeId")
        } finally {
            node.recycle()
        }
    }

    private fun type(nodeId: String, text: String): ActionResult {
        val service = serviceProvider()
            ?: return ActionResult(false, "UI Agent accessibility is off")
        val node = service.findNodeByAgentId(nodeId)
            ?: return ActionResult(false, "Node $nodeId not found")
        return try {
            node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            val ok = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            ActionResult(ok, if (ok) "Typed into $nodeId" else "Type failed on $nodeId")
        } finally {
            node.recycle()
        }
    }

    private fun scroll(direction: String, nodeId: String?): ActionResult {
        val service = serviceProvider()
            ?: return ActionResult(false, "UI Agent accessibility is off")
        val forward = direction.equals("forward", ignoreCase = true) ||
            direction.equals("down", ignoreCase = true) ||
            direction.equals("right", ignoreCase = true)
        val action = if (forward) {
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        } else {
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        }
        val node = if (nodeId != null) {
            service.findNodeByAgentId(nodeId)
        } else {
            service.findScrollable()
        } ?: return ActionResult(false, "No scrollable node")
        return try {
            val ok = node.performAction(action)
            ActionResult(ok, if (ok) "Scrolled $direction" else "Scroll failed")
        } finally {
            node.recycle()
        }
    }

    private fun global(action: Int, label: String): ActionResult {
        val service = serviceProvider()
            ?: return ActionResult(false, "UI Agent accessibility is off")
        val ok = service.performGlobalAction(action)
        return ActionResult(ok, if (ok) label else "$label failed")
    }

    private fun openApp(appName: String, packageName: String?): ActionResult {
        val pm = context.packageManager
        if (!packageName.isNullOrBlank()) {
            val launch = pm.getLaunchIntentForPackage(packageName)
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(launch)
                return ActionResult(true, "Opened $packageName")
            }
        }
        val needle = appName.trim().lowercase()
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val matches = pm.queryIntentActivities(intent, 0).filter { info ->
            val label = info.loadLabel(pm).toString().lowercase()
            label == needle || label.contains(needle) || needle.contains(label)
        }
        val pick = matches.firstOrNull()
            ?: return ActionResult(false, "App not found: $appName")
        val launch = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .setClassName(pick.activityInfo.packageName, pick.activityInfo.name)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(launch)
        return ActionResult(true, "Opened ${pick.loadLabel(pm)}")
    }

    private fun kaiInternal(name: String, args: Map<String, String>): ActionResult {
        return when (name.trim().lowercase()) {
            "enable_driving_mode" -> {
                val ok = DrivingForegroundService.turnOn(context)
                ActionResult(ok, if (ok) "Driving Mode enabled" else "Could not enable Driving Mode")
            }
            "disable_driving_mode" -> {
                DrivingForegroundService.turnOff(context)
                ActionResult(true, "Driving Mode disabled")
            }
            "save_to_reels_vault" -> {
                val url = args["url"].orEmpty().ifBlank { args["link"].orEmpty() }
                val title = args["title"].orEmpty()
                val source = args["source"].orEmpty().ifBlank { "ui_agent" }
                if (url.isBlank() && title.isBlank()) {
                    // Capture whatever text is visible as a vault note.
                    val service = serviceProvider()
                    val tree = service?.captureTree()
                    val snippet = tree?.json?.take(400).orEmpty()
                    val entry = reelsVault.save(
                        url = "",
                        title = title.ifBlank { "Screen capture" },
                        source = source,
                        note = snippet,
                    )
                    return ActionResult(true, "Saved to Reels Vault (${entry.id})")
                }
                val entry = reelsVault.save(url = url, title = title, source = source)
                ActionResult(true, "Saved to Reels Vault (${entry.id})")
            }
            "speak_summary" -> {
                val summary = args["summary"].orEmpty().ifBlank { args["text"].orEmpty() }
                if (summary.isBlank()) return ActionResult(false, "No summary to speak")
                speak(summary)
                ActionResult(true, "Spoke summary")
            }
            else -> ActionResult(false, "Unknown kai_internal: $name")
        }
    }

    private fun clickNode(node: AccessibilityNodeInfo): Boolean {
        if (node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        var parent = node.parent
        var depth = 0
        while (parent != null && depth < 6) {
            if (parent.isClickable && parent.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                parent.recycle()
                return true
            }
            val next = parent.parent
            parent.recycle()
            parent = next
            depth++
        }
        return false
    }
}
