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
    ],
    version = 2,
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

        /**
         * 正式库：不调用 fallbackToDestructiveMigration / fallbackToDestructiveMigrationOnDowngrade
         * （设计书 §6 禁止任何静默破坏性迁移）。后续版本必须提供显式 Migration 并带升级测试。
         */
        fun open(context: Context, fileName: String = FILE_NAME): AppDatabase =
            Room.databaseBuilder(context.applicationContext, AppDatabase::class.java, fileName)
                .addMigrations(MIGRATION_1_2).build()
    }
}
