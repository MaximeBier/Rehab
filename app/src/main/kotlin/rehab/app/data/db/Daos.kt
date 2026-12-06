package rehab.app.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update

@Dao
interface UsageIntervalDao {
    @Query("SELECT * FROM usage_intervals WHERE open = 1 OR end_utc >= :fromUtc ORDER BY start_utc")
    fun since(fromUtc: Long): List<UsageIntervalEntity>

    @Query("SELECT * FROM usage_intervals WHERE open = 1 LIMIT 1")
    fun open(): UsageIntervalEntity?

    @Query("SELECT * FROM usage_intervals ORDER BY start_utc DESC LIMIT :limit")
    fun latest(limit: Int): List<UsageIntervalEntity>

    @Insert fun insert(e: UsageIntervalEntity): Long
    @Update fun update(e: UsageIntervalEntity)

    @Query("DELETE FROM usage_intervals WHERE id = :id")
    fun delete(id: Long)

    @Query("DELETE FROM usage_intervals WHERE open = 0 AND end_utc < :beforeUtc")
    fun purgeBefore(beforeUtc: Long)

    /** Mise à jour sans toucher à la colonne `test` : l'entité complète écraserait le marquage de la ligne. */
    @Query("UPDATE usage_intervals SET target_id = :targetId, start_utc = :startUtc, end_utc = :endUtc, open = :open WHERE id = :id")
    fun updateInterval(id: Long, targetId: String, startUtc: Long, endUtc: Long, open: Boolean)

    @Query("SELECT id FROM usage_intervals WHERE test = 1")
    fun testIds(): List<Long>

    @Query("SELECT COUNT(*) FROM usage_intervals WHERE test = 1")
    fun countTest(): Int

    @Query("DELETE FROM usage_intervals WHERE test = 1")
    fun deleteTest()
}

@Dao
interface EventDao {
    @Insert fun insert(e: EventEntity)

    @Query("SELECT * FROM events ORDER BY at_utc, id")
    fun all(): List<EventEntity>

    @Query("SELECT * FROM events WHERE at_utc >= :fromUtc ORDER BY at_utc, id")
    fun since(fromUtc: Long): List<EventEntity>

    @Query("SELECT * FROM events WHERE type = 'RELAPSE' ORDER BY at_utc, id")
    fun relapses(): List<EventEntity>

    @Query("SELECT COUNT(*) FROM events WHERE type = 'ERROR' AND test = 0")
    fun countErrors(): Int

    @Query("DELETE FROM events WHERE id IN (SELECT id FROM events WHERE type = 'ERROR' AND test = 0 ORDER BY at_utc, id LIMIT :n)")
    fun deleteOldestErrors(n: Int)

    @Query("SELECT * FROM events WHERE test = 1")
    fun testEvents(): List<EventEntity>

    @Query("SELECT COUNT(*) FROM events WHERE test = 1")
    fun countTest(): Int

    @Query("DELETE FROM events WHERE test = 1")
    fun deleteTest()
}

@Dao
interface StreakRecordDao {
    @Query("SELECT * FROM streak_record WHERE id = 1")
    fun get(): StreakRecordEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsert(e: StreakRecordEntity)
}
