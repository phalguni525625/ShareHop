package app.sharehop.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import app.sharehop.transfer.ConflictPolicy
import app.sharehop.transfer.ItemState
import app.sharehop.transfer.JobState
import app.sharehop.transfer.TransferMode

@Entity(tableName = "servers")
data class ServerEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val nickname: String,
    val host: String,
    val port: Int,
    val share: String,
    val domain: String?,
    val username: String,
    /** Keystore-encrypted password (AES-GCM, Base64). Never plaintext. */
    val passwordBlob: String?,
    val requireEncryption: Boolean,
    val createdAt: Long,
)

@Entity(tableName = "favorites")
data class FavoriteEntity(
    @PrimaryKey val key: String,
    val fsId: String,
    val dirId: String,
    val title: String,
    val createdAt: Long,
)

@Entity(tableName = "transfer_jobs")
data class JobEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val mode: TransferMode,
    val srcFsId: String,
    val srcParentId: String,
    val destFsId: String,
    val destDirId: String,
    val destLabel: String,
    val policy: ConflictPolicy,
    val state: JobState,
    val planned: Boolean,
    val totalBytes: Long,
    val doneBytes: Long,
    val totalItems: Int,
    val doneItems: Int,
    val failedItems: Int,
    val skippedItems: Int,
    val createdAt: Long,
    val finishedAt: Long,
    val error: String?,
)

@Entity(
    tableName = "transfer_sources", primaryKeys = ["jobId", "idx"],
    foreignKeys = [ForeignKey(JobEntity::class, ["id"], ["jobId"], onDelete = ForeignKey.CASCADE)],
)
data class SourceEntity(val jobId: Long, @ColumnInfo(name = "idx") val index: Int, val srcId: String, val name: String, val isDirectory: Boolean)

@Entity(
    tableName = "transfer_items",
    foreignKeys = [ForeignKey(JobEntity::class, ["id"], ["jobId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index(value = ["jobId", "state", "id"])],
)
data class ItemEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val jobId: Long,
    val rootIndex: Int,
    val srcId: String,
    val srcParentId: String,
    val name: String,
    val relDir: String,
    val isDirectory: Boolean,
    val size: Long,
    val srcModified: Long,
    val bytesDone: Long,
    val state: ItemState,
    val destName: String?,
    val conflictResolved: Boolean,
    val overwrite: Boolean,
    val attempts: Int,
    val error: String?,
)

data class StatsRow(val totalBytes: Long, val doneBytes: Long, val totalFiles: Int, val doneFiles: Int, val failedFiles: Int, val skippedFiles: Int, val failedDirs: Int)
