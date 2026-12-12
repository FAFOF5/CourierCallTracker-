package com.courier.calltracker.service

import android.app.Service
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

class FloatingOverlayService : Service() {

    private var windowManager: WindowManager? = null
    private var overlayView: View? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_HIDE) {
            removeOverlay()
            stopSelf()
            return START_NOT_STICKY
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
            stopSelf()
            return START_NOT_STICKY
        }

        val phone = intent?.getStringExtra(EXTRA_PHONE) ?: ""
        val note = intent?.getStringExtra(EXTRA_NOTE) ?: ""
        val urgent = intent?.getBooleanExtra(EXTRA_URGENT, false) ?: false

        if (phone.isBlank()) {
            removeOverlay()
            stopSelf()
            return START_NOT_STICKY
        }

        showOrUpdateOverlay(phone, note, urgent)
        return START_STICKY
    }

    private fun showOrUpdateOverlay(phone: String, note: String, urgent: Boolean) {
        if (windowManager == null) {
            windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        }

        val typeFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            typeFlag,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 24
            y = 180
        }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 18, 24, 18)
            background = GradientDrawable().apply {
                setColor(if (urgent) Color.parseColor("#B71C1C") else Color.parseColor("#1E293B"))
                cornerRadius = 24f
            }
        }

        val titleText = TextView(this).apply {
            text = if (urgent) "⭐ عاجل | $phone" else "العميل: $phone"
            setTextColor(Color.WHITE)
            textSize = 15f
        }

        val noteText = TextView(this).apply {
            text = if (note.isNotBlank()) note else "لا توجد ملاحظة مسجلة"
            setTextColor(Color.parseColor("#E2E8F0"))
            textSize = 12f
        }

        val closeBtn = Button(this).apply {
            text = "إخفاء"
            textSize = 11f
            setOnClickListener {
                removeOverlay()
                stopSelf()
            }
        }

        container.addView(titleText)
        container.addView(noteText)
        container.addView(closeBtn)

        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f

        container.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = initialX + (event.rawX - initialTouchX).toInt()
                    params.y = initialY + (event.rawY - initialTouchY).toInt()
                    windowManager?.updateViewLayout(container, params)
                    true
                }
                else -> false
            }
        }

        removeOverlay()
        overlayView = container
        windowManager?.addView(container, params)
    }

    private fun removeOverlay() {
        overlayView?.let {
            try {
                windowManager?.removeView(it)
            } catch (_: Exception) {
            }
        }
        overlayView = null
    }

    override fun onDestroy() {
        removeOverlay()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_SHOW = "com.courier.calltracker.SHOW_OVERLAY"
        const val ACTION_HIDE = "com.courier.calltracker.HIDE_OVERLAY"
        const val EXTRA_PHONE = "extra_phone"
        const val EXTRA_NOTE = "extra_note"
        const val EXTRA_URGENT = "extra_urgent"
    }
}
