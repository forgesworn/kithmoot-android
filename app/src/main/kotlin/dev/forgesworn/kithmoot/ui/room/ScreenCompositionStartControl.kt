package dev.forgesworn.kithmoot.ui.room

import android.app.Activity
import android.graphics.PixelFormat
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.Toast

/** A local control available over the source apps while the outgoing picture is covered. */
internal class ScreenCompositionStartControl(private val activity: Activity) {
    private val manager = activity.getSystemService(WindowManager::class.java)
    private var button: Button? = null

    fun open(onStart: () -> Unit): Boolean {
        close()
        val view = Button(activity).apply {
            text = "Start area share"
            isAllCaps = false
            filterTouchesWhenObscured = true
            setOnClickListener {
                if (activity.hasWindowFocus()) {
                    Toast.makeText(activity, "Return to the apps you want to share first.", Toast.LENGTH_SHORT).show()
                } else {
                    close()
                    onStart()
                }
            }
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_SECURE,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL }
        return runCatching {
            manager.addView(view, params)
            button = view
            true
        }.getOrDefault(false)
    }

    fun close() {
        button?.let { view -> runCatching { manager.removeViewImmediate(view) } }
        button = null
    }
}
