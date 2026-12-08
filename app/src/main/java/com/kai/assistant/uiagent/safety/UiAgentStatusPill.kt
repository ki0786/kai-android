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

/**
 * Floating STOP control shown while a UI Agent run is active.
 */
object UiAgentStatusPill {
    @Volatile
    private var pill: Button? = null

    @Volatile
    var stopRequested: Boolean = false
        private set

    fun resetStop() {
        stopRequested = false
    }

    fun show(context: Context, label: String = "STOP · KAI") {
        if (!Settings.canDrawOverlays(context)) return
        val app = context.applicationContext
        Handler(Looper.getMainLooper()).post {
            hide(app)
            resetStop()
            val wm = app.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            }
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.END
                x = 24
                y = 120
            }
            val button = Button(app).apply {
                text = label
                textSize = 12f
                setBackgroundColor(0xCCD32F2F.toInt())
                setTextColor(0xFFFFFFFF.toInt())
                setPadding(28, 16, 28, 16)
                setOnClickListener {
                    stopRequested = true
                    text = "Stopping…"
                }
            }
            pill = button
            runCatching { wm.addView(button, params) }
        }
    }

    fun hide(context: Context) {
        val app = context.applicationContext
        val run = Runnable {
            val view = pill
            if (view != null) {
                pill = null
                val wm = app.getSystemService(Context.WINDOW_SERVICE) as WindowManager
                runCatching { wm.removeView(view) }
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            run.run()
        } else {
            Handler(Looper.getMainLooper()).post(run)
        }
    }
}
