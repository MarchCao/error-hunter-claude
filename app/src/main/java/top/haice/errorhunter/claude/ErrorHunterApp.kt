package top.haice.errorhunter.claude

import android.app.Application
import top.haice.errorhunter.claude.data.local.AppDatabase

/** 手动 DI：不使用 Hilt。 */
class ErrorHunterApp : Application() {
    lateinit var database: AppDatabase
        private set

    override fun onCreate() {
        super.onCreate()
        database = AppDatabase.open(this)
    }
}
