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
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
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
    val errorMessage: String = "",
    val cameraModel: String = "",
    val captureDate: String = "",
    val jpegTargetMp: Int = 0,
    val hdrMode: Int = 0,
    val videoTargetHeight: Int = 0,
    val videoLutId: String = "",
) {
    companion object {
        const val STATUS_QUEUED = 0
        const val STATUS_DOWNLOADING = 1
        const val STATUS_PAUSED = 2
        const val STATUS_DONE = 3
        const val STATUS_FAILED = 4
        const val STATUS_USER_PAUSED = 5
        const val STATUS_PROCESSING = 6

        fun statusName(status: Int): String = when (status) {
            STATUS_QUEUED -> "排队中"
            STATUS_DOWNLOADING -> "下载中"
            STATUS_PAUSED -> "等待续传"
            STATUS_DONE -> "已完成"
            STATUS_FAILED -> "失败"
            STATUS_USER_PAUSED -> "已暂停"
            STATUS_PROCESSING -> "转码中"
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

    @Query("SELECT * FROM transfer_jobs WHERE id = :id LIMIT 1")
    suspend fun findById(id: Long): TransferJob?

    @Query(
        "SELECT * FROM transfer_jobs WHERE handle = :handle AND jpegTargetMp = :jpegTargetMp " +
            "AND hdrMode = :hdrMode AND videoTargetHeight = :videoTargetHeight " +
            "AND videoLutId = :videoLutId AND status IN (0, 1, 2, 5, 6) LIMIT 1"
    )
    suspend fun findActiveByHandle(
        handle: Long,
        jpegTargetMp: Int = 0,
        hdrMode: Int = 0,
        videoTargetHeight: Int = 0,
        videoLutId: String = "",
    ): TransferJob?

    @Query("SELECT * FROM transfer_jobs ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<TransferJob>>

    @Query("SELECT * FROM transfer_jobs WHERE status = :status ORDER BY createdAt ASC")
    suspend fun byStatus(status: Int): List<TransferJob>

    @Query("UPDATE transfer_jobs SET status = :status, transferredBytes = :bytes WHERE id = :id")
    suspend fun updateProgress(id: Long, status: Int, bytes: Long)

    @Query("UPDATE transfer_jobs SET status = :status, transferredBytes = :bytes, errorMessage = :errorMessage WHERE id = :id")
    suspend fun updateFailure(id: Long, status: Int, bytes: Long, errorMessage: String)

    @Query("DELETE FROM transfer_jobs WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("DELETE FROM transfer_jobs WHERE status = 3")
    suspend fun clearCompleted()
}

@Database(entities = [TransferJob::class], version = 5, exportSchema = false)
abstract class TransferDatabase : androidx.room.RoomDatabase() {
    abstract fun transferDao(): TransferDao

    companion object {
        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE transfer_jobs ADD COLUMN errorMessage TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE transfer_jobs ADD COLUMN cameraModel TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE transfer_jobs ADD COLUMN captureDate TEXT NOT NULL DEFAULT ''")
            }
        }

        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE transfer_jobs ADD COLUMN jpegTargetMp INTEGER NOT NULL DEFAULT 0")
            }
        }

        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE transfer_jobs ADD COLUMN hdrMode INTEGER NOT NULL DEFAULT 0")
            }
        }

        private val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE transfer_jobs ADD COLUMN videoTargetHeight INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE transfer_jobs ADD COLUMN videoLutId TEXT NOT NULL DEFAULT ''")
            }
        }

        fun build(context: Context): TransferDatabase =
            Room.databaseBuilder(context, TransferDatabase::class.java, "nikonsnap.db")
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5)
                .build()
    }
}
