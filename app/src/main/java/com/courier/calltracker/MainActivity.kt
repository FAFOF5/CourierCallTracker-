package com.courier.calltracker

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import com.courier.calltracker.data.AppDatabase
import com.courier.calltracker.data.AppSettingsStore
import com.courier.calltracker.data.ThemeModeOption
import com.courier.calltracker.service.ShiftForegroundService
import com.courier.calltracker.ui.TrackerScreen

class MainActivity : ComponentActivity() {

    private val permissionsLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        startShiftService()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val requiredPermissions = mutableListOf(
            Manifest.permission.CALL_PHONE,
            Manifest.permission.READ_PHONE_STATE,
            Manifest.permission.READ_CALL_LOG
        ).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }.toTypedArray()

        try {
            permissionsLauncher.launch(requiredPermissions)
        } catch (_: Exception) {
            startShiftService()
        }

        val focusId = intent?.getLongExtra(EXTRA_FOCUS_CUSTOMER_ID, -1L)?.takeIf { it != -1L }
        val dao = AppDatabase.getInstance(applicationContext).customerDao()
        val settings = AppSettingsStore(applicationContext)

        val highContrastDark = darkColorScheme(
            background = Color(0xFF0B1120),
            surface = Color(0xFF0F172A),
            surfaceVariant = Color(0xFF1E293B),
            onBackground = Color(0xFFF8FAFC),
            onSurface = Color(0xFFF8FAFC),
            onSurfaceVariant = Color(0xFFE2E8F0),
            primary = Color(0xFF38BDF8),
            onPrimary = Color(0xFF0F172A)
        )

        val highContrastLight = lightColorScheme(
            background = Color(0xFFFFFFFF),
            surface = Color(0xFFF8FAFC),
            surfaceVariant = Color(0xFFF1F5F9),
            onBackground = Color(0xFF0F172A),
            onSurface = Color(0xFF0F172A),
            onSurfaceVariant = Color(0xFF1E293B),
            primary = Color(0xFF1D4ED8),
            onPrimary = Color.White
        )

        setContent {
            val isDark = when (settings.themeMode) {
                ThemeModeOption.DARK -> true
                ThemeModeOption.LIGHT -> false
                ThemeModeOption.SYSTEM -> isSystemInDarkTheme()
            }
            MaterialTheme(
                colorScheme = if (isDark) highContrastDark else highContrastLight
            ) {
                TrackerScreen(
                    dao = dao,
                    settings = settings,
                    focusedCustomerId = focusId
                )
            }
        }
    }

    private fun startShiftService() {
        try {
            val serviceIntent = Intent(this, ShiftForegroundService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(serviceIntent)
            } else {
                startService(serviceIntent)
            }
        } catch (_: Exception) {
        }
    }

    companion object {
        const val EXTRA_FOCUS_CUSTOMER_ID = "extra_focus_customer_id"
    }
}
