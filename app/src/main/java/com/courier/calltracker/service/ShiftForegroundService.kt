package com.courier.calltracker.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.RingtoneManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.core.app.NotificationCompat
import com.courier.calltracker.MainActivity

class ShiftForegroundService : Service() {

    private val handler = Handler(Looper.getMainLooper())
    private var twentySecRunnable: Runnable? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START_20S_TIMER -> startTwentySecondAlert()
            ACTION_STOP_20S_TIMER -> cancelTwentySecondAlert()
            else -> startForeground(NOTIFICATION_ID, buildPersistentNotification())
        }
        return START_STICKY
    }

    private fun startTwentySecondAlert() {
        cancelTwentySecondAlert()
        val runnable = Runnable {
            triggerTwentySecondCue()
        }
        twentySecRunnable = runnable
        handler.postDelayed(runnable, 20_000L)
    }

    private fun cancelTwentySecondAlert() {
        twentySecRunnable?.let { handler.removeCallbacks(it) }
        twentySecRunnable = null
    }

    private fun triggerTwentySecondCue() {
        try {
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            val ringtone = RingtoneManager.getRingtone(applicationContext, uri)
            ringtone?.play()
        } catch (_: Exception) {
        }

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
                vm.defaultVibrator.vibrate(
                    VibrationEffect.createOneShot(450, VibrationEffect.DEFAULT_AMPLITUDE)
                )
            } else {
                @Suppress("DEPRECATION")
                val v = getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    v.vibrate(VibrationEffect.createOneShot(450, VibrationEffect.DEFAULT_AMPLITUDE))
                } else {
                    @Suppress("DEPRECATION")
                    v.vibrate(450)
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun buildPersistentNotification(): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            this, 0, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("متابع المندوب نشط")
            .setContentText("مراقبة المكالمات وجدولة الساعتين مفعلة")
            .setSmallIcon(android.R.drawable.ic_menu_call)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "خدمة متابعة المندوب",
                NotificationManager.IMPORTANCE_LOW
            )
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        cancelTwentySecondAlert()
        super.onDestroy()
    }

    companion object {
        const val CHANNEL_ID = "courier_shift_channel"
        const val NOTIFICATION_ID = 1001
        const val ACTION_START_20S_TIMER = "com.courier.calltracker.START_20S"
        const val ACTION_STOP_20S_TIMER = "com.courier.calltracker.STOP_20S"
    }
}
