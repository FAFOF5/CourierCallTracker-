package com.courier.calltracker.receiver

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import com.courier.calltracker.MainActivity
import com.courier.calltracker.data.AppDatabase
import com.courier.calltracker.data.CustomerStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class RetryAlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val customerId = intent.getLongExtra(EXTRA_CUSTOMER_ID, -1L)
        if (customerId == -1L) return

        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val dao = AppDatabase.getInstance(context).customerDao()
                val customer = dao.findById(customerId) ?: return@launch

                if (customer.status != CustomerStatus.PENDING_RETRY ||
                    customer.attemptsCount >= customer.maxAttempts
                ) {
                    return@launch
                }

                showRetryNotification(context, customer.id, customer.phoneNumber, customer.attemptsCount + 1)
            } finally {
                pendingResult.finish()
            }
        }
    }

    private fun showRetryNotification(
        context: Context,
        customerId: Long,
        phone: String,
        nextAttempt: Int
    ) {
        val channelId = "retry_alarm_channel"
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId,
                "تنبيهات إعادة الاتصال كل ساعتين",
                NotificationManager.IMPORTANCE_HIGH
            )
            manager.createNotificationChannel(channel)
        }

        val openAppIntent = Intent(context, MainActivity::class.java).apply {
            putExtra(MainActivity.EXTRA_FOCUS_CUSTOMER_ID, customerId)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }

        val pendingIntent = PendingIntent.getActivity(
            context,
            customerId.toInt() + 5000,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(context, channelId)
            .setContentTitle("حان وقت إعادة الاتصال ($nextAttempt/3)")
            .setContentText("الرقم: $phone — اضغط للاتصال الآن")
            .setSmallIcon(android.R.drawable.ic_menu_call)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        manager.notify(customerId.toInt() + 5000, notification)
    }

    companion object {
        const val EXTRA_CUSTOMER_ID = "extra_customer_id"
    }
}
