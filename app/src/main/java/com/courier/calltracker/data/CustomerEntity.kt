package com.courier.calltracker.data

import androidx.room.Entity
import androidx.room.PrimaryKey

object CustomerStatus {
    const val PENDING_RETRY = "PENDING_RETRY"       // لم يرد - بانتظار إعادة الاتصال كل ساعتين
    const val WAITING_LOCATION = "WAITING_LOCATION" // رد أو وعد بإرسال الموقع
    const val VERBAL_CANCEL = "VERBAL_CANCEL"       // قال كنسل شفهياً - لا يتصل به
    const val COMPLETED_3X = "COMPLETED_3X"         // أتم 3 محاولات دون رد
    const val DELIVERED = "DELIVERED"               // تم التسليم / انتهى
}

@Entity(tableName = "customers")
data class CustomerEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val phoneNumber: String,
    val attemptsCount: Int = 0,
    val maxAttempts: Int = 3,
    val status: String = CustomerStatus.PENDING_RETRY,
    val quickNote: String = "",
    val lastCallTimestamp: Long? = null,
    val nextRetryTimestamp: Long? = null,
    val locationPromisedAt: Long? = null,
    val updatedAt: Long = System.currentTimeMillis()
)
