package top.haice.errorhunter.claude.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface ErrorDao {
    // ---- child ----
    @Insert
    suspend fun insertChild(child: ChildEntity)

    @Query("SELECT * FROM child ORDER BY createdAt LIMIT 1")
    fun observeChild(): Flow<ChildEntity?>

    @Query("SELECT * FROM child ORDER BY createdAt LIMIT 1")
    suspend fun firstChild(): ChildEntity?

    @Query("SELECT COUNT(*) FROM child")
    suspend fun childCount(): Int

    @Query("UPDATE child SET displayCounter = displayCounter + 1 WHERE id = :childId")
    suspend fun bumpDisplayCounter(childId: String): Int

    @Query("SELECT displayCounter FROM child WHERE id = :childId")
    suspend fun displayCounter(childId: String): Int

    // ---- knowledge_node ----
    @Upsert
    suspend fun upsertNodes(nodes: List<KnowledgeNodeEntity>)

    @Query("UPDATE knowledge_node SET active = 0 WHERE id NOT IN (:keepIds)")
    suspend fun deactivateNodesNotIn(keepIds: List<String>)

    @Query("SELECT COUNT(*) FROM knowledge_node WHERE treeVersion = :version AND active = 1")
    suspend fun activeNodeCount(version: String): Int

    @Query("SELECT COUNT(*) FROM knowledge_node")
    suspend fun nodeCount(): Int

    @Query("SELECT * FROM knowledge_node WHERE id = :id")
    suspend fun node(id: String): KnowledgeNodeEntity?

    @Query("SELECT * FROM knowledge_node WHERE active = 1 ORDER BY orderNo")
    fun observeActiveNodes(): Flow<List<KnowledgeNodeEntity>>

    // ---- question ----
    @Insert
    suspend fun insertQuestion(q: QuestionEntity)

    @Update
    suspend fun updateQuestion(q: QuestionEntity): Int

    /** 仅用于放弃未确认的草稿；外键 CASCADE 会一并清掉作答记录和错点卡草稿。 */
    @Query("DELETE FROM question WHERE id = :id")
    suspend fun deleteQuestion(id: String): Int

    @Query("SELECT cleanImagePath FROM question WHERE cleanImagePath IS NOT NULL")
    suspend fun cleanImagePaths(): List<String>

    @Query("SELECT * FROM question WHERE id = :id")
    suspend fun question(id: String): QuestionEntity?

    @Query("SELECT * FROM question WHERE id = :id")
    fun observeQuestion(id: String): Flow<QuestionEntity?>

    @Query(
        "SELECT * FROM question WHERE childId = :childId AND status != 'CONFIRMED' AND archivedAt IS NULL " +
            "ORDER BY updatedAt DESC",
    )
    fun observeDrafts(childId: String): Flow<List<QuestionEntity>>

    @Query(
        "SELECT * FROM question WHERE childId = :childId AND status = 'CONFIRMED' AND archivedAt IS NULL " +
            "ORDER BY displayNo DESC",
    )
    fun observeConfirmed(childId: String): Flow<List<QuestionEntity>>

    /** 错题本列表：题目 + 主知识点名 + 下次复习日期，一次查询。 */
    @Query(
        "SELECT q.id AS questionId, q.displayNo AS displayNo, q.stemText AS stemText, " +
            "n.name AS nodeName, r.nextReviewDate AS nextReviewDate, r.status AS reviewStatus, " +
            "q.primaryNodeId AS nodeId, e.errorType AS errorType " +
            "FROM question q " +
            "LEFT JOIN knowledge_node n ON n.id = q.primaryNodeId " +
            "LEFT JOIN review_state r ON r.questionId = q.id " +
            "LEFT JOIN error_summary e ON e.questionId = q.id " +
            "WHERE q.childId = :childId AND q.status = 'CONFIRMED' AND q.archivedAt IS NULL " +
            "ORDER BY q.displayNo DESC",
    )
    fun observeErrorBook(childId: String): Flow<List<ErrorBookRow>>

    @Query("SELECT COUNT(*) FROM question WHERE childId = :childId AND status = 'CONFIRMED' AND archivedAt IS NULL")
    fun observeConfirmedCount(childId: String): Flow<Int>

    @Query("SELECT COUNT(*) FROM question WHERE childId = :childId")
    suspend fun questionCount(childId: String): Int

    @Query("SELECT COUNT(*) FROM question WHERE status = 'CONFIRMED'")
    suspend fun confirmedCountAll(): Int

    @Query("SELECT * FROM question WHERE childId=:childId AND status='CONFIRMED' AND archivedAt IS NULL ORDER BY displayNo")
    suspend fun confirmed(childId: String): List<QuestionEntity>

    @Update
    suspend fun updateReviewState(state: ReviewStateEntity): Int

    @Query("SELECT * FROM review_history WHERE eventId=:id")
    suspend fun historyEvent(id: String): ReviewHistoryEntity?

    @Query("SELECT COUNT(*) FROM review_history h JOIN question q ON q.id=h.questionId WHERE q.childId=:childId AND h.source='APP' AND h.practiceKind='SCHEDULED' AND h.reviewedAt>=:start AND h.reviewedAt<:end")
    suspend fun formalAppCount(childId: String, start: Long, end: Long): Int

    @Query("SELECT DISTINCT questionId FROM review_history WHERE practiceKind='SCHEDULED' AND source='APP' AND reviewedAt>=:start AND reviewedAt<:end")
    suspend fun formalAppDone(start: Long, end: Long): List<String>

    @Query("SELECT h.questionId,h.result,h.source,h.stageBefore,h.stageAfter,h.eventId,q.displayNo,q.stemText,q.archivedAt,h.reviewedAt FROM review_history h JOIN question q ON q.id=h.questionId WHERE q.childId=:childId AND h.reviewedAt>=:start AND h.reviewedAt<:end AND h.result IN ('INDEPENDENT_CORRECT','HINT_CORRECT','WRONG','DONT_KNOW')")
    fun observeReviewActivity(childId:String,start:Long,end:Long): kotlinx.coroutines.flow.Flow<List<ReviewActivityRow>>

    @Query("SELECT * FROM practice_session WHERE id=:id")
    suspend fun practice(id: String): PracticeSessionEntity?

    @Query("SELECT * FROM practice_session WHERE questionId=:qid AND finished=0 ORDER BY id LIMIT 1")
    suspend fun openPractice(qid: String): PracticeSessionEntity?

    @Query("SELECT * FROM practice_session WHERE questionId=:qid AND day=:day")
    suspend fun sameDayPractices(qid: String, day: String): List<PracticeSessionEntity>

    @Insert
    suspend fun insertPractice(session: PracticeSessionEntity)

    @Update
    suspend fun updatePractice(session: PracticeSessionEntity): Int

    @Query("SELECT * FROM print_batch WHERE childId=:childId ORDER BY createdAt DESC")
    suspend fun printBatches(childId: String): List<PrintBatchEntity>

    @Query("SELECT * FROM print_batch WHERE id=:id")
    suspend fun printBatch(id: String): PrintBatchEntity?

    @Insert
    suspend fun insertPrintBatch(batch: PrintBatchEntity)

    @Update
    suspend fun updatePrintBatch(batch: PrintBatchEntity): Int

    @Insert
    suspend fun insertPrintItems(items: List<PrintBatchItemEntity>)

    @Update
    suspend fun updatePrintItem(item: PrintBatchItemEntity): Int

    @Query("SELECT * FROM print_batch_item WHERE batchId=:id ORDER BY orderNo")
    suspend fun printItems(id: String): List<PrintBatchItemEntity>

    @Query("SELECT questionSnapshotJson FROM print_batch_item")
    suspend fun printSnapshots(): List<String>

    // ---- analysis provenance ----
    @Insert
    suspend fun insertAnalysis(record: AnalysisRecordEntity)

    @Update
    suspend fun updateAnalysis(record: AnalysisRecordEntity): Int

    @Query("SELECT * FROM analysis_record WHERE requestId = :id")
    suspend fun analysis(id: String): AnalysisRecordEntity?

    @Query("SELECT * FROM analysis_record WHERE questionId = :id AND status = 'SUCCESS' ORDER BY createdAt DESC, requestId DESC LIMIT 1")
    suspend fun latestSuccessfulAnalysis(id: String): AnalysisRecordEntity?

    @Query("UPDATE analysis_record SET status = 'INTERRUPTED' WHERE status = 'PENDING'")
    suspend fun interruptPendingAnalysis(): Int

    @Query("UPDATE question SET status = 'DRAFT', revision = revision + 1 WHERE status = 'ANALYZING'")
    suspend fun recoverAnalyzingQuestions(): Int

    // ---- attempt ----
    @Query("SELECT originalImagePathsJson FROM question_attempt")
    suspend fun originalImagePathLists(): List<String>

    @Upsert
    suspend fun upsertAttempt(a: QuestionAttemptEntity)

    @Query("SELECT * FROM question_attempt WHERE questionId = :questionId ORDER BY capturedAt, id LIMIT 1")
    suspend fun firstAttempt(questionId: String): QuestionAttemptEntity?

    @Query("SELECT COUNT(*) FROM question_attempt WHERE questionId = :questionId")
    suspend fun attemptCount(questionId: String): Int

    // ---- error_summary（错点卡） ----
    @Upsert
    suspend fun upsertErrorSummary(s: ErrorSummaryEntity)

    @Query("SELECT * FROM error_summary WHERE questionId = :questionId")
    suspend fun errorSummary(questionId: String): ErrorSummaryEntity?

    @Query("SELECT * FROM error_summary WHERE questionId = :questionId")
    fun observeErrorSummary(questionId: String): Flow<ErrorSummaryEntity?>

    @Query("SELECT COUNT(*) FROM error_summary WHERE questionId = :questionId")
    suspend fun errorSummaryCount(questionId: String): Int

    // ---- review_state / review_history ----
    /** 已存在则忽略并返回 -1；用于保证每题只有一条复习状态。 */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertReviewStateIfAbsent(s: ReviewStateEntity): Long

    @Query("SELECT * FROM review_state WHERE questionId = :questionId")
    suspend fun reviewState(questionId: String): ReviewStateEntity?

    @Query("SELECT * FROM review_state WHERE questionId = :questionId")
    fun observeReviewState(questionId: String): Flow<ReviewStateEntity?>

    @Query("SELECT COUNT(*) FROM review_state WHERE questionId = :questionId")
    suspend fun reviewStateCount(questionId: String): Int

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertHistoryIfAbsent(h: ReviewHistoryEntity): Long

    @Query("SELECT * FROM review_history WHERE questionId = :questionId ORDER BY reviewedAt DESC, id")
    fun observeHistory(questionId: String): Flow<List<ReviewHistoryEntity>>

    @Query("SELECT COUNT(*) FROM review_history WHERE questionId = :questionId")
    suspend fun historyCount(questionId: String): Int

    @Query(
        "SELECT COUNT(*) FROM review_state rs JOIN question q ON q.id = rs.questionId " +
            "WHERE q.childId = :childId AND q.archivedAt IS NULL AND rs.status = :status",
    )
    fun observeReviewStatusCount(childId: String, status: String): Flow<Int>
}
