package com.courier.calltracker.data

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

data class WhatsAppScenario(
    val slot: Int,
    val label: String,
    val message: String
)

enum class ThemeModeOption {
    SYSTEM, LIGHT, DARK
}

class AppSettingsStore(context: Context) {

    private val prefs = context.getSharedPreferences("courier_settings_prefs", Context.MODE_PRIVATE)

    var maxAttempts by mutableStateOf(prefs.getInt("max_attempts", 3).coerceIn(1, 10))
        private set

    var retryDelayMinutes by mutableStateOf(prefs.getInt("retry_delay_minutes", 120).coerceAtLeast(1))
        private set

    var ringAlertSeconds by mutableStateOf(prefs.getInt("ring_alert_seconds", 20).coerceIn(3, 120))
        private set

    var themeMode by mutableStateOf(
        runCatching {
            ThemeModeOption.valueOf(prefs.getString("theme_mode", ThemeModeOption.SYSTEM.name) ?: ThemeModeOption.SYSTEM.name)
        }.getOrDefault(ThemeModeOption.SYSTEM)
    )
        private set

    var floatingOverlayEnabled by mutableStateOf(prefs.getBoolean("floating_overlay_enabled", true))
        private set

    var scenarios by mutableStateOf(loadScenarios())
        private set

    private fun loadScenarios(): List<WhatsAppScenario> {
        val defaults = listOf(
            WhatsAppScenario(1, "الموقع وصورة الباب", "السلام عليكم، معك مندوب التوصيل. فضلاً أرسل موقعك الحالي وصورة الباب لتسليم شحنتك."),
            WhatsAppScenario(2, "محاولات اتصال متكررة", "السلام عليكم، حاولت الاتصال بك مراراً ولم يتم الرد. الرجاء التواصل معي لتسليم شحنتك."),
            WhatsAppScenario(3, "تأكيد إلغاء الطلب", "السلام عليكم، حسب مكالمتنا بخصوص إلغاء الطلب، فضلاً أكد هنا لتحديث حالة الشحنة."),
            WhatsAppScenario(4, "سيناريو 4", ""),
            WhatsAppScenario(5, "سيناريو 5", ""),
            WhatsAppScenario(6, "سيناريو 6", "")
        )
        return defaults.map { def ->
            val savedLabel = prefs.getString("wa_label_${def.slot}", def.label) ?: def.label
            val savedMsg = prefs.getString("wa_msg_${def.slot}", def.message) ?: def.message
            WhatsAppScenario(def.slot, savedLabel, savedMsg)
        }
    }

    fun updateGeneralSettings(
        newMaxAttempts: Int,
        newRetryDelayMinutes: Int,
        newRingAlertSeconds: Int,
        newThemeMode: ThemeModeOption,
        newOverlayEnabled: Boolean
    ) {
        val clampedAttempts = newMaxAttempts.coerceIn(1, 10)
        val clampedDelay = newRetryDelayMinutes.coerceAtLeast(1)
        val clampedRing = newRingAlertSeconds.coerceIn(3, 120)

        maxAttempts = clampedAttempts
        retryDelayMinutes = clampedDelay
        ringAlertSeconds = clampedRing
        themeMode = newThemeMode
        floatingOverlayEnabled = newOverlayEnabled

        prefs.edit()
            .putInt("max_attempts", clampedAttempts)
            .putInt("retry_delay_minutes", clampedDelay)
            .putInt("ring_alert_seconds", clampedRing)
            .putString("theme_mode", newThemeMode.name)
            .putBoolean("floating_overlay_enabled", newOverlayEnabled)
            .apply()
    }

    fun saveScenarios(updated: List<WhatsAppScenario>) {
        val normalized = updated.take(6)
        scenarios = normalized
        val editor = prefs.edit()
        normalized.forEach { item ->
            editor.putString("wa_label_${item.slot}", item.label.trim())
            editor.putString("wa_msg_${item.slot}", item.message.trim())
        }
        editor.apply()
    }
}
