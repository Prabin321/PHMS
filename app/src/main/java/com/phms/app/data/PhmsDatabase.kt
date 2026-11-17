package com.phms.app.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Room
import androidx.room.RoomDatabase

@Entity(
    tableName = "users",
    indices = [Index("loginIdKey", unique = true), Index("emailKey", unique = true)]
)
internal data class UserEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val firstName: String,
    val lastName: String,
    val loginId: String,
    val loginIdKey: String,
    val email: String,
    val emailKey: String,
    val phoneRegion: String,
    val phoneDialingCode: String,
    val phoneText: String,
    val passwordHash: ByteArray,
    val passwordSalt: ByteArray,
    val securityQuestion: String,
    val securityAnswerHash: ByteArray,
    val securityAnswerSalt: ByteArray
)

@Dao
internal interface UserDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(user: UserEntity): Long

    @androidx.room.Query("SELECT * FROM users WHERE id = :id")
    suspend fun findById(id: Long): UserEntity?
}

@Database(entities = [UserEntity::class], version = 1, exportSchema = true)
internal abstract class PhmsDatabase : RoomDatabase() {
    abstract fun userDao(): UserDao

    companion object {
        const val NAME = "phms.db"
        @Volatile private var instance: PhmsDatabase? = null

        fun get(context: Context): PhmsDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(
                context.applicationContext,
                PhmsDatabase::class.java,
                NAME
            ).build().also { instance = it }
        }
    }
}
