package com.courier.calltracker.receiver

import android.Manifest
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.CallLog
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import com.courier.calltracker.data.AppDatabase
import com.courier.calltracker.data.AppSettingsStore
import com.courier.calltracker.data.CustomerDao
import com.courier.calltracker.data.CustomerEntity
import com.courier.calltracker.data.CustomerStatus
import com.courier.calltracker.service.FloatingOverlayService
import com.courier.calltracker.service.ShiftForegroundService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class CallLogMonitorReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != TelephonyManager.ACTION_PHONE_STATE_CHANGED) return
        val state = intent.getStringExtra(TelephonyManager.EXTRA_STATE) ?: return
        @Suppress("DEPRECATION")
        val incomingExtraNumber = intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER)

        val settings = AppSettingsStore(context)

        when (state) {
            TelephonyManager.EXTRA_STATE_RINGING -> {
                if (settings.floatingOverlayEnabled && !incomingExtraNumber.isNullOrBlank()) {
                    launchOverlayImmediate(context, incomingExtraNumber)
                }
            }

            TelephonyManager.EXTRA_STATE_OFFHOOK -> {
                val timerIntent = Intent(context, ShiftForegroundService::class.java).apply {
                    action = ShiftForegroundService.ACTION_START_RING_TIMER
                }
                context.startService(timerIntent)

                if (settings.floatingOverlayEnabled) {
                    if (!incomingExtraNumber.isNullOrBlank()) {
                        launchOverlayImmediate(context, incomingExtraNumber)
                    } else {
                        val pendingResult = goAsync()
                        CoroutineScope(Dispatchers.IO).launch {
                            try {
                                delay(350L)
                                showOverlayFromRecentCallLog(context)
                            } finally {
                                pendingResult.finish()
                            }
                        }
                    }
                }
            }

            TelephonyManager.EXTRA_STATE_IDLE -> {
                val stopIntent = Intent(context, ShiftForegroundService::class.java).apply {
                    action = ShiftForegroundService.ACTION_STOP_RING_TIMER
                }
                context.startService(stopIntent)

                if (settings.floatingOverlayEnabled) {
                    val autoCloseIntent = Intent(context, FloatingOverlayService::class.java).apply {
                        action = FloatingOverlayService.ACTION_SCHEDULE_AUTO_CLOSE
                        putExtra(FloatingOverlayService.EXTRA_AUTO_CLOSE_SEC, settings.overlayAutoCloseSeconds)
                    }
                    context.startService(autoCloseIntent)
                }

                val pendingResult = goAsync()
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        delay(1100L)
                        processLastCall(context)
                    } finally {
                        pendingResult.finish()
                    }
                }
            }
        }
    }

    private fun launchOverlayImmediate(context: Context, rawPhone: String) {
        val clean = AppDatabase.normalizePhone(rawPhone)
        if (clean.isBlank()) return
        val overlayIntent = Intent(context, FloatingOverlayService::class.java).apply {
            action = FloatingOverlayService.ACTION_SHOW
            putExtra(FloatingOverlayService.EXTRA_PHONE, clean)
        }
        context.startService(overlayIntent)
    }

    private fun showOverlayFromRecentCallLog(context: Context) {
        val hasLogPerm = ContextCompat.checkSelfPermission(
            context, Manifest.permission.READ_CALL_LOG
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasLogPerm) return

        context.contentResolver.query(
            CallLog.Calls.CONTENT_URI,
            arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.DATE),
            null,
            null,
            "${CallLog.Calls.DATE} DESC"
        )?.use { cursor ->
            if (!cursor.moveToFirst()) return
            val rawNumber = cursor.getString(0) ?: return
            val callDate = cursor.getLong(1)
            if (System.currentTimeMillis() - callDate > 25_000L) return
            launchOverlayImmediate(context, rawNumber)
        }
    }

    private suspend fun findMatchingCustomer(
        dao: CustomerDao,
        normalizedPhone: String
    ): CustomerEntity? {
        AppDatabase.fastMemoryCache[normalizedPhone]?.let { return it }
        dao.findByPhone(normalizedPhone)?.let { return it }

        val tail9 = normalizedPhone.takeLast(9)
        if (tail9.length == 9) {
            return AppDatabase.fastMemoryCache.values.firstOrNull { it.phoneNumber.endsWith(tail9) }
                ?: dao.getAllOnce().firstOrNull { it.phoneNumber.endsWith(tail9) }
        }
        return null
    }

    private suspend fun processLastCall(context: Context) {
        val hasLogPerm = ContextCompat.checkSelfPermission(
            context, Manifest.permission.READ_CALL_LOG
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasLogPerm) return

        val settings = AppSettingsStore(context)
        val configuredMax = settings.maxAttempts
        val delayMs = settings.retryDelayMinutes * 60_000L
        val todayKey = CustomerEntity.formatDayKey(System.currentTimeMillis())

        val projection = arrayOf(
            CallLog.Calls.NUMBER,
            CallLog.Calls.DURATION,
            CallLog.Calls.TYPE,
            CallLog.Calls.DATE
        )

        context.contentResolver.query(
            CallLog.Calls.CONTENT_URI,
            projection,
            null,
            null,
            "${CallLog.Calls.DATE} DESC"
        )?.use { cursor ->
            if (!cursor.moveToFirst()) return
            val rawNumber = cursor.getString(0) ?: return
            val durationSec = cursor.getLong(1)
            val callType = cursor.getInt(2)
            val callDate = cursor.getLong(3)

            if (callType != CallLog.Calls.OUTGOING_TYPE) return
            if (System.currentTimeMillis() - callDate > 120_000L) return

            val cleanNumber = AppDatabase.normalizePhone(rawNumber)
            if (cleanNumber.isBlank()) return

            val dao = AppDatabase.getInstance(context).customerDao()
            val existing = findMatchingCustomer(dao, cleanNumber)
            val answered = durationSec > 0L

            if (existing == null) {
                if (answered) {
                    val inserted = CustomerEntity(
                        phoneNumber = cleanNumber,
                        dayKey = todayKey,
                        attemptsCount = 1,
                        maxAttempts = configuredMax,
                        status = CustomerStatus.WAITING_LOCATION,
                        quickNote = "رد على المكالمة - بانتظار الموقع",
                        lastCallTimestamp = callDate,
                        nextRetryTimestamp = null,
                        locationPromisedAt = callDate,
                        updatedAt = System.currentTimeMillis()
                    )
                    val id = dao.insert(inserted)
                    AppDatabase.fastMemoryCache[cleanNumber] = inserted.copy(id = id)
                } else {
                    val reachedMax = 1 >= configuredMax
                    val nextTime = if (reachedMax) null else callDate + delayMs
                    val inserted = CustomerEntity(
                        phoneNumber = cleanNumber,
                        dayKey = todayKey,
                        attemptsCount = 1,
                        maxAttempts = configuredMax,
                        status = if (reachedMax) CustomerStatus.COMPLETED_3X else CustomerStatus.PENDING_RETRY,
                        quickNote = "لم يرد (محاولة 1/$configuredMax)",
                        lastCallTimestamp = callDate,
                        nextRetryTimestamp = nextTime,
                        updatedAt = System.currentTimeMillis()
                    )
                    val newId = dao.insert(inserted)
                    AppDatabase.fastMemoryCache[cleanNumber] = inserted.copy(id = newId)
                    nextTime?.let { scheduleRetry(context, newId, it) }
                }
            } else {
                val updatedAreaCalls = if (existing.areaName.isNotBlank()) {
                    (existing.areaCallCount + 1).coerceAtMost(3)
                } else {
                    existing.areaCallCount
                }

                if (existing.status == CustomerStatus.VERBAL_CANCEL ||
                    existing.status == CustomerStatus.DELIVERED ||
                    existing.status == CustomerStatus.MEETING ||
                    existing.status == CustomerStatus.SCHEDULED_PICKUP
                ) {
                    val updated = existing.copy(
                        areaCallCount = updatedAreaCalls,
                        lastCallTimestamp = callDate,
                        updatedAt = System.currentTimeMillis()
                    )
                    dao.update(updated)
                    AppDatabase.fastMemoryCache[existing.phoneNumber] = updated
                    return
                }

                val newAttempts = existing.attemptsCount + 1
                if (answered) {
                    val updated = existing.copy(
                        attemptsCount = newAttempts,
                        maxAttempts = configuredMax,
                        areaCallCount = updatedAreaCalls,
                        status = CustomerStatus.WAITING_LOCATION,
                        quickNote = if (existing.quickNote.isBlank()) "رد - بانتظار الموقع" else existing.quickNote,
                        lastCallTimestamp = callDate,
                        nextRetryTimestamp = null,
                        locationPromisedAt = existing.locationPromisedAt ?: callDate,
                        updatedAt = System.currentTimeMillis()
                    )
                    dao.update(updated)
                    AppDatabase.fastMemoryCache[existing.phoneNumber] = updated
                } else {
                    if (newAttempts >= configuredMax) {
                        val updated = existing.copy(
                            attemptsCount = newAttempts,
                            maxAttempts = configuredMax,
                            areaCallCount = updatedAreaCalls,
                            status = CustomerStatus.COMPLETED_3X,
                            quickNote = "اكتملت $newAttempts/$configuredMax محاولات دون رد",
                            lastCallTimestamp = callDate,
                            nextRetryTimestamp = null,
                            updatedAt = System.currentTimeMillis()
                        )
                        dao.update(updated)
                        AppDatabase.fastMemoryCache[existing.phoneNumber] = updated
                    } else {
                        val nextTime = callDate + delayMs
                        val updated = existing.copy(
                            attemptsCount = newAttempts,
                            maxAttempts = configuredMax,
                            areaCallCount = updatedAreaCalls,
                            status = CustomerStatus.PENDING_RETRY,
                            quickNote = "لم يرد (محاولة $newAttempts/$configuredMax)",
                            lastCallTimestamp = callDate,
                            nextRetryTimestamp = nextTime,
                            updatedAt = System.currentTimeMillis()
                        )
                        dao.update(updated)
                        AppDatabase.fastMemoryCache[existing.phoneNumber] = updated
                        scheduleRetry(context, existing.id, nextTime)
                    }
                }
            }
        }
    }

    companion object {
        fun scheduleRetry(context: Context, customerId: Long, triggerAtMs: Long) {
            val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val intent = Intent(context, RetryAlarmReceiver::class.java).apply {
                putExtra(RetryAlarmReceiver.EXTRA_CUSTOMER_ID, customerId)
            }
            val pendingIntent = PendingIntent.getBroadcast(
                context,
                customerId.toInt(),
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (alarmManager.canScheduleExactAlarms()) {
                    alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pendingIntent)
                } else {
                    alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pendingIntent)
                }
            } else {
                alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pendingIntent)
            }
        }
    }
}

