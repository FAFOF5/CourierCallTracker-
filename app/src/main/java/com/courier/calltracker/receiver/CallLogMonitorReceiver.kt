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
import com.courier.calltracker.data.CustomerEntity
import com.courier.calltracker.data.CustomerStatus
import com.courier.calltracker.service.ShiftForegroundService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class CallLogMonitorReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != TelephonyManager.ACTION_PHONE_STATE_CHANGED) return
        val state = intent.getStringExtra(TelephonyManager.EXTRA_STATE) ?: return

        when (state) {
            TelephonyManager.EXTRA_STATE_OFFHOOK -> {
                val timerIntent = Intent(context, ShiftForegroundService::class.java).apply {
                    action = ShiftForegroundService.ACTION_START_20S_TIMER
                }
                context.startService(timerIntent)
            }

            TelephonyManager.EXTRA_STATE_IDLE -> {
                val stopIntent = Intent(context, ShiftForegroundService::class.java).apply {
                    action = ShiftForegroundService.ACTION_STOP_20S_TIMER
                }
                context.startService(stopIntent)

                val pendingResult = goAsync()
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        delay(1500L)
                        processLastCall(context)
                    } finally {
                        pendingResult.finish()
                    }
                }
            }
        }
    }

    private suspend fun processLastCall(context: Context) {
        val hasLogPerm = ContextCompat.checkSelfPermission(
            context, Manifest.permission.READ_CALL_LOG
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasLogPerm) return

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

            val cleanNumber = rawNumber.replace(Regex("[^+0-9]"), "")
            if (cleanNumber.isBlank()) return

            val dao = AppDatabase.getInstance(context).customerDao()
            val existing = dao.findByPhone(cleanNumber)
            val answered = durationSec > 0L

            if (existing == null) {
                if (answered) {
                    dao.insert(
                        CustomerEntity(
                            phoneNumber = cleanNumber,
                            attemptsCount = 1,
                            status = CustomerStatus.WAITING_LOCATION,
                            quickNote = "رد على المكالمة - بانتظار الموقع",
                            lastCallTimestamp = callDate,
                            nextRetryTimestamp = null,
                            locationPromisedAt = callDate,
                            updatedAt = System.currentTimeMillis()
                        )
                    )
                } else {
                    val nextTime = callDate + TWO_HOURS_MS
                    val newId = dao.insert(
                        CustomerEntity(
                            phoneNumber = cleanNumber,
                            attemptsCount = 1,
                            status = CustomerStatus.PENDING_RETRY,
                            quickNote = "لم يرد (محاولة 1/3)",
                            lastCallTimestamp = callDate,
                            nextRetryTimestamp = nextTime,
                            updatedAt = System.currentTimeMillis()
                        )
                    )
                    scheduleTwoHourRetry(context, newId, nextTime)
                }
            } else {
                if (existing.status == CustomerStatus.VERBAL_CANCEL ||
                    existing.status == CustomerStatus.DELIVERED
                ) {
                    return
                }

                val newAttempts = (existing.attemptsCount + 1).coerceAtMost(existing.maxAttempts)
                if (answered) {
                    dao.update(
                        existing.copy(
                            attemptsCount = newAttempts,
                            status = CustomerStatus.WAITING_LOCATION,
                            quickNote = if (existing.quickNote.isBlank()) "رد - بانتظار الموقع" else existing.quickNote,
                            lastCallTimestamp = callDate,
                            nextRetryTimestamp = null,
                            locationPromisedAt = existing.locationPromisedAt ?: callDate,
                            updatedAt = System.currentTimeMillis()
                        )
                    )
                } else {
                    if (newAttempts >= existing.maxAttempts) {
                        dao.update(
                            existing.copy(
                                attemptsCount = newAttempts,
                                status = CustomerStatus.COMPLETED_3X,
                                quickNote = "اكتملت 3 محاولات دون رد",
                                lastCallTimestamp = callDate,
                                nextRetryTimestamp = null,
                                updatedAt = System.currentTimeMillis()
                            )
                        )
                    } else {
                        val nextTime = callDate + TWO_HOURS_MS
                        dao.update(
                            existing.copy(
                                attemptsCount = newAttempts,
                                status = CustomerStatus.PENDING_RETRY,
                                quickNote = "لم يرد (محاولة $newAttempts/${existing.maxAttempts})",
                                lastCallTimestamp = callDate,
                                nextRetryTimestamp = nextTime,
                                updatedAt = System.currentTimeMillis()
                            )
                        )
                        scheduleTwoHourRetry(context, existing.id, nextTime)
                    }
                }
            }
        }
    }

    companion object {
        const val TWO_HOURS_MS = 2L * 60L * 60L * 1000L

        fun scheduleTwoHourRetry(context: Context, customerId: Long, triggerAtMs: Long) {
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
                    alarmManager.setExactAndAllowWhileIdle(
                        AlarmManager.RTC_WAKEUP,
                        triggerAtMs,
                        pendingIntent
                    )
                } else {
                    alarmManager.setAndAllowWhileIdle(
                        AlarmManager.RTC_WAKEUP,
                        triggerAtMs,
                        pendingIntent
                    )
                }
            } else {
                alarmManager.setExactAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    triggerAtMs,
                    pendingIntent
                )
            }
        }
    }
}
