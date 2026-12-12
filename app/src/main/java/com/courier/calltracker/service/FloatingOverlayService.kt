package com.courier.calltracker.service

import android.app.Service
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.courier.calltracker.data.AppDatabase
import com.courier.calltracker.data.AppSettingsStore
import com.courier.calltracker.data.CustomerEntity
import com.courier.calltracker.data.CustomerStatus
import com.courier.calltracker.data.OverlaySizeMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class FloatingOverlayService : Service() {

    private var windowManager: WindowManager? = null
    private var overlayView: View? = null
    private val timerHandler = Handler(Looper.getMainLooper())
    private var timerRunnable: Runnable? = null
    private var callStartTimeMs: Long = 0L

    private var currentPhone: String = ""
    private var currentCustomer: CustomerEntity? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_HIDE) {
            stopLiveTimer()
            removeOverlay()
            stopSelf()
            return START_NOT_STICKY
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
            stopSelf()
            return START_NOT_STICKY
        }

        val rawPhone = intent?.getStringExtra(EXTRA_PHONE) ?: ""
        val cleanPhone = AppDatabase.normalizePhone(rawPhone)
        if (cleanPhone.isBlank()) {
            stopLiveTimer()
            removeOverlay()
            stopSelf()
            return START_NOT_STICKY
        }

        if (currentPhone != cleanPhone || callStartTimeMs == 0L) {
            callStartTimeMs = System.currentTimeMillis()
        }
        currentPhone = cleanPhone

        // قراءة فورية من الكاش لظهور بدون تأخير
        val cached = AppDatabase.fastMemoryCache[cleanPhone]
        currentCustomer = cached
        renderOverlay(cleanPhone, cached)

        // تحديث دقيق من قاعدة البيانات في الخلفية
        CoroutineScope(Dispatchers.IO).launch {
            val fromDb = AppDatabase.getInstance(applicationContext).customerDao().findByPhone(cleanPhone)
            if (fromDb != null) {
                AppDatabase.fastMemoryCache[cleanPhone] = fromDb
            }
            withContext(Dispatchers.Main) {
                if (currentPhone == cleanPhone && fromDb != currentCustomer) {
                    currentCustomer = fromDb
                    renderOverlay(cleanPhone, fromDb)
                }
            }
        }

        return START_STICKY
    }

    private fun renderOverlay(phone: String, customer: CustomerEntity?) {
        val settings = AppSettingsStore(applicationContext)
        val isLarge = settings.overlaySizeMode == OverlaySizeMode.LARGE

        if (windowManager == null) {
            windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        }

        val typeFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val focusFlag = if (isLarge) {
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
        } else {
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        }

        val widthParam = if (isLarge) {
            (resources.displayMetrics.widthPixels * 0.92).toInt()
        } else {
            WindowManager.LayoutParams.WRAP_CONTENT
        }

        val params = WindowManager.LayoutParams(
            widthParam,
            WindowManager.LayoutParams.WRAP_CONTENT,
            typeFlag,
            focusFlag,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = 120
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 18, 24, 18)
            background = GradientDrawable().apply {
                val bgHex = when {
                    customer?.isUrgent == true -> "#991B1B"
                    customer == null -> "#1E3A8A"
                    else -> "#0F172A"
                }
                setColor(Color.parseColor(bgHex))
                cornerRadius = 28f
                setStroke(2, Color.parseColor("#38BDF8"))
            }
        }

        // الشريط العلوي: الرقم + عداد الثواني + زر تصغير/تكبير + إخفاء
        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val phoneView = TextView(this).apply {
            val prefix = if (customer?.isUrgent == true) "⭐ " else ""
            text = "$prefix$phone"
            setTextColor(Color.WHITE)
            textSize = 16f
            setTypeface(null, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val timerView = TextView(this).apply {
            text = "00:00"
            setTextColor(Color.parseColor("#38BDF8"))
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setPadding(12, 0, 12, 0)
        }

        val toggleSizeBtn = Button(this).apply {
            text = if (isLarge) "تصغير" else "تكبير"
            textSize = 11f
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#334155"))
            setOnClickListener {
                settings.toggleOverlaySize()
                renderOverlay(phone, currentCustomer)
            }
        }

        val closeBtn = Button(this).apply {
            text = "✕"
            textSize = 12f
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#B91C1C"))
            setOnClickListener {
                stopLiveTimer()
                removeOverlay()
                stopSelf()
            }
        }

        headerRow.addView(phoneView)
        headerRow.addView(timerView)
        headerRow.addView(toggleSizeBtn)
        headerRow.addView(closeBtn)
        root.addView(headerRow)

        // سطر الحالة أو العبارة المخصصة للرقم الجديد
        val statusLine = TextView(this).apply {
            text = if (customer == null) {
                settings.unknownNumberLabel
            } else {
                buildString {
                    append("محاولة ${customer.attemptsCount}/${settings.maxAttempts}")
                    if (customer.areaName.isNotBlank()) append(" | منطقة: ${customer.areaName}")
                    if (customer.quickNote.isNotBlank()) append("\n${customer.quickNote}")
                }
            }
            setTextColor(Color.parseColor("#F1F5F9"))
            textSize = 13f
            setPadding(0, 8, 0, 8)
        }
        root.addView(statusLine)

        // إذا كان رقماً جديداً غير مسجل في القائمة يظهر زر إضافة فورية
        if (customer == null) {
            val addBtn = Button(this).apply {
                text = "+ إضافة للقائمة الآن"
                textSize = 12f
                setTextColor(Color.WHITE)
                setBackgroundColor(Color.parseColor("#059669"))
                setOnClickListener {
                    CoroutineScope(Dispatchers.IO).launch {
                        val dao = AppDatabase.getInstance(applicationContext).customerDao()
                        val existing = dao.findByPhone(phone)
                        val saved = if (existing == null) {
                            val newObj = CustomerEntity(
                                phoneNumber = phone,
                                attemptsCount = 0,
                                maxAttempts = settings.maxAttempts,
                                status = CustomerStatus.PENDING_RETRY,
                                quickNote = "أضيف من المكالمة"
                            )
                            val id = dao.insert(newObj)
                            newObj.copy(id = id)
                        } else existing
                        AppDatabase.fastMemoryCache[phone] = saved
                        withContext(Dispatchers.Main) {
                            currentCustomer = saved
                            Toast.makeText(applicationContext, "تمت إضافة الرقم", Toast.LENGTH_SHORT).show()
                            renderOverlay(phone, saved)
                        }
                    }
                }
            }
            root.addView(addBtn)
        }

        if (isLarge && customer != null) {
            // حقل إدخال ملاحظة سريعة
            val noteRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, 6, 0, 6)
            }
            val noteInput = EditText(this).apply {
                setText(customer.quickNote)
                hint = "ملاحظة سريعة (رقم طلبية / سعر)..."
                setHintTextColor(Color.parseColor("#94A3B8"))
                setTextColor(Color.WHITE)
                textSize = 13f
                inputType = InputType.TYPE_CLASS_TEXT
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val saveNoteBtn = Button(this).apply {
                text = "حفظ"
                textSize = 11f
                setTextColor(Color.WHITE)
                setBackgroundColor(Color.parseColor("#2563EB"))
                setOnClickListener {
                    val updatedNote = noteInput.text.toString().trim()
                    updateCustomerFromOverlay(customer.copy(quickNote = updatedNote, updatedAt = System.currentTimeMillis()))
                }
            }
            noteRow.addView(noteInput)
            noteRow.addView(saveNoteBtn)
            root.addView(noteRow)

            // اختصارات الملاحظات السريعة
            if (settings.quickNotePresets.isNotEmpty()) {
                val presetScroll = HorizontalScrollView(this)
                val presetRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                settings.quickNotePresets.forEach { preset ->
                    val chipBtn = Button(this).apply {
                        text = preset
                        textSize = 11f
                        setTextColor(Color.WHITE)
                        setBackgroundColor(Color.parseColor("#334155"))
                        setOnClickListener {
                            val combined = if (noteInput.text.isNullOrBlank()) preset else "${noteInput.text} | $preset"
                            noteInput.setText(combined)
                            noteInput.setSelection(combined.length)
                        }
                    }
                    presetRow.addView(chipBtn)
                }
                presetScroll.addView(presetRow)
                root.addView(presetScroll)
            }

            // أزرار الحالات السريعة في الأعلى
            val actionsRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, 6, 0, 6)
            }
            val urgentBtn = Button(this).apply {
                text = if (customer.isUrgent) "إلغاء عاجل" else "مستعجل"
                textSize = 11f
                setTextColor(Color.WHITE)
                setBackgroundColor(Color.parseColor("#D97706"))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener {
                    updateCustomerFromOverlay(customer.copy(isUrgent = !customer.isUrgent, updatedAt = System.currentTimeMillis()))
                }
            }
            val locBtn = Button(this).apply {
                text = "بيرسل موقع"
                textSize = 11f
                setTextColor(Color.WHITE)
                setBackgroundColor(Color.parseColor("#0D9488"))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener {
                    val now = System.currentTimeMillis()
                    updateCustomerFromOverlay(
                        customer.copy(
                            status = CustomerStatus.WAITING_LOCATION,
                            quickNote = if (customer.quickNote.isBlank()) "بيرسل الموقع" else customer.quickNote,
                            locationPromisedAt = now,
                            nextRetryTimestamp = null,
                            updatedAt = now
                        )
                    )
                }
            }
            val cancelBtn = Button(this).apply {
                text = "كنسل"
                textSize = 11f
                setTextColor(Color.WHITE)
                setBackgroundColor(Color.parseColor("#DC2626"))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener {
                    updateCustomerFromOverlay(
                        customer.copy(
                            status = CustomerStatus.VERBAL_CANCEL,
                            quickNote = "كنسل شفهياً",
                            nextRetryTimestamp = null,
                            updatedAt = System.currentTimeMillis()
                        )
                    )
                }
            }
            actionsRow.addView(urgentBtn)
            actionsRow.addView(locBtn)
            actionsRow.addView(cancelBtn)
            root.addView(actionsRow)

            // أزرار المناطق اليدوية في الأسفل (تعيين المنطقة مع بقاء الحالة السابقة)
            if (settings.areas.isNotEmpty()) {
                val areaTitle = TextView(this).apply {
                    text = "تعيين المنطقة:"
                    setTextColor(Color.parseColor("#93C5FD"))
                    textSize = 11f
                    setPadding(0, 4, 0, 2)
                }
                root.addView(areaTitle)

                val areaScroll = HorizontalScrollView(this)
                val areaRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                settings.areas.forEach { area ->
                    val isSelected = customer.areaName == area
                    val areaBtn = Button(this).apply {
                        text = area
                        textSize = 11f
                        setTextColor(Color.WHITE)
                        setBackgroundColor(if (isSelected) Color.parseColor("#16A34A") else Color.parseColor("#1D4ED8"))
                        setOnClickListener {
                            updateCustomerFromOverlay(
                                customer.copy(
                                    areaName = area,
                                    areaCallCount = 0,
                                    updatedAt = System.currentTimeMillis()
                                )
                            )
                            Toast.makeText(applicationContext, "تم تعيين المنطقة: $area", Toast.LENGTH_SHORT).show()
                        }
                    }
                    areaRow.addView(areaBtn)
                }
                areaScroll.addView(areaRow)
                root.addView(areaScroll)
            }
        }

        // دعم سحب وتحريك النافذة العائمة
        var initialY = 0
        var initialTouchY = 0f
        headerRow.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialY = params.y
                    initialTouchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.y = initialY + (event.rawY - initialTouchY).toInt()
                    windowManager?.updateViewLayout(root, params)
                    true
                }
                else -> false
            }
        }

        removeOverlay()
        overlayView = root
        windowManager?.addView(root, params)
        startLiveTimer(timerView)
    }

    private fun updateCustomerFromOverlay(updated: CustomerEntity) {
        currentCustomer = updated
        AppDatabase.fastMemoryCache[updated.phoneNumber] = updated
        renderOverlay(updated.phoneNumber, updated)
        CoroutineScope(Dispatchers.IO).launch {
            AppDatabase.getInstance(applicationContext).customerDao().update(updated)
        }
    }

    private fun startLiveTimer(timerView: TextView) {
        stopLiveTimer()
        val runnable = object : Runnable {
            override fun run() {
                val elapsedSec = ((System.currentTimeMillis() - callStartTimeMs) / 1000L).coerceAtLeast(0L)
                val mins = elapsedSec / 60
                val secs = elapsedSec % 60
                timerView.text = String.format("%02d:%02d", mins, secs)
                timerHandler.postDelayed(this, 1000L)
            }
        }
        timerRunnable = runnable
        timerHandler.post(runnable)
    }

    private fun stopLiveTimer() {
        timerRunnable?.let { timerHandler.removeCallbacks(it) }
        timerRunnable = null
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
        stopLiveTimer()
        removeOverlay()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_SHOW = "com.courier.calltracker.SHOW_OVERLAY"
        const val ACTION_HIDE = "com.courier.calltracker.HIDE_OVERLAY"
        const val EXTRA_PHONE = "extra_phone"
    }
}
