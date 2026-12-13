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

enum class OverlaySizeMode {
    COMPACT, LARGE
}

class AppSettingsStore(context: Context) {

    private val prefs = context.getSharedPreferences("courier_settings_prefs", Context.MODE_PRIVATE)

    var maxAttempts by mutableStateOf(prefs.getInt("max_attempts", 3).coerceIn(1, 10))
        private set

    var retryDelayMinutes by mutableStateOf(prefs.getInt("retry_delay_minutes", 120).coerceAtLeast(1))
        private set

    var ringAlertSeconds by mutableStateOf(prefs.getInt("ring_alert_seconds", 20).coerceIn(3, 120))
        private set

    var overlayAutoCloseSeconds by mutableStateOf(prefs.getInt("overlay_auto_close_seconds", 20).coerceIn(5, 180))
        private set

    var themeMode by mutableStateOf(
        runCatching {
            ThemeModeOption.valueOf(prefs.getString("theme_mode", ThemeModeOption.SYSTEM.name) ?: ThemeModeOption.SYSTEM.name)
        }.getOrDefault(ThemeModeOption.SYSTEM)
    )
        private set

    var floatingOverlayEnabled by mutableStateOf(prefs.getBoolean("floating_overlay_enabled", true))
        private set

    var overlaySizeMode by mutableStateOf(
        runCatching {
            OverlaySizeMode.valueOf(prefs.getString("overlay_size_mode", OverlaySizeMode.LARGE.name) ?: OverlaySizeMode.LARGE.name)
        }.getOrDefault(OverlaySizeMode.LARGE)
    )
        private set

    var unknownNumberLabel by mutableStateOf(
        prefs.getString("unknown_number_label", "رقم جديد لم يتم الاتصال به") ?: "رقم جديد لم يتم الاتصال به"
    )
        private set

    var areas by mutableStateOf(loadStringList("custom_areas", listOf("حاكمة", "الدغارير", "مختارة", "أبو حجر", "إسكان رمادة")))
        private set

    var meetingPlaces by mutableStateOf(loadStringList("meeting_places", listOf("الدغارير", "حكمي", "أبو حجر", "صامطة", "المستودع")))
        private set

    var quickNotePresets by mutableStateOf(
        loadStringList("quick_note_presets", listOf("آخر 4 أرقام:", "رقم طلبية:", "السعر:", "عند الباب"))
    )
        private set

    var dispositionReasons by mutableStateOf(
        loadStringList("disposition_reasons", listOf("مشغول", "مغلق", "خارج التغطية", "رقم خطأ"))
    )
        private set

    var scenarios by mutableStateOf(loadScenarios())
        private set

    private fun loadStringList(key: String, defaults: List<String>): List<String> {
        val raw = prefs.getString(key, null) ?: return defaults
        if (raw.isBlank()) return emptyList()
        return raw.split("||").map { it.trim() }.filter { it.isNotEmpty() }
    }

    private fun saveStringList(key: String, list: List<String>) {
        prefs.edit().putString(key, list.map { it.trim() }.filter { it.isNotEmpty() }.joinToString("||")).apply()
    }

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
        newOverlayAutoCloseSeconds: Int,
        newThemeMode: ThemeModeOption,
        newOverlayEnabled: Boolean,
        newOverlaySizeMode: OverlaySizeMode,
        newUnknownLabel: String
    ) {
        val clampedAttempts = newMaxAttempts.coerceIn(1, 10)
        val clampedDelay = newRetryDelayMinutes.coerceAtLeast(1)
        val clampedRing = newRingAlertSeconds.coerceIn(3, 120)
        val clampedAutoClose = newOverlayAutoCloseSeconds.coerceIn(5, 180)
        val cleanUnknown = newUnknownLabel.trim().ifBlank { "رقم جديد لم يتم الاتصال به" }

        maxAttempts = clampedAttempts
        retryDelayMinutes = clampedDelay
        ringAlertSeconds = clampedRing
        overlayAutoCloseSeconds = clampedAutoClose
        themeMode = newThemeMode
        floatingOverlayEnabled = newOverlayEnabled
        overlaySizeMode = newOverlaySizeMode
        unknownNumberLabel = cleanUnknown

        prefs.edit()
            .putInt("max_attempts", clampedAttempts)
            .putInt("retry_delay_minutes", clampedDelay)
            .putInt("ring_alert_seconds", clampedRing)
            .putInt("overlay_auto_close_seconds", clampedAutoClose)
            .putString("theme_mode", newThemeMode.name)
            .putBoolean("floating_overlay_enabled", newOverlayEnabled)
            .putString("overlay_size_mode", newOverlaySizeMode.name)
            .putString("unknown_number_label", cleanUnknown)
            .apply()
    }

    fun toggleOverlaySize(): OverlaySizeMode {
        val next = if (overlaySizeMode == OverlaySizeMode.LARGE) OverlaySizeMode.COMPACT else OverlaySizeMode.LARGE
        overlaySizeMode = next
        prefs.edit().putString("overlay_size_mode", next.name).apply()
        return next
    }

    fun updateAreas(newAreas: List<String>) {
        val clean = newAreas.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        areas = clean
        saveStringList("custom_areas", clean)
    }

    fun updateMeetingPlaces(newPlaces: List<String>) {
        val clean = newPlaces.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        meetingPlaces = clean
        saveStringList("meeting_places", clean)
    }

    fun updateQuickNotePresets(newPresets: List<String>) {
        val clean = newPresets.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        quickNotePresets = clean
        saveStringList("quick_note_presets", clean)
    }

    fun updateDispositionReasons(newReasons: List<String>) {
        val clean = newReasons.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        dispositionReasons = clean
        saveStringList("disposition_reasons", clean)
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
