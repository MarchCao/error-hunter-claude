package top.haice.errorhunter.claude.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        ChildEntity::class,
        KnowledgeNodeEntity::class,
        QuestionEntity::class,
        QuestionAttemptEntity::class,
        ErrorSummaryEntity::class,
        ReviewStateEntity::class,
        ReviewHistoryEntity::class,
    ],
    version = 1,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun errorDao(): ErrorDao

    companion object {
        const val FILE_NAME = "error_hunter.db"

        /**
         * 正式库：不调用 fallbackToDestructiveMigration / fallbackToDestructiveMigrationOnDowngrade
         * （设计书 §6 禁止任何静默破坏性迁移）。后续版本必须提供显式 Migration 并带升级测试。
         */
        fun open(context: Context, fileName: String = FILE_NAME): AppDatabase =
            Room.databaseBuilder(context.applicationContext, AppDatabase::class.java, fileName).build()
    }
}
