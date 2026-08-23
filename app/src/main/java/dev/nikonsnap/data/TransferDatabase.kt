package dev.nikonsnap.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "transfer_jobs")
data class TransferJob(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val handle: Long,
    val storageId: Long,
    val filename: String,
    val format: Int,
    val totalBytes: Long,
    var transferredBytes: Long = 0,
    var status: Int = STATUS_QUEUED,
    var createdAt: Long = System.currentTimeMillis(),
    var finishedAt: Long = 0,
    val localPath: String = "",
) {
    companion object {
        const val STATUS_QUEUED = 0
        const val STATUS_DOWNLOADING = 1
        const val STATUS_PAUSED = 2
        const val STATUS_DONE = 3
        const val STATUS_FAILED = 4

        fun statusName(status: Int): String = when (status) {
            STATUS_QUEUED -> "排队中"
            STATUS_DOWNLOADING -> "下载中"
            STATUS_PAUSED -> "已暂停"
            STATUS_DONE -> "已完成"
            STATUS_FAILED -> "失败"
            else -> "未知"
        }
    }
}

@Dao
interface TransferDao {
    @Insert
    suspend fun insert(job: TransferJob): Long

    @Update
    suspend fun update(job: TransferJob)

    @Query("SELECT * FROM transfer_jobs WHERE handle = :handle AND status IN (0, 1, 2) LIMIT 1")
    suspend fun findActiveByHandle(handle: Long): TransferJob?

    @Query("SELECT * FROM transfer_jobs ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<TransferJob>>

    @Query("SELECT * FROM transfer_jobs WHERE status = :status ORDER BY createdAt DESC")
    suspend fun byStatus(status: Int): List<TransferJob>

    @Query("UPDATE transfer_jobs SET status = :status, transferredBytes = :bytes WHERE id = :id")
    suspend fun updateProgress(id: Long, status: Int, bytes: Long)

    @Query("DELETE FROM transfer_jobs WHERE id = :id")
    suspend fun delete(id: Long)
}

@Database(entities = [TransferJob::class], version = 1, exportSchema = false)
abstract class TransferDatabase : androidx.room.RoomDatabase() {
    abstract fun transferDao(): TransferDao

    companion object {
        fun build(context: Context): TransferDatabase =
            Room.databaseBuilder(context, TransferDatabase::class.java, "nikonsnap.db").build()
    }
}
