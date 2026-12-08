package com.kai.assistant.uiagent.service

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.Build
import android.provider.Settings
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.kai.assistant.uiagent.UiNodeSnapshot
import com.kai.assistant.uiagent.UiTreeJson
import com.kai.assistant.uiagent.safety.UiAgentStatusPill

/**
 * Phone-wide accessibility service for the UI Agent.
 * Reads the interactive window tree and performs gated gestures only when a run is active.
 */
@Suppress("DEPRECATION")
class KaiAccessibilityService : AccessibilityService() {
    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        UiAgentStatusPill.hide(this)
        super.onDestroy()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        if (instance === this) instance = null
        return super.onUnbind(intent)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    fun captureTree(): UiTreeJson {
        val root = preferredRoot() ?: return UiTreeSerializer.serialize(null)
        return try {
            val counter = intArrayOf(0)
            val snapshot = toSnapshot(root, counter)
            val pkg = root.packageName?.toString()
            UiTreeSerializer.serialize(snapshot, appLabel = appLabel(pkg), packageName = pkg)
        } finally {
            root.recycle()
        }
    }

    fun findNodeByAgentId(agentId: String): AccessibilityNodeInfo? {
        val root = preferredRoot() ?: return null
        return try {
            val counter = intArrayOf(0)
            findById(root, agentId, counter)
        } finally {
            root.recycle()
        }
    }

    fun findScrollable(): AccessibilityNodeInfo? {
        val root = preferredRoot() ?: return null
        return try {
            findScrollableNode(root)
        } finally {
            root.recycle()
        }
    }

    /**
     * Optional screenshot path for future multimodal planning. Returns null when
     * the platform or the service cannot capture (FLAG_SECURE, older APIs, etc.).
     */
    fun takeScreenshotFallback(callback: (Boolean) -> Unit) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            callback(false)
            return
        }
        runCatching {
            takeScreenshot(
                Display.DEFAULT_DISPLAY,
                mainExecutor,
                object : TakeScreenshotCallback {
                    override fun onSuccess(screenshot: ScreenshotResult) {
                        screenshot.hardwareBuffer.close()
                        callback(true)
                    }

                    override fun onFailure(errorCode: Int) {
                        callback(false)
                    }
                },
            )
        }.onFailure { callback(false) }
    }

    private fun preferredRoot(): AccessibilityNodeInfo? {
        val windows = windows
        if (windows != null) {
            for (window in windows) {
                val root = window.root ?: continue
                val pkg = root.packageName?.toString()
                if (
                    window.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION &&
                    pkg != null &&
                    pkg != packageName
                ) {
                    return root
                }
                root.recycle()
            }
        }
        return rootInActiveWindow
    }

    private fun toSnapshot(node: AccessibilityNodeInfo, counter: IntArray): UiNodeSnapshot {
        val id = "n${counter[0]++}"
        val bounds = Rect().also { node.getBoundsInScreen(it) }
        val children = ArrayList<UiNodeSnapshot>()
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            try {
                children += toSnapshot(child, counter)
            } finally {
                child.recycle()
            }
        }
        return UiNodeSnapshot(
            id = id,
            className = node.className?.toString(),
            text = node.text?.toString(),
            contentDescription = node.contentDescription?.toString(),
            viewId = node.viewIdResourceName,
            packageName = node.packageName?.toString(),
            clickable = node.isClickable,
            editable = node.isEditable,
            scrollable = node.isScrollable,
            password = node.isPassword,
            checked = if (node.isCheckable) node.isChecked else null,
            enabled = node.isEnabled,
            bounds = "${bounds.left},${bounds.top},${bounds.right},${bounds.bottom}",
            children = children,
        )
    }

    private fun findById(
        node: AccessibilityNodeInfo,
        agentId: String,
        counter: IntArray,
    ): AccessibilityNodeInfo? {
        val id = "n${counter[0]++}"
        if (id == agentId) return AccessibilityNodeInfo.obtain(node)
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            try {
                val found = findById(child, agentId, counter)
                if (found != null) return found
            } finally {
                child.recycle()
            }
        }
        return null
    }

    private fun findScrollableNode(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (node.isScrollable) return AccessibilityNodeInfo.obtain(node)
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            try {
                val found = findScrollableNode(child)
                if (found != null) return found
            } finally {
                child.recycle()
            }
        }
        return null
    }

    private fun appLabel(packageName: String?): String? {
        if (packageName.isNullOrBlank()) return null
        return runCatching {
            val info = packageManager.getApplicationInfo(packageName, 0)
            packageManager.getApplicationLabel(info).toString()
        }.getOrNull()
    }

    companion object {
        @Volatile
        var instance: KaiAccessibilityService? = null
            private set
    }
}

object KaiUiAgentAccess {
    private const val PREFS = "kai_ui_agent_access"
    private const val ASKED = "access_asked"
    private const val DETAILS = "android.settings.ACCESSIBILITY_DETAILS_SETTINGS"

    fun isEnabled(context: Context): Boolean {
        val component = ComponentName(context, KaiAccessibilityService::class.java)
        val enabled = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
        ) ?: return false
        val listed = enabled.split(':').any { raw ->
            ComponentName.unflattenFromString(raw) == component
        }
        if (!listed) return false
        return Settings.Secure.getInt(
            context.contentResolver,
            Settings.Secure.ACCESSIBILITY_ENABLED,
            0,
        ) == 1
    }

    fun askOnce(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getBoolean(ASKED, false)) return false
        prefs.edit().putBoolean(ASKED, true).commit()
        return true
    }

    fun settingsIntent(context: Context): Intent {
        val component = ComponentName(context, KaiAccessibilityService::class.java)
            .flattenToString()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val details = Intent(DETAILS).apply {
                putExtra(Intent.EXTRA_COMPONENT_NAME, component)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (details.resolveActivity(context.packageManager) != null) return details
        }
        return Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    fun restrictedSettingsTip(): String =
        "On Android 13+ (Vivo): App info → allow Restricted settings for KAI, " +
            "then enable Phone-Wide UI Agent under Accessibility. Also allow Display over other apps " +
            "so the STOP pill and confirm sheet can appear."
}
