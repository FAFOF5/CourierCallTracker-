package com.courier.calltracker.data

import androidx.room.Entity
import androidx.room.PrimaryKey
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object CustomerStatus {
    const val PENDING_RETRY = "PENDING_RETRY"
    const val WAITING_LOCATION = "WAITING_LOCATION"
    const val MEETING = "MEETING"
    const val SCHEDULED_PICKUP = "SCHEDULED_PICKUP" // موعد محدد / مستودع أو نقطة تسليم
    const val VERBAL_CANCEL = "VERBAL_CANCEL"
    const val COMPLETED_3X = "COMPLETED_3X"
    const val DELIVERED = "DELIVERED"
}

@Entity(tableName = "customers")
data class CustomerEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val phoneNumber: String,
    val contactName: String = "",
    val dayKey: String = formatDayKey(System.currentTimeMillis()),
    val attemptsCount: Int = 0,
    val maxAttempts: Int = 3,
    val status: String = CustomerStatus.PENDING_RETRY,
    val isUrgent: Boolean = false,
    val areaName: String = "",
    val areaCallCount: Int = 0,
    val meetingPlace: String = "",
    val scheduledLabel: String = "",
    val scheduledTimestamp: Long? = null,
    val dispositionReason: String = "",
    val quickNote: String = "",
    val orderNumber: String = "",
    val orderPrice: String = "",
    val last4Digits: String = "",
    val isPaid: Boolean = false,
    val orderSource: String = "",
    val deliveryCount: Int = 0,
    val hasSavedLocation: Boolean = false,
    val lastCallTimestamp: Long? = null,
    val nextRetryTimestamp: Long? = null,
    val locationPromisedAt: Long? = null,
    val updatedAt: Long = System.currentTimeMillis()
) {
    fun hasImportantOrderDetails(): Boolean {
        return orderNumber.isNotBlank() ||
            orderPrice.isNotBlank() ||
            last4Digits.isNotBlank() ||
            orderSource.isNotBlank() ||
            isPaid
    }

    companion object {
        fun formatDayKey(timestampMs: Long): String {
            return SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(timestampMs))
        }
    }
}
