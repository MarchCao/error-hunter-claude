package top.haice.errorhunter.claude

import android.content.Context
import top.haice.errorhunter.claude.data.ProxySettingsStore
import top.haice.errorhunter.claude.data.AnalysisClient
import top.haice.errorhunter.claude.data.CleanImageStore
import top.haice.errorhunter.claude.data.EvidenceStore
import top.haice.errorhunter.claude.data.ErrorRepository
import top.haice.errorhunter.claude.data.KnowledgeAssets
import top.haice.errorhunter.claude.data.local.AppDatabase
import top.haice.errorhunter.claude.domain.FamilyClock
import top.haice.errorhunter.claude.domain.KnowledgeTree
import top.haice.errorhunter.claude.domain.SystemFamilyClock

/** 手动依赖注入容器（不使用 Hilt）。生产环境永远使用 FaultInjector.NONE 和系统家庭时钟。 */
class AppContainer(private val context: Context) {
    val database: AppDatabase by lazy { AppDatabase.open(context) }
    val clock: FamilyClock = SystemFamilyClock()
    val contextForPdf: Context get() = context.applicationContext
    val cleanImages: CleanImageStore by lazy { CleanImageStore(context) }
    val proxySettings: ProxySettingsStore by lazy { ProxySettingsStore(context) }
    val recentAnalysis by lazy { top.haice.errorhunter.claude.data.RecentAnalysisGuard(context) }
    val analysisClient: AnalysisClient by lazy { AnalysisClient(recentAnalysis) }
    val originals: EvidenceStore by lazy { EvidenceStore(context) }
    val repository: ErrorRepository by lazy { ErrorRepository(database, clock, cleanImages = cleanImages, originals = originals) }
    private val recoveryMutex = kotlinx.coroutines.sync.Mutex()
    private var recovered = false
    suspend fun recoverPendingAnalysisOnce() {
        recoveryMutex.lock()
        try { if (!recovered) { repository.recoverInterruptedAnalysis(); recovered = true } }
        finally { recoveryMutex.unlock() }
    }
    val parentPin by lazy { top.haice.errorhunter.claude.data.ParentPinStore(context) }
    val practice by lazy { top.haice.errorhunter.claude.data.PracticeRepository(database, repository, clock) }
    val printBatches by lazy { top.haice.errorhunter.claude.data.PrintBatchRepository(database, repository, practice, clock) }
    val batchPdfs by lazy { top.haice.errorhunter.claude.data.BatchPdfFiles(context, cleanImages) }
    val backup by lazy { top.haice.errorhunter.claude.data.BackupManager(context,database,knowledgeTree.version) }
    val textbooks by lazy { top.haice.errorhunter.claude.data.TextbookRepository(context, database) }
    val knowledgeTree: KnowledgeTree by lazy { KnowledgeAssets.loadMathGrade5(context) }
}
