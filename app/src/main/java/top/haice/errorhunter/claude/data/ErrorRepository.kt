package top.haice.errorhunter.claude.data

import androidx.room.withTransaction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import top.haice.errorhunter.claude.data.local.AppDatabase
import top.haice.errorhunter.claude.data.local.ChildEntity
import top.haice.errorhunter.claude.data.local.ErrorBookRow
import top.haice.errorhunter.claude.data.local.ErrorSummaryEntity
import top.haice.errorhunter.claude.data.local.KnowledgeNodeEntity
import top.haice.errorhunter.claude.data.local.QuestionAttemptEntity
import top.haice.errorhunter.claude.data.local.QuestionEntity
import top.haice.errorhunter.claude.data.local.ReviewHistoryEntity
import top.haice.errorhunter.claude.data.local.ReviewStateEntity
import top.haice.errorhunter.claude.domain.AnswerType
import top.haice.errorhunter.claude.domain.ConfirmCandidate
import top.haice.errorhunter.claude.domain.ConfirmValidator
import top.haice.errorhunter.claude.domain.ErrorType
import top.haice.errorhunter.claude.domain.EvidenceStatus
import top.haice.errorhunter.claude.domain.FamilyClock
import top.haice.errorhunter.claude.domain.KnowledgeTree
import top.haice.errorhunter.claude.domain.NodeFacts
import top.haice.errorhunter.claude.domain.PracticeKind
import top.haice.errorhunter.claude.domain.QuestionSource
import top.haice.errorhunter.claude.domain.QuestionStatus
import top.haice.errorhunter.claude.domain.QuestionStatusMachine
import top.haice.errorhunter.claude.domain.ReviewEngine
import top.haice.errorhunter.claude.domain.ReviewSource
import top.haice.errorhunter.claude.domain.StemNormalizer
import java.util.UUID

/** 家长在「录入错题」页填写的内容（无图手工录入）。 */
data class DraftInput(
    val stemText: String = "",
    val correctAnswer: String = "",
    /** 孩子当时写的答案（可空）。 */
    val childAnswer: String = "",
    val errorType: ErrorType = ErrorType.UNKNOWN,
    /** 家长对错误的描述（可空）。 */
    val note: String = "",
    /** 这道题是否依赖图形/表格；本切片没有图片流程，勾选后不能确认入库。 */
    val needsFigure: Boolean = false,
    val primaryNodeId: String? = null,
) {
    val isBlank: Boolean
        get() = stemText.isBlank() && correctAnswer.isBlank() && childAnswer.isBlank() &&
            note.isBlank() && primaryNodeId == null && errorType == ErrorType.UNKNOWN && !needsFigure
}

data class DraftSnapshot(
    val questionId: String,
    val input: DraftInput,
    val status: QuestionStatus,
    val revision: Int,
    val updatedAt: Long,
)

sealed interface DraftSaveResult {
    data class Saved(val questionId: String, val status: QuestionStatus, val revision: Int) : DraftSaveResult

    /** 该题已经确认入库，不能再通过草稿路径修改。 */
    data class AlreadyConfirmed(val questionId: String) : DraftSaveResult
    data object NothingToSave : DraftSaveResult
    data object NoChild : DraftSaveResult
}

sealed interface ConfirmResult {
    /** [newlyConfirmed] = false 表示这是重复确认：没有产生任何新记录。 */
    data class Confirmed(val questionId: String, val displayNo: Int, val newlyConfirmed: Boolean) : ConfirmResult
    data class Blocked(val reasons: List<String>) : ConfirmResult
    data object NotFound : ConfirmResult

    /** 事务中途失败，已整体回滚，没有任何数据被写入。 */
    data class Failed(val userMessage: String, val cause: Throwable) : ConfirmResult
}

data class QuestionDetail(
    val question: QuestionEntity,
    val nodePath: List<String>,
    val attempt: QuestionAttemptEntity?,
    val errorCard: ErrorSummaryEntity?,
    val review: ReviewStateEntity?,
    val history: List<ReviewHistoryEntity>,
)

/**
 * 全部写入口。凡是涉及多张表的变更都在单个 Room 事务内完成（withTransaction）：
 * 要么全部成功，要么全部回滚。
 *
 * 不使用 AI：本类只处理家长手工录入（source=MANUAL）。
 */
class ErrorRepository(
    private val db: AppDatabase,
    private val clock: FamilyClock,
    private val faults: FaultInjector = FaultInjector.NONE,
    private val newId: () -> String = { UUID.randomUUID().toString() },
) {
    private val dao = db.errorDao()

    // ------------------------------------------------------------------ child

    fun observeChild(): Flow<ChildEntity?> = dao.observeChild()

    suspend fun currentChild(): ChildEntity? = dao.firstChild()

    /** 首次建档。已有孩子时直接返回已有记录（重复点击/重启后重试不会产生第二个孩子）。 */
    suspend fun createChildIfAbsent(nickname: String, term: Int): ChildEntity {
        val name = nickname.trim()
        require(name.isNotEmpty() && name.length <= MAX_NICKNAME) { "昵称需要 1～$MAX_NICKNAME 个字" }
        require(term == 1 || term == 2) { "学期只能是上册或下册" }
        return db.withTransaction {
            dao.firstChild() ?: ChildEntity(
                id = newId(), nickname = name, grade = GRADE, curriculumId = CURRICULUM_ID,
                term = term, displayCounter = 0, createdAt = clock.nowMillis(),
            ).also { dao.insertChild(it) }
        }
    }

    // -------------------------------------------------------------- knowledge

    /** 把已校验的知识树写入数据库；父节点先于子节点；不在新树中的旧节点标记停用而不是删除。 */
    suspend fun seedKnowledge(tree: KnowledgeTree) {
        val entities = tree.nodes
            .sortedWith(compareBy({ tree.path(it.id).size }, { it.orderNo }))
            .map {
                KnowledgeNodeEntity(
                    id = it.id, parentId = it.parentId, subjectId = tree.subject, grade = tree.grade,
                    curriculumId = tree.curriculumId, term = it.term, name = it.name, orderNo = it.orderNo,
                    isLeaf = it.isLeaf, treeVersion = tree.version, active = true,
                    verified = it.verified, origin = it.origin,
                )
            }
        db.withTransaction {
            dao.upsertNodes(entities)
            dao.deactivateNodesNotIn(entities.map { it.id })
        }
    }

    suspend fun nodePathNames(nodeId: String?): List<String> {
        val out = ArrayList<String>()
        var cur = nodeId
        var guard = 0
        while (cur != null && guard++ < 16) {
            val n = dao.node(cur) ?: break
            out.add(0, n.name)
            cur = n.parentId
        }
        return out
    }

    // ------------------------------------------------------------------ draft

    fun observeDrafts(childId: String): Flow<List<QuestionEntity>> = dao.observeDrafts(childId)

    suspend fun loadDraft(questionId: String): DraftSnapshot? {
        val q = dao.question(questionId) ?: return null
        val attempt = dao.firstAttempt(questionId)
        val card = dao.errorSummary(questionId)
        return DraftSnapshot(
            questionId = q.id,
            input = DraftInput(
                stemText = q.stemText,
                correctAnswer = q.correctAnswer.orEmpty(),
                childAnswer = attempt?.originalAnswer.orEmpty(),
                errorType = card?.let { runCatching { ErrorType.valueOf(it.errorType) }.getOrNull() }
                    ?: ErrorType.UNKNOWN,
                note = card?.observedError.orEmpty(),
                needsFigure = q.needsCleanImage,
                primaryNodeId = q.primaryNodeId,
            ),
            status = q.statusEnum(),
            revision = q.revision,
            updatedAt = q.updatedAt,
        )
    }

    /**
     * 草稿写穿：每次修改立即落库（单事务写入 question + attempt + 错点卡草稿）。
     * 草稿未满足确认条件保持 DRAFT；条件齐全自动变为 NEED_CONFIRM（待确认），条件被改坏又回到 DRAFT。
     */
    suspend fun saveDraft(childId: String, draftId: String?, input: DraftInput): DraftSaveResult {
        if (draftId == null && input.isBlank) return DraftSaveResult.NothingToSave
        return db.withTransaction {
            val child = dao.firstChild()?.takeIf { it.id == childId } ?: return@withTransaction DraftSaveResult.NoChild
            val now = clock.nowMillis()
            val existing = draftId?.let { dao.question(it) }
            if (existing != null && existing.statusEnum() == QuestionStatus.CONFIRMED) {
                return@withTransaction DraftSaveResult.AlreadyConfirmed(existing.id)
            }

            val nodeId = input.primaryNodeId?.takeIf { dao.node(it) != null }
            val stem = input.stemText.trim()
            val answer = input.correctAnswer.trim().ifEmpty { null }
            val child0 = input.childAnswer.trim().ifEmpty { null }
            val note = input.note.trim().ifEmpty { null }

            val base = existing ?: QuestionEntity(
                id = newId(), childId = child.id, displayNo = null, subjectId = SUBJECT_MATH,
                grade = child.grade, curriculumId = child.curriculumId, primaryNodeId = null,
                stemText = "", answerType = AnswerType.UNKNOWN.name, correctAnswer = null,
                solutionStepsJson = "[]", needsCleanImage = false, cleanImagePath = null,
                cleanImageVerified = false, textHash = null, status = QuestionStatus.DRAFT.name,
                source = QuestionSource.MANUAL.name, createdAt = now, updatedAt = now, revision = 0,
                archivedAt = null,
            )
            var q = base.copy(
                primaryNodeId = nodeId, stemText = stem, correctAnswer = answer,
                needsCleanImage = input.needsFigure, textHash = StemNormalizer.textHash(stem),
                updatedAt = now, revision = if (existing == null) 0 else existing.revision + 1,
            )
            val facts = nodeId?.let { dao.node(it) }?.let { NodeFacts(it.isLeaf, it.verified, it.active) }
            val complete = ConfirmValidator.blockers(candidate(q.copy(status = QuestionStatus.NEED_CONFIRM.name), facts)).isEmpty()
            val current = q.statusEnum()
            val target = if (complete) QuestionStatus.NEED_CONFIRM else QuestionStatus.DRAFT
            if (target != current) {
                check(QuestionStatusMachine.canTransition(current, target)) { "非法状态变更 $current → $target" }
            }
            q = q.copy(status = target.name)

            if (existing == null) {
                dao.insertQuestion(q)
                dao.upsertAttempt(
                    QuestionAttemptEntity(
                        id = newId(), questionId = q.id, originalImagePathsJson = "[]", imageHashesJson = "[]",
                        originalAnswer = child0, originalWork = null, capturedAt = now,
                    ),
                )
            } else {
                check(dao.updateQuestion(q) == 1) { "草稿更新失败" }
                val a = dao.firstAttempt(q.id) ?: error("草稿缺少作答记录")
                dao.upsertAttempt(a.copy(originalAnswer = child0))
            }
            val attempt = dao.firstAttempt(q.id) ?: error("草稿缺少作答记录")
            dao.upsertErrorSummary(
                ErrorSummaryEntity(
                    questionId = q.id, sourceAttemptId = attempt.id, errorType = input.errorType.name,
                    evidenceStatus = EvidenceStatus.UNKNOWN.name, errorLocation = null, observedError = note,
                    possibleCause = null, correctAction = null, tip = null, studentSummaryJson = "{}",
                    confidence = null, confirmedAt = null, model = null, promptVersion = null,
                ),
            )
            faults.check(FaultPoint.DURING_DRAFT_SAVE)
            DraftSaveResult.Saved(q.id, target, q.revision)
        }
    }

    /** 放弃草稿（仅限未确认的题）。返回是否真的删除。 */
    suspend fun discardDraft(questionId: String): Boolean = db.withTransaction {
        val q = dao.question(questionId) ?: return@withTransaction false
        if (q.statusEnum() == QuestionStatus.CONFIRMED) return@withTransaction false
        dao.deleteQuestion(questionId) == 1
    }

    /** 当前缺项（家长能看懂的中文）；空 = 可确认。 */
    suspend fun confirmBlockers(questionId: String): List<String> {
        val q = dao.question(questionId) ?: return listOf("找不到这道题")
        val node = q.primaryNodeId?.let { dao.node(it) }?.let { facts(it) }
        return ConfirmValidator.blockers(candidate(q, node))
    }

    // ---------------------------------------------------------------- confirm

    /**
     * 确认入库：在**同一个** Room 事务内
     *  1. 分配题号（child.displayCounter + 1，只增不复用）并把题目置为 CONFIRMED；
     *  2. 把错点卡定稿（confirmedAt）；
     *  3. 写入初始复习状态（stage 0，明天到期）；
     *  4. 追加一条「首次录入」历史（event_id 唯一）。
     * 任一步失败整个事务回滚。已确认的题再次确认 → 直接返回原结果，不写任何数据。
     * 双重保险：review_state 主键 = questionId、review_history.eventId 唯一索引，
     * 即使上层逻辑出错，数据库也不会出现第二条。
     */
    suspend fun confirm(questionId: String): ConfirmResult = try {
        db.withTransaction {
            val q = dao.question(questionId) ?: return@withTransaction ConfirmResult.NotFound
            val status = q.statusEnum()
            if (status == QuestionStatus.CONFIRMED) {
                return@withTransaction ConfirmResult.Confirmed(
                    q.id, q.displayNo ?: error("已确认的题缺少题号"), newlyConfirmed = false,
                )
            }
            val node = q.primaryNodeId?.let { dao.node(it) }?.let { facts(it) }
            val blockers = ConfirmValidator.blockers(candidate(q, node))
            if (blockers.isNotEmpty()) return@withTransaction ConfirmResult.Blocked(blockers)

            var cur = status
            if (cur == QuestionStatus.DRAFT) {
                check(QuestionStatusMachine.canTransition(cur, QuestionStatus.NEED_CONFIRM))
                cur = QuestionStatus.NEED_CONFIRM
            }
            check(QuestionStatusMachine.canTransition(cur, QuestionStatus.CONFIRMED)) { "非法状态变更 $cur → CONFIRMED" }

            val now = clock.nowMillis()
            val today = clock.today()

            check(dao.bumpDisplayCounter(q.childId) == 1) { "找不到所属孩子" }
            val displayNo = dao.displayCounter(q.childId)
            check(
                dao.updateQuestion(
                    q.copy(
                        status = QuestionStatus.CONFIRMED.name, displayNo = displayNo,
                        updatedAt = now, revision = q.revision + 1,
                    ),
                ) == 1,
            ) { "题目更新失败" }
            faults.check(FaultPoint.AFTER_QUESTION_UPDATED)

            val card = dao.errorSummary(q.id) ?: error("缺少错点卡草稿")
            dao.upsertErrorSummary(card.copy(confirmedAt = now))
            faults.check(FaultPoint.AFTER_ERROR_CARD_WRITTEN)

            val state = ReviewEngine.initialState(q.id, today)
            check(dao.insertReviewStateIfAbsent(state.toEntity()) != -1L) { "这道题已经有复习状态" }
            faults.check(FaultPoint.AFTER_REVIEW_STATE_WRITTEN)

            check(
                dao.insertHistoryIfAbsent(
                    ReviewHistoryEntity(
                        id = newId(), questionId = q.id, eventId = newErrorEventId(q.id),
                        source = ReviewSource.APP.name, practiceKind = PracticeKind.NEW_ERROR.name,
                        batchItemId = null, reviewedAt = now, result = NEW_ERROR_RESULT,
                        hintUsed = false, answerRevealed = false, textbookAssisted = false,
                        responseText = null, stageBefore = 0, stageAfter = 0,
                        resultingNextDate = state.nextReviewDate?.toString(), needsParentExplanation = false,
                    ),
                ) != -1L,
            ) { "首次录入历史已存在" }

            ConfirmResult.Confirmed(q.id, displayNo, newlyConfirmed = true)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        ConfirmResult.Failed("保存失败，这道题没有入库，也没有留下半成品。请重试。", e)
    }

    // ------------------------------------------------------------------- read

    fun observeConfirmed(childId: String): Flow<List<QuestionEntity>> = dao.observeConfirmed(childId)

    fun observeErrorBook(childId: String): Flow<List<ErrorBookRow>> = dao.observeErrorBook(childId)

    fun observeConfirmedCount(childId: String): Flow<Int> = dao.observeConfirmedCount(childId)

    fun observeDetail(questionId: String): Flow<QuestionDetail?> = combine(
        dao.observeQuestion(questionId),
        dao.observeErrorSummary(questionId),
        dao.observeReviewState(questionId),
        dao.observeHistory(questionId),
    ) { q, card, review, history ->
        if (q == null) {
            null
        } else {
            QuestionDetail(
                question = q,
                nodePath = nodePathNames(q.primaryNodeId),
                attempt = dao.firstAttempt(q.id),
                errorCard = card,
                review = review,
                history = history,
            )
        }
    }

    // ---------------------------------------------------------------- helpers

    private fun facts(n: KnowledgeNodeEntity) = NodeFacts(isLeaf = n.isLeaf, verified = n.verified, active = n.active)

    private fun candidate(q: QuestionEntity, node: NodeFacts?) = ConfirmCandidate(
        status = q.statusEnum(),
        source = q.sourceEnum(),
        archived = q.archivedAt != null,
        stemText = q.stemText,
        correctAnswer = q.correctAnswer,
        needsCleanImage = q.needsCleanImage,
        hasCleanImage = q.cleanImagePath != null,
        cleanImageVerified = q.cleanImageVerified,
        primaryNodeId = q.primaryNodeId,
        node = node,
    )

    companion object {
        const val GRADE = 5
        const val CURRICULUM_ID = "sujiao"
        const val SUBJECT_MATH = "math"
        const val MAX_NICKNAME = 20
        const val NEW_ERROR_RESULT = "RECORDED"

        /** 稳定事件 ID：同一题的「首次录入」只会有一条历史。 */
        fun newErrorEventId(questionId: String) = "new-error:$questionId"
    }
}
