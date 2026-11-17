package com.phms.app.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import com.phms.app.data.dao.LoginLogDao
import com.phms.app.data.dao.UserDao
import com.phms.app.data.dao.VitalLimitDao
import com.phms.app.data.dao.VitalSignDao
import com.phms.app.data.entity.LoginLogEntity
import com.phms.app.data.entity.UserEntity
import com.phms.app.data.entity.VitalLimitEntity
import com.phms.app.data.entity.VitalSignEntity

/**
 * The single on-device PHMS database (`phms.db`), shared by every registered user on the device.
 * Contract: docs/engineering.md section 3.
 *
 * Versioning: schemas are exported to `app/schemas/` (one JSON per version, committed to Git).
 * Any change to an entity requires bumping [version] and adding a migration that keeps existing
 * data. There is intentionally no `fallbackToDestructiveMigration()`: it would erase health records.
 *
 * Room turns on SQLite foreign-key enforcement for this database, so `CASCADE` deletes and
 * owner checks apply.
 */
@Database(
    entities = [
        UserEntity::class,
        LoginLogEntity::class,
        VitalSignEntity::class,
        VitalLimitEntity::class,
    ],
    version = 1,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {

    abstract fun userDao(): UserDao
    abstract fun loginLogDao(): LoginLogDao
    abstract fun vitalSignDao(): VitalSignDao
    abstract fun vitalLimitDao(): VitalLimitDao

    companion object {
        const val DATABASE_NAME = "phms.db"

        @Volatile
        private var instance: AppDatabase? = null

        /** Returns the process-wide database instance, creating it on first use. */
        fun getInstance(context: Context): AppDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    DATABASE_NAME,
                ).build().also { instance = it }
            }
    }
}
