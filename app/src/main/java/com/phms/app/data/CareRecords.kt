package com.phms.app.data

import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "care_records", foreignKeys = [ForeignKey(entity = UserEntity::class, parentColumns = ["id"], childColumns = ["userId"], onDelete = ForeignKey.CASCADE)], indices = [Index("userId")])
internal data class CareRecord(@PrimaryKey(autoGenerate = true) val id: Long = 0, val userId: Long, val kind: String, val title: String, val details: String, val status: String, val created: Long = System.currentTimeMillis())

@Dao
internal interface CareDao {
    @Query("SELECT * FROM care_records WHERE userId = :userId AND kind = :kind ORDER BY id DESC")
    fun observe(userId: Long, kind: String): Flow<List<CareRecord>>
    @Query("SELECT * FROM care_records WHERE id = :id AND userId = :userId")
    suspend fun find(id: Long, userId: Long): CareRecord?
    @Query("SELECT * FROM care_records WHERE kind = 'medication' AND status = 'Recorded'")
    suspend fun pending(): List<CareRecord>
    @Query("UPDATE care_records SET status = 'Read' WHERE id = :id AND userId = :userId AND kind = 'communication'")
    suspend fun read(id: Long, userId: Long): Int
    @Query("SELECT * FROM care_records WHERE userId = :userId AND kind = 'medication' AND status LIKE 'Taken%' ORDER BY id DESC")
    fun taken(userId: Long): List<CareRecord>
    @Query("UPDATE care_records SET status = status || ' @ ' || :at WHERE id = :id AND userId = :userId AND kind = 'medication' AND status LIKE 'Taken%'")
    suspend fun recordAcknowledgement(id: Long, userId: Long, at: Long): Int
    @Insert suspend fun insert(record: CareRecord): Long
    @Query("UPDATE care_records SET status = :status WHERE id = :id AND userId = :userId AND kind = 'medication' AND status = 'Recorded'")
    suspend fun status(id: Long, userId: Long, status: String): Int
}
