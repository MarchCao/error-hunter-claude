package top.haice.errorhunter.claude.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        ChildEntity::class,
        KnowledgeNodeEntity::class,
        QuestionEntity::class,
        QuestionAttemptEntity::class,
        ErrorSummaryEntity::class,
        ReviewStateEntity::class,
        ReviewHistoryEntity::class,
        AnalysisRecordEntity::class,
        PracticeSessionEntity::class,
        PrintBatchEntity::class,
        PrintBatchItemEntity::class,
    ],
    version = 3,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun errorDao(): ErrorDao

    companion object {
        const val FILE_NAME = "error_hunter.db"

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS analysis_record (requestId TEXT NOT NULL PRIMARY KEY, questionId TEXT NOT NULL, draftRevision INTEGER NOT NULL, status TEXT NOT NULL, responseJson TEXT, createdAt INTEGER NOT NULL, FOREIGN KEY(questionId) REFERENCES question(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_analysis_record_questionId ON analysis_record(questionId)")
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS practice_session (id TEXT NOT NULL PRIMARY KEY, questionId TEXT NOT NULL, kind TEXT NOT NULL, day TEXT NOT NULL, stateRevision INTEGER NOT NULL, questionRevision INTEGER NOT NULL, hintUsed INTEGER NOT NULL, answerRevealed INTEGER NOT NULL, submitted INTEGER NOT NULL, responseText TEXT, finished INTEGER NOT NULL, FOREIGN KEY(questionId) REFERENCES question(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_practice_session_questionId ON practice_session(questionId)")
                db.execSQL("CREATE TABLE IF NOT EXISTS print_batch (id TEXT NOT NULL PRIMARY KEY, childId TEXT NOT NULL, batchNo TEXT NOT NULL, createdAt INTEGER NOT NULL, filterJson TEXT NOT NULL, studentPdfPath TEXT, parentPdfPath TEXT, status TEXT NOT NULL, FOREIGN KEY(childId) REFERENCES child(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_print_batch_childId_createdAt ON print_batch(childId,createdAt)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_print_batch_batchNo ON print_batch(batchNo)")
                db.execSQL("CREATE TABLE IF NOT EXISTS print_batch_item (id TEXT NOT NULL PRIMARY KEY, batchId TEXT NOT NULL, questionId TEXT NOT NULL, questionRevision INTEGER NOT NULL, stateRevisionAtExport INTEGER NOT NULL, orderNo INTEGER NOT NULL, questionSnapshotJson TEXT NOT NULL, result TEXT, recordedAt INTEGER, eventId TEXT, FOREIGN KEY(batchId) REFERENCES print_batch(id) ON UPDATE NO ACTION ON DELETE CASCADE, FOREIGN KEY(questionId) REFERENCES question(id) ON UPDATE NO ACTION ON DELETE NO ACTION)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_print_batch_item_batchId_questionId ON print_batch_item(batchId,questionId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_print_batch_item_questionId ON print_batch_item(questionId)")
            }
        }

        /**
         * 正式库：不调用 fallbackToDestructiveMigration / fallbackToDestructiveMigrationOnDowngrade
         * （设计书 §6 禁止任何静默破坏性迁移）。后续版本必须提供显式 Migration 并带升级测试。
         */
        fun open(context: Context, fileName: String = FILE_NAME): AppDatabase =
            Room.databaseBuilder(context.applicationContext, AppDatabase::class.java, fileName)
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3).build()
    }
}
