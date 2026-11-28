package top.haice.errorhunter.claude.data.local

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/** C0 最小实体：证明 Room + KSP 在构建链中可用。C1 起扩展为完整数据模型。 */
@Entity(tableName = "child")
data class ChildEntity(
    @PrimaryKey val id: String,
    val nickname: String,
    val grade: Int,
    val curriculumId: String,
    val createdAt: Long,
)

@Dao
interface ChildDao {
    @Upsert
    suspend fun upsert(child: ChildEntity)

    @Query("SELECT * FROM child ORDER BY createdAt LIMIT 1")
    fun observeFirst(): Flow<ChildEntity?>

    @Query("SELECT COUNT(*) FROM child")
    suspend fun count(): Int
}

@Database(entities = [ChildEntity::class], version = 1, exportSchema = true)
abstract class AppDatabase : RoomDatabase() {
    abstract fun childDao(): ChildDao

    companion object {
        const val FILE_NAME = "error_hunter.db"

        /** 正式库：不调用 fallbackToDestructiveMigration（设计书 §6 禁止破坏性迁移）。 */
        fun open(context: Context): AppDatabase =
            Room.databaseBuilder(context.applicationContext, AppDatabase::class.java, FILE_NAME).build()
    }
}
