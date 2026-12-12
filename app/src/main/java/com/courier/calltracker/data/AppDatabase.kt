package com.courier.calltracker.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import java.util.concurrent.ConcurrentHashMap

@Database(entities = [CustomerEntity::class], version = 3, exportSchema = false)
abstract class AppDatabase : RoomDatabase() {
    abstract fun customerDao(): CustomerDao

    companion object {
        @Volatile
        private var INSTANCE: AppDatabase? = null

        // كاش فوري في الذاكرة لسرعة ظهور النافذة العائمة بدون أي تأخير
        val fastMemoryCache = ConcurrentHashMap<String, CustomerEntity>()

        fun normalizePhone(raw: String): String {
            val digits = raw.replace(Regex("[^0-9]"), "")
            return when {
                digits.startsWith("9665") && digits.length == 12 -> "0${digits.drop(3)}"
                digits.startsWith("009665") && digits.length == 14 -> "0${digits.drop(5)}"
                else -> raw.replace(Regex("[^+0-9]"), "")
            }
        }

        fun getInstance(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "courier_tracker_db"
                )
                    .fallbackToDestructiveMigration()
                    .build()
                INSTANCE = instance
                instance
            }
        }
    }
}
