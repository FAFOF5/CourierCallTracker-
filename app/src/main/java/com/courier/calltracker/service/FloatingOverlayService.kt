package com.courier.calltracker.service

import android.app.Service
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.ContactsContract
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.CheckBox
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
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class FloatingOverlayService : Service() {

    private var windowManager: WindowManager? = null
    private var overlayView: View? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private var timerRunnable: Runnable? = null
    private var autoCloseRunnable: Runnable? = null
    private var callStartTimeMs: Long = 0L

    private var currentPhone: String = ""
    private var currentCustomer: CustomerEntity? = null
    private var orderDetailsExpanded: Boolean = false

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action

        if (action == ACTION_HIDE) {
            cancelAutoClose()
            stopLiveTimer()
            removeOverlay()
            stopSelf()
            return START_NOT_STICKY
        }

        if (action == ACTION_SCHEDULE_AUTO_CLOSE) {
            if (overlayView != null) {
                val sec = intent.getIntExtra(EXTRA_AUTO_CLOSE_SEC, 20).coerceIn(5, 180)
                scheduleAutoClose(sec)
            }
            return START_STICKY
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
            stopSelf()
            return START_NOT_STICKY
        }

        cancelAutoClose()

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
            orderDetailsExpanded = false
        }
        currentPhone = cleanPhone

        val cached = AppDatabase.fastMemoryCache[cleanPhone]
        currentCustomer = cached
        renderOverlay(cleanPhone, cached)

        CoroutineScope(Dispatchers.IO).launch {
            val dao = AppDatabase.getInstance(applicationContext).customerDao()
            val fromDb = dao.findByPhone(cleanPhone)
            val resolved = if (fromDb != null) {
                fromDb
            } else {
                val matchedName = findContactNameByPhone(cleanPhone)
                if (!matchedName.isNullOrBlank()) {
                    CustomerEntity(phoneNumber = cleanPhone, contactName = matchedName)
                } else null
            }

            if (fromDb != null) {
                AppDatabase.fastMemoryCache[cleanPhone] = fromDb
            }
            withContext(Dispatchers.Main) {
                if (currentPhone == cleanPhone && resolved != currentCustomer) {
                    currentCustomer = resolved
                    renderOverlay(cleanPhone, resolved)
                }
            }
        }

        return START_STICKY
    }

    private fun scheduleAutoClose(seconds: Int) {
        cancelAutoClose()
        val runnable = Runnable {
            stopLiveTimer()
            removeOverlay()
            stopSelf()
        }
        autoCloseRunnable = runnable
        mainHandler.postDelayed(runnable, seconds * 1000L)
    }

    private fun cancelAutoClose() {
        autoCloseRunnable?.let { mainHandler.removeCallbacks(it) }
        autoCloseRunnable = null
    }

    private fun renderOverlay(phone: String, customer: CustomerEntity?) {
        val settings = AppSettingsStore(applicationContext)
        val isLarge = settings.overlaySizeMode == OverlaySizeMode.LARGE
        val hasImportantOrder = customer?.hasImportantOrderDetails() == true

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
            (resources.displayMetrics.widthPixels * 0.94).toInt()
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
            y = 95
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(20, 14, 20, 14)
            background = GradientDrawable().apply {
                val bgHex = when {
                    customer?.isUrgent == true -> "#7F1D1D"
                    customer == null || customer.id == 0L -> "#1E3A8A"
                    else -> "#0F172A"
                }
                val strokeHex = if (hasImportantOrder) "#EF4444" else "#38BDF8"
                setColor(Color.parseColor(bgHex))
                cornerRadius = 24f
                setStroke(if (hasImportantOrder) 3 else 2, Color.parseColor(strokeHex))
            }
        }

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val namePart = customer?.contactName?.takeIf { it.isNotBlank() }?.let { " - $it" } ?: ""
        val phoneView = TextView(this).apply {
            val prefix = if (customer?.isUrgent == true) "⭐ " else ""
            text = "$prefix$phone$namePart"
            setTextColor(Color.WHITE)
            textSize = 14.5f
            setTypeface(null, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val timerView = TextView(this).apply {
            text = "00:00"
            setTextColor(Color.parseColor("#38BDF8"))
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setPadding(8, 0, 8, 0)
        }

        val waBtn = Button(this).apply {
            text = "واتساب"
            textSize = 11f
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#16A34A"))
            setOnClickListener { openWhatsAppDirect(phone) }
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
                cancelAutoClose()
                stopLiveTimer()
                removeOverlay()
                stopSelf()
            }
        }

        headerRow.addView(phoneView)
        headerRow.addView(timerView)
        headerRow.addView(waBtn)
        headerRow.addView(toggleSizeBtn)
        headerRow.addView(closeBtn)
        root.addView(headerRow)

        val isSavedCustomer = customer != null && customer.id > 0L

        val infoText = TextView(this).apply {
            text = if (!isSavedCustomer) {
                settings.unknownNumberLabel
            } else {
                buildString {
                    if (customer!!.deliveryCount > 1) {
                        append("🔁 عميل متكرر (${customer.deliveryCount} مرات)")
                        if (customer.hasSavedLocation) append(" • الموقع جاهز")
                        append("\n")
                    } else if (customer.hasSavedLocation) {
                        append("📍 الموقع جاهز\n")
                    }
                    append("آخر اتصال: ${formatRelativeTime(customer.lastCallTimestamp)}")
                    if (customer.areaName.isNotBlank()) append(" | ${customer.areaName}")
                    if (customer.scheduledLabel.isNotBlank()) append(" | موعد: ${customer.scheduledLabel}")
                    if (customer.quickNote.isNotBlank()) append("\nملاحظة: ${customer.quickNote}")
                }
            }
            setTextColor(Color.parseColor("#F8FAFC"))
            textSize = 12.5f
            setPadding(0, 6, 0, 6)
        }
        root.addView(infoText)

        if (isSavedCustomer && customer!!.hasImportantOrderDetails()) {
            val redBanner = TextView(this).apply {
                val parts = buildList {
                    if (customer.orderNumber.isNotBlank()) add("تتبع: ${customer.orderNumber}")
                    if (customer.orderPrice.isNotBlank()) add("سعر: ${customer.orderPrice}")
                    if (customer.last4Digits.isNotBlank()) add("آخر 4: ${customer.last4Digits}")
                    if (customer.isPaid) add("مدفوع ✓")
                    if (customer.orderSource.isNotBlank()) add("مصدر: ${customer.orderSource}")
                }
                text = "تفاصيل الطلبية: ${parts.joinToString(" | ")}"
                setTextColor(Color.parseColor("#FECACA"))
                setBackgroundColor(Color.parseColor("#7F1D1D"))
                textSize = 12f
                setTypeface(null, Typeface.BOLD)
                setPadding(12, 6, 12, 6)
            }
            root.addView(redBanner)
        }

        if (!isSavedCustomer) {
            val addBtn = Button(this).apply {
                text = "+ إضافة للقائمة الآن"
                textSize = 12f
                setTextColor(Color.WHITE)
                setBackgroundColor(Color.parseColor("#059669"))
                setOnClickListener {
                    CoroutineScope(Dispatchers.IO).launch {
                        val dao = AppDatabase.getInstance(applicationContext).customerDao()
                        val existing = dao.findByPhone(phone)
                        val todayKey = CustomerEntity.formatDayKey(System.currentTimeMillis())
                        val saved = if (existing == null) {
                            val newObj = CustomerEntity(
                                phoneNumber = phone,
                                contactName = customer?.contactName.orEmpty(),
                                dayKey = todayKey,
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

        if (isLarge && isSavedCustomer) {
            val target = customer!!

            val orderExpandBtn = Button(this).apply {
                text = if (orderDetailsExpanded) "▲ إخفاء تفاصيل الطلبية" else "▼ تفاصيل الطلبية (سعر / مدفوع / تتبع / مصدر)"
                textSize = 11.5f
                setTextColor(Color.WHITE)
                setBackgroundColor(Color.parseColor("#B91C1C"))
                setOnClickListener {
                    orderDetailsExpanded = !orderDetailsExpanded
                    renderOverlay(phone, currentCustomer)
                }
            }
            root.addView(orderExpandBtn)

            if (orderDetailsExpanded) {
                val orderBox = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(12, 10, 12, 10)
                    setBackgroundColor(Color.parseColor("#450A0A"))
                }

                val orderNumInput = EditText(this).apply {
                    setText(target.orderNumber)
                    hint = "رقم الطلبية / التتبع"
                    setHintTextColor(Color.parseColor("#FCA5A5"))
                    setTextColor(Color.WHITE)
                    textSize = 12.5f
                    inputType = InputType.TYPE_CLASS_TEXT
                }

                val priceAndLast4Row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                }
                val orderPriceInput = EditText(this).apply {
                    setText(target.orderPrice)
                    hint = "السعر"
                    setHintTextColor(Color.parseColor("#FCA5A5"))
                    setTextColor(Color.WHITE)
                    textSize = 12.5f
                    inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                }
                val last4Input = EditText(this).apply {
                    setText(target.last4Digits)
                    hint = "آخر 4 أرقام"
                    setHintTextColor(Color.parseColor("#FCA5A5"))
                    setTextColor(Color.WHITE)
                    textSize = 12.5f
                    inputType = InputType.TYPE_CLASS_NUMBER
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                }
                priceAndLast4Row.addView(orderPriceInput)
                priceAndLast4Row.addView(last4Input)

                val paidCheck = CheckBox(this).apply {
                    text = "مدفوع"
                    isChecked = target.isPaid
                    setTextColor(Color.WHITE)
                }

                val sourceScroll = HorizontalScrollView(this)
                val sourceRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                var selectedSource = target.orderSource
                val sources = listOf("شي إن", "تيمو", "متاجر أخرى")
                sources.forEach { src ->
                    val srcBtn = Button(this).apply {
                        text = if (selectedSource == src) "✓ $src" else src
                        textSize = 11f
                        setTextColor(Color.WHITE)
                        setBackgroundColor(
                            if (selectedSource == src) Color.parseColor("#DC2626") else Color.parseColor("#7F1D1D")
                        )
                        setOnClickListener {
                            selectedSource = if (selectedSource == src) "" else src
                            updateCustomerFromOverlay(
                                target.copy(
                                    orderNumber = orderNumInput.text.toString().trim(),
                                    orderPrice = orderPriceInput.text.toString().trim(),
                                    last4Digits = last4Input.text.toString().trim(),
                                    isPaid = paidCheck.isChecked,
                                    orderSource = selectedSource,
                                    updatedAt = System.currentTimeMillis()
                                )
                            )
                        }
                    }
                    sourceRow.addView(srcBtn)
                }
                sourceScroll.addView(sourceRow)

                val saveOrderBtn = Button(this).apply {
                    text = "حفظ تفاصيل الطلبية"
                    textSize = 12f
                    setTextColor(Color.WHITE)
                    setBackgroundColor(Color.parseColor("#DC2626"))
                    setOnClickListener {
                        updateCustomerFromOverlay(
                            target.copy(
                                orderNumber = orderNumInput.text.toString().trim(),
                                orderPrice = orderPriceInput.text.toString().trim(),
                                last4Digits = last4Input.text.toString().trim(),
                                isPaid = paidCheck.isChecked,
                                orderSource = selectedSource,
                                updatedAt = System.currentTimeMillis()
                            )
                        )
                        orderDetailsExpanded = false
                        Toast.makeText(applicationContext, "تم حفظ تفاصيل الطلبية", Toast.LENGTH_SHORT).show()
                    }
                }

                orderBox.addView(orderNumInput)
                orderBox.addView(priceAndLast4Row)
                orderBox.addView(paidCheck)
                orderBox.addView(sourceScroll)
                orderBox.addView(saveOrderBtn)
                root.addView(orderBox)
            }

            val noteRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, 4, 0, 4)
            }
            val noteInput = EditText(this).apply {
                setText(target.quickNote)
                hint = "ملاحظة سريعة..."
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
                    updateCustomerFromOverlay(
                        target.copy(quickNote = noteInput.text.toString().trim(), updatedAt = System.currentTimeMillis())
                    )
                }
            }
            noteRow.addView(noteInput)
            noteRow.addView(saveNoteBtn)
            root.addView(noteRow)

            val actionsRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, 4, 0, 4)
            }
            val urgentBtn = Button(this).apply {
                text = if (target.isUrgent) "إلغاء عاجل" else "مستعجل"
                textSize = 11f
                setTextColor(Color.WHITE)
                setBackgroundColor(Color.parseColor("#D97706"))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener {
                    updateCustomerFromOverlay(target.copy(isUrgent = !target.isUrgent, updatedAt = System.currentTimeMillis()))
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
                        target.copy(
                            status = CustomerStatus.WAITING_LOCATION,
                            quickNote = if (target.quickNote.isBlank()) "بيرسل الموقع" else target.quickNote,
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
                        target.copy(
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

            if (settings.areas.isNotEmpty()) {
                val areaScroll = HorizontalScrollView(this)
                val areaRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                settings.areas.forEach { area ->
                    val isSelected = target.areaName == area
                    val areaBtn = Button(this).apply {
                        text = area
                        textSize = 11f
                        setTextColor(Color.WHITE)
                        setBackgroundColor(if (isSelected) Color.parseColor("#16A34A") else Color.parseColor("#1D4ED8"))
                        setOnClickListener {
                            updateCustomerFromOverlay(
                                target.copy(
                                    areaName = area,
                                    areaCallCount = 0,
                                    updatedAt = System.currentTimeMillis()
                                )
                            )
                            Toast.makeText(applicationContext, "المنطقة: $area", Toast.LENGTH_SHORT).show()
                        }
                    }
                    areaRow.addView(areaBtn)
                }
                areaScroll.addView(areaRow)
                root.addView(areaScroll)
            }
        }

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

    private fun findContactNameByPhone(phone: String): String? {
        val tail9 = phone.takeLast(9)
        if (tail9.length < 7) return null
        return try {
            val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(tail9))
            contentResolver.query(
                uri,
                arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0)?.trim() else null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun formatRelativeTime(timestampMs: Long?): String {
        if (timestampMs == null || timestampMs <= 0L) return "لم يُتصل به بعد"
        val diff = (System.currentTimeMillis() - timestampMs).coerceAtLeast(0L)
        val mins = diff / 60_000L
        val hours = diff / 3_600_000L
        val days = diff / 86_400_000L
        val exact = SimpleDateFormat("hh:mm a", Locale.getDefault()).format(Date(timestampMs))
        val rel = when {
            mins < 1L -> "الآن"
            mins < 60L -> "قبل $mins دقيقة"
            hours < 24L -> "قبل $hours ساعة"
            days == 1L -> "قبل يوم"
            days == 2L -> "قبل يومين"
            else -> "قبل $days أيام"
        }
        return "$rel ($exact)"
    }

    private fun openWhatsAppDirect(phone: String) {
        val cleanDigits = phone.replace(Regex("[^0-9]"), "")
        val intlNumber = when {
            cleanDigits.startsWith("966") -> cleanDigits
            cleanDigits.startsWith("05") && cleanDigits.length == 10 -> "966${cleanDigits.drop(1)}"
            else -> cleanDigits
        }
        val msg = AppSettingsStore(applicationContext).scenarios.firstOrNull { it.message.isNotBlank() }?.message.orEmpty()
        val encoded = URLEncoder.encode(msg, "UTF-8")
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/$intlNumber?text=$encoded"))
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(intent)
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
                timerRunnable?.let { mainHandler.postDelayed(it, 1000L) }
            }
        }
        timerRunnable = runnable
        mainHandler.post(runnable)
    }

    private fun stopLiveTimer() {
        timerRunnable?.let { mainHandler.removeCallbacks(it) }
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
        cancelAutoClose()
        stopLiveTimer()
        removeOverlay()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_SHOW = "com.courier.calltracker.SHOW_OVERLAY"
        const val ACTION_HIDE = "com.courier.calltracker.HIDE_OVERLAY"
        const val ACTION_SCHEDULE_AUTO_CLOSE = "com.courier.calltracker.SCHEDULE_AUTO_CLOSE"
        const val EXTRA_PHONE = "extra_phone"
        const val EXTRA_AUTO_CLOSE_SEC = "extra_auto_close_sec"
    }
}
