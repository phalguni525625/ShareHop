package app.sharehop.data.db

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface ServerDao {
    @Query("SELECT * FROM servers ORDER BY nickname COLLATE NOCASE") fun observeAll(): Flow<List<ServerEntity>>
    @Query("SELECT * FROM servers WHERE id = :id") suspend fun get(id: Long): ServerEntity?
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsert(e: ServerEntity): Long
    @Query("DELETE FROM servers WHERE id = :id") suspend fun delete(id: Long)
}

@Dao
interface FavoriteDao {
    @Query("SELECT * FROM favorites ORDER BY createdAt DESC") fun observeAll(): Flow<List<FavoriteEntity>>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsert(e: FavoriteEntity)
    @Query("DELETE FROM favorites WHERE `key` = :key") suspend fun delete(key: String)
}

@Dao
interface TransferDao {
    @Insert suspend fun insertJob(e: JobEntity): Long
    @Insert suspend fun insertSources(e: List<SourceEntity>)
    @Update suspend fun updateJob(e: JobEntity)
    @Query("UPDATE transfer_jobs SET doneBytes = :doneBytes, totalBytes = :totalBytes, doneItems = :doneItems, totalItems = :totalItems WHERE id = :id")
    suspend fun updateProgress(id: Long, doneBytes: Long, totalBytes: Long, doneItems: Int, totalItems: Int)
    @Query("SELECT * FROM transfer_jobs WHERE id = :id") suspend fun job(id: Long): JobEntity?
    @Query("SELECT id FROM transfer_jobs WHERE state = 'QUEUED' ORDER BY id LIMIT 1") suspend fun nextQueued(): Long?
    @Query("SELECT * FROM transfer_jobs ORDER BY id DESC") fun observeJobs(): Flow<List<JobEntity>>
    @Query("SELECT * FROM transfer_sources WHERE jobId = :jobId ORDER BY idx") suspend fun sources(jobId: Long): List<SourceEntity>

    @Insert suspend fun insertItems(e: List<ItemEntity>)
    @Update suspend fun updateItem(e: ItemEntity)
    @Query("SELECT * FROM transfer_items WHERE id = :id") suspend fun item(id: Long): ItemEntity?
    @Query("SELECT * FROM transfer_items WHERE jobId = :jobId AND id > :after AND state IN ('PENDING','IN_PROGRESS') ORDER BY id LIMIT :limit")
    suspend fun pending(jobId: Long, after: Long, limit: Int): List<ItemEntity>
    @Query("SELECT * FROM transfer_items WHERE jobId = :jobId AND id > :after ORDER BY id LIMIT :limit")
    suspend fun page(jobId: Long, after: Long, limit: Int): List<ItemEntity>
    @Query("SELECT * FROM transfer_items WHERE jobId = :jobId AND state = 'FAILED' ORDER BY id LIMIT :limit")
    suspend fun failed(jobId: Long, limit: Int): List<ItemEntity>

    @Query(
        """SELECT
        COALESCE(SUM(CASE WHEN state IN ('PENDING','IN_PROGRESS','DONE') THEN (CASE WHEN size > 0 THEN size ELSE 0 END) END), 0) AS totalBytes,
        COALESCE(SUM(CASE WHEN state IN ('PENDING','IN_PROGRESS','DONE') THEN bytesDone END), 0) AS doneBytes,
        COALESCE(SUM(CASE WHEN state IN ('PENDING','IN_PROGRESS','DONE') THEN 1 END), 0) AS totalFiles,
        COALESCE(SUM(CASE WHEN state = 'DONE' THEN 1 END), 0) AS doneFiles,
        COALESCE(SUM(CASE WHEN state = 'FAILED' THEN 1 END), 0) AS failedFiles,
        COALESCE(SUM(CASE WHEN state = 'SKIPPED' THEN 1 END), 0) AS skippedFiles,
        (SELECT COUNT(*) FROM transfer_items d WHERE d.jobId = :jobId AND d.isDirectory = 1 AND d.state = 'FAILED') AS failedDirs
        FROM transfer_items WHERE jobId = :jobId AND isDirectory = 0"""
    )
    suspend fun stats(jobId: Long): StatsRow

    @Query("UPDATE transfer_items SET state = 'PENDING', error = NULL, attempts = 0 WHERE jobId = :jobId AND state = 'FAILED'")
    suspend fun resetFailed(jobId: Long): Int
    @Query("UPDATE transfer_jobs SET state = 'QUEUED', error = NULL, finishedAt = 0 WHERE id = :jobId") suspend fun requeue(jobId: Long)
    @Query("UPDATE transfer_jobs SET state = 'QUEUED' WHERE state = 'RUNNING'") suspend fun resetRunning(): Int
    @Query("DELETE FROM transfer_jobs WHERE id = :id") suspend fun deleteJob(id: Long)
    @Query("DELETE FROM transfer_jobs WHERE state IN ('COMPLETED','COMPLETED_WITH_ERRORS','FAILED','CANCELLED')") suspend fun deleteFinished()
}
