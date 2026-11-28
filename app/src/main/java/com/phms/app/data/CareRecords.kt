package com.phms.app.data

import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "care_records", foreignKeys = [ForeignKey(entity = UserEntity::class, parentColumns = ["id"], childColumns = ["userId"], onDelete = ForeignKey.CASCADE)], indices = [Index("userId")])
internal data class CareRecord(@PrimaryKey(autoGenerate = true) val id: Long = 0, val userId: Long, val kind: String, val title: String, val details: String, val status: String, val created: Long = System.currentTimeMillis())

@Dao
internal interface CareDao {
    @Query("SELECT * FROM care_records WHERE userId = :userId AND kind = :kind ORDER BY id DESC")
    fun observe(userId: Long, kind: String): Flow<List<CareRecord>>
    @Query("SELECT * FROM care_records WHERE userId = :userId AND kind IN ('medication', 'communication', 'outgoing', 'designee') ORDER BY id")
    suspend fun backupRecords(userId: Long): List<CareRecord>

    @Query("SELECT id FROM care_records WHERE userId = :userId AND kind = 'medication'")
    suspend fun medicationIdsForRestore(userId: Long): List<Long>

    @Query("DELETE FROM care_records WHERE userId = :userId AND kind IN ('medication', 'communication', 'outgoing')")
    suspend fun deleteRestoredRecords(userId: Long)

    @Query("UPDATE care_records SET status = 'Recorded', details = :details, created = :at WHERE id = :id AND userId = :userId AND kind = 'medication' AND status = 'Paused after restore'")
    suspend fun resumeRestoredDose(id: Long, userId: Long, details: String, at: Long): Int

    @Query("UPDATE care_records SET status = 'Skipped when reminders resumed', details = :details WHERE id = :id AND userId = :userId AND kind = 'medication' AND status = 'Paused after restore'")
    suspend fun archiveRestoredDose(id: Long, userId: Long, details: String): Int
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

    /** [userId]'s open (Recorded) medication doses: the account's active medication series. */
    @Query("SELECT * FROM care_records WHERE userId = :userId AND kind = 'medication' AND status = 'Recorded' ORDER BY id")
    suspend fun openDoses(userId: Long): List<CareRecord>

    /**
     * Dose-time interaction check (MON-001 / MON-002): compare-and-set on a dose's schedule JSON in
     * ANY status, because the check must survive Taken, Missed and Overdue. Owner and kind are fixed.
     */
    @Query("UPDATE care_records SET details = :details WHERE id = :id AND kind = 'medication' AND details = :expected")
    suspend fun updateDoseCheck(id: Long, expected: String, details: String): Int

    /**
     * Doses of every account that may still need their dose-time check, due by [now], by id after
     * [afterId]: an explicit pending or failed state, or a legacy open dose with no state. Each row is
     * then decoded strictly; this filter only narrows the scan.
     */
    @Query("""
        SELECT * FROM care_records WHERE kind = 'medication' AND status != 'Paused after restore' AND created <= :now AND id > :afterId
          AND details NOT LIKE '%"restoredHistory":true%'
          AND (details LIKE '%"doseCheck":"pending"%' OR details LIKE '%"doseCheck":"failed"%'
               OR (status = 'Recorded' AND details NOT LIKE '%"doseCheck"%'))
        ORDER BY id LIMIT :limit
    """)
    suspend fun doseCheckCandidates(now: Long, afterId: Long, limit: Int): List<CareRecord>

    /** Background reminders only: the row by id, whose persisted [CareRecord.userId] is the owner. */
    @Query("SELECT * FROM care_records WHERE id = :id")
    suspend fun byId(id: Long): CareRecord?

    /** Designee contacts of [userId] (Designee Delivery Stage 2), oldest first. Every other kind is untouched. */
    @Query("SELECT * FROM care_records WHERE userId = :userId AND kind = 'designee' ORDER BY id")
    suspend fun designees(userId: Long): List<CareRecord>

    @Query("SELECT * FROM care_records WHERE userId = :userId AND kind = 'designee' ORDER BY id")
    fun observeDesignees(userId: Long): Flow<List<CareRecord>>

    /** One designee contact, only if it is [userId]'s. */
    @Query("SELECT * FROM care_records WHERE id = :id AND userId = :userId AND kind = 'designee'")
    suspend fun designee(id: Long, userId: Long): CareRecord?

    /** Compare-and-set on a designee contact's stored details and status; owner and kind are fixed. */
    @Query("""
        UPDATE care_records SET details = :details, status = :status
        WHERE id = :id AND userId = :userId AND kind = 'designee' AND details = :expectedDetails AND status = :expectedStatus
    """)
    suspend fun updateDesignee(id: Long, userId: Long, expectedDetails: String, expectedStatus: String, details: String, status: String): Int

    @Query("DELETE FROM care_records WHERE id = :id AND userId = :userId AND kind = 'designee'")
    suspend fun deleteDesignee(id: Long, userId: Long): Int

    /** Compare-and-set on a still-open dose's schedule (the persisted reminder count). */
    @Query("UPDATE care_records SET details = :details WHERE id = :id AND kind = 'medication' AND status = 'Recorded' AND details = :expected")
    suspend fun updateDetails(id: Long, expected: String, details: String): Int
}
