package com.kai.assistant.uiagent.safety

import android.content.Context
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Full-screen-ish confirm sheet: Cancel / Approve with a hard 60s expiry.
 */
object SafetyConfirmOverlay {
    const val EXPIRY_MS = 60_000L

    fun canDrawOverlays(context: Context): Boolean =
        Settings.canDrawOverlays(context)

    /**
     * Blocks the calling thread (must not be main) until the user decides or time expires.
     * Returns true only on explicit Approve.
     */
    fun awaitApproval(context: Context, reason: String): Boolean {
        if (!canDrawOverlays(context)) return false
        if (Looper.myLooper() == Looper.getMainLooper()) {
            throw IllegalStateException("SafetyConfirmOverlay.awaitApproval must not run on main")
        }
        val latch = CountDownLatch(1)
        val approved = AtomicBoolean(false)
        val main = Handler(Looper.getMainLooper())
        main.post {
            show(context.applicationContext, reason, approved, latch)
        }
        val finished = latch.await(EXPIRY_MS + 1_000L, TimeUnit.MILLISECONDS)
        if (!finished) {
            main.post { hide(context.applicationContext) }
        }
        return approved.get()
    }

    @Volatile
    private var currentView: LinearLayout? = null

    private fun show(
        context: Context,
        reason: String,
        approved: AtomicBoolean,
        latch: CountDownLatch,
    ) {
        hide(context)
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.BOTTOM
            y = 48
        }
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 48, 48, 48)
            setBackgroundColor(0xF0222222.toInt())
        }
        panel.addView(
            TextView(context).apply {
                text = "KAI needs approval"
                textSize = 18f
                setTextColor(0xFFFFFFFF.toInt())
            },
        )
        panel.addView(
            TextView(context).apply {
                text = reason
                textSize = 15f
                setTextColor(0xFFE0E0E0.toInt())
                setPadding(0, 16, 0, 24)
            },
        )
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val cancel = Button(context).apply {
            text = "Cancel"
            setOnClickListener {
                approved.set(false)
                hide(context)
                latch.countDown()
            }
        }
        val approve = Button(context).apply {
            text = "Approve"
            setOnClickListener {
                approved.set(true)
                hide(context)
                latch.countDown()
            }
        }
        row.addView(cancel)
        row.addView(approve)
        panel.addView(row)
        currentView = panel
        runCatching { wm.addView(panel, params) }
            .onFailure {
                approved.set(false)
                latch.countDown()
            }
        Handler(Looper.getMainLooper()).postDelayed({
            if (latch.count > 0) {
                approved.set(false)
                hide(context)
                latch.countDown()
            }
        }, EXPIRY_MS)
    }

    fun hide(context: Context) {
        val view = currentView ?: return
        currentView = null
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        runCatching { wm.removeView(view) }
    }
}
