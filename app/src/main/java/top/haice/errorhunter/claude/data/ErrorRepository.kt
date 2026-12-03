package top.haice.errorhunter.claude.data

import androidx.room.withTransaction
import top.haice.errorhunter.claude.data.local.AnalysisRecordEntity
import top.haice.errorhunter.claude.domain.AnalysisContext
import top.haice.errorhunter.claude.domain.AnalysisValidation
import top.haice.errorhunter.claude.domain.AnalysisValidator
import top.haice.errorhunter.claude.domain.AnalysisEnvelope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.haice.errorhunter.claude.domain.QuestionGate
import top.haice.errorhunter.claude.domain.QuestionGates
import top.haice.errorhunter.claude.domain.StudentSheet
import top.haice.errorhunter.claude.domain.StudentSheetItem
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

/** 家长在「录入错题」页填写的内容（手工录入，可独立导入干净题图）。 */
data class DraftInput(
    val stemText: String = "",
    val correctAnswer: String = "",
    /** 孩子当时写的答案（可空）。 */
    val childAnswer: String = "",
    val errorType: ErrorType = ErrorType.UNKNOWN,
    /** 家长对错误的描述（可空）。 */
    val note: String = "",
    /** 这道题是否依赖图形/表格；勾选后必须有家长确认的干净题图。 */
    val needsFigure: Boolean = false,
    val primaryNodeId: String? = null,
    val cleanImagePath: String? = null,
    val cleanImageVerified: Boolean = false,
    val originalImagePaths: List<String> = emptyList(),
) {
    val isBlank: Boolean
        get() = stemText.isBlank() && correctAnswer.isBlank() && childAnswer.isBlank() &&
            note.isBlank() && primaryNodeId == null && errorType == ErrorType.UNKNOWN && !needsFigure && cleanImagePath == null && originalImagePaths.isEmpty()
}

data class DraftSnapshot(
    val questionId: String,
    val input: DraftInput,
    val status: QuestionStatus,
    val revision: Int,
    val updatedAt: Long,
    val analysis: AnalysisEnvelope? = null,
)

data class AnalysisTicket(val questionId: String, val requestId: String, val revision: Int, val candidateIds: Set<String>)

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
 * 手工录入与经过验证的真实 AI 草稿均走同一个事务确认入口。
 */
class ErrorRepository(
    private val db: AppDatabase,
    private val clock: FamilyClock,
    private val faults: FaultInjector = FaultInjector.NONE,
    private val newId: () -> String = { UUID.randomUUID().toString() },
    private val cleanImages: CleanImageStore? = null,
    private val originals: EvidenceStore? = null,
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

    suspend fun pruneUnreferencedCleanImages() {
        val batchImages = dao.printSnapshots().mapNotNull { raw -> org.json.JSONObject(raw).optString("image").takeIf { it.isNotBlank() && it != "null" } }
        cleanImages?.pruneUnreferenced(dao.cleanImagePaths().toSet() + batchImages)
        originals?.prune(dao.originalImagePathLists().flatMap { evidencePaths(it) }.toSet())
    }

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
                cleanImagePath = q.cleanImagePath,
                cleanImageVerified = q.cleanImageVerified,
                originalImagePaths = attempt?.let { evidencePaths(it.originalImagePathsJson) }.orEmpty(),
            ),
            status = q.statusEnum(),
            revision = q.revision,
            updatedAt = q.updatedAt,
            analysis = dao.latestSuccessfulAnalysis(q.id)?.takeIf { q.sourceEnum() == QuestionSource.REAL }?.let { record ->
                val raw = record.responseJson ?: return@let null
                runCatching {
                val ids = runCatching { org.json.JSONObject(raw).getJSONObject("analysis").getJSONArray("knowledge_candidates") }
                    .getOrNull()?.let { a -> (0 until a.length()).map { a.getString(it) }.toSet() }.orEmpty()
                (AnalysisValidator.validate(raw, AnalysisContext(record.requestId, ids)) as? AnalysisValidation.Valid)?.envelope
                }.getOrNull()
            },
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

            require(existing == null || existing.childId == childId) { "草稿不属于当前孩子" }
            require(existing?.statusEnum() != QuestionStatus.ANALYZING) { "正在分析，暂不能修改草稿" }
            val paths = input.originalImagePaths
            require(paths.size <= 2 && paths.distinct().size == paths.size) { "最多两张不同的原始作答图" }
            val hashes = withContext(Dispatchers.IO) {
                paths.map { originals?.normalizedHash(it) ?: error("原图存储不可用") }
            }
            val image = input.cleanImagePath
            if (image != null) {
                val file = withContext(Dispatchers.IO) { cleanImages?.verifiedFile(image) }
                require(file != null && file.nameWithoutExtension !in hashes) { "干净题图不可用或与原始作答图相同，请移除并重新导入" }
            }
            val pathsJson = org.json.JSONArray(paths).toString()
            val hashesJson = org.json.JSONArray(hashes).toString()
            val nodeId = input.primaryNodeId?.takeIf { dao.node(it) != null }
            val stem = input.stemText.trim()
            val requiresImage = input.needsFigure || QuestionGates.requiresCleanImage(stem)
            val answer = input.correctAnswer.trim().ifEmpty { null }
            val child0 = input.childAnswer.trim().ifEmpty { null }
            val note = input.note.trim().ifEmpty { null }
            val previousAttempt = existing?.let { dao.firstAttempt(it.id) }
            val previousCard = existing?.let { dao.errorSummary(it.id) }
            val evidenceChanged = previousAttempt != null && evidencePaths(previousAttempt.originalImagePathsJson) != paths
            val keepDerived = existing != null && previousCard != null && existing.sourceEnum() == QuestionSource.REAL && !evidenceChanged &&
                existing.stemText == stem && existing.correctAnswer == answer && previousAttempt?.originalAnswer == child0 &&
                existing.primaryNodeId == nodeId && existing.needsCleanImage == requiresImage &&
                previousCard.errorType == input.errorType.name && previousCard.observedError == note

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
                needsCleanImage = requiresImage, textHash = StemNormalizer.textHash(stem),
                cleanImagePath = image, cleanImageVerified = image != null && input.cleanImageVerified,
                source = if (evidenceChanged) QuestionSource.MANUAL.name else base.source,
                answerType = if (keepDerived) base.answerType else AnswerType.UNKNOWN.name,
                solutionStepsJson = if (keepDerived) base.solutionStepsJson else "[]",
                updatedAt = now, revision = if (existing == null) 0 else existing.revision + 1,
            )
            val facts = nodeId?.let { dao.node(it) }?.let { NodeFacts(it.isLeaf, it.verified, it.active) }
            val complete = ConfirmValidator.blockers(candidate(q.copy(status = QuestionStatus.NEED_CONFIRM.name), facts, image != null)).isEmpty()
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
                        id = newId(), questionId = q.id, originalImagePathsJson = pathsJson, imageHashesJson = hashesJson,
                        originalAnswer = child0, originalWork = null, capturedAt = now,
                    ),
                )
            } else {
                check(dao.updateQuestion(q) == 1) { "草稿更新失败" }
                val a = dao.firstAttempt(q.id) ?: error("草稿缺少作答记录")
                dao.upsertAttempt(a.copy(originalAnswer = child0, originalWork = if (keepDerived) a.originalWork else null,
                    originalImagePathsJson = pathsJson, imageHashesJson = hashesJson))
            }
            val attempt = dao.firstAttempt(q.id) ?: error("草稿缺少作答记录")
            dao.upsertErrorSummary(
                if (keepDerived && previousCard != null) previousCard else ErrorSummaryEntity(
                    questionId = q.id, sourceAttemptId = attempt.id, errorType = input.errorType.name,
                    evidenceStatus = EvidenceStatus.UNKNOWN.name, errorLocation = null, observedError = note,
                    possibleCause = null, correctAction = null, tip = null, studentSummaryJson = "{}",
                    confidence = null, confirmedAt = null, model = if (q.sourceEnum() == QuestionSource.REAL) previousCard?.model else null,
                    promptVersion = if (q.sourceEnum() == QuestionSource.REAL) previousCard?.promptVersion else null,
                ),
            )
            faults.check(FaultPoint.DURING_DRAFT_SAVE)
            DraftSaveResult.Saved(q.id, target, q.revision)
        }
    }

    data class RegionDraftBatch(val questionIds:List<String>,val duplicates:Int)

    /** Local, all-or-nothing draft creation. No analysis, confirmation, or question
     * number assignment. Exact duplicate evidence is skipped, not merged.
     * Crops are imported before the transaction; unreferenced copies are pruned normally.
     */
    suspend fun createRegionDrafts(childId:String,page:String,crops:List<UploadCrop>):RegionDraftBatch {
        require(crops.size in 1..12 && crops.distinct().size==crops.size){"请选择1至12个不同区域"}
        val storage=checkNotNull(originals){"原图存储不可用"}
        require(currentChild()?.id==childId){"孩子档案已变化"}
        val paths=ArrayList<String>(crops.size)
        for(crop in crops) paths.add(storage.importSelectedRegion(page,crop))
        return db.withTransaction {
            require(dao.firstChild()?.id==childId){"孩子档案已变化"}
            val seen=dao.originalImagePathLists().flatMap{evidencePaths(it)}.toMutableSet()
            val ids=ArrayList<String>()
            var duplicates=0
            for(path in paths) {
                if(!seen.add(path)){duplicates++;continue}
                val saved=saveDraft(childId,null,DraftInput(originalImagePaths=listOf(path))) as? DraftSaveResult.Saved
                    ?:error("批量草稿保存失败")
                ids.add(saved.questionId)
            }
            RegionDraftBatch(ids,duplicates)
        }
    }

    /** Explicitly selected, already-previewed candidates from one validated page.
     * Reuse existing draft revision and analysis validation, but never send a
     * network request or confirm a question. Local record IDs are distinct from
     * the original page receipt. Exact duplicate evidence is skipped.
     */
    internal suspend fun createPageCandidateDrafts(childId:String,prepared:PreparedPageIntake,selected:Set<Int>):RegionDraftBatch {
        require(selected.isNotEmpty()&&selected.size<=6)
        val candidates=prepared.candidates.filter{it.index in selected}
        require(candidates.size==selected.size){"候选题不存在"}
        require(currentChild()?.id==childId){"孩子档案已变化"}
        val storage=checkNotNull(originals)
        val paths=candidates.associate{it.index to storage.importReviewedJpeg(prepared.previewCopy(it.index))}
        return db.withTransaction {
            require(dao.firstChild()?.id==childId){"孩子档案已变化"}
            val seen=dao.originalImagePathLists().flatMap{evidencePaths(it)}.toMutableSet()
            val ids=ArrayList<String>()
            var duplicates=0
            for(candidate in candidates) {
                val path=paths.getValue(candidate.index)
                if(!seen.add(path)){duplicates++;continue}
                // Revalidate active verified leaves at time of save, not only
                // the earlier remote request whitelist.
                val allowed=candidate.analysis.knowledgeCandidates.filter{
                    dao.node(it)?.let{n->n.active&&n.verified&&n.isLeaf}==true
                }.toSet()
                require(allowed.size==candidate.analysis.knowledgeCandidates.toSet().size){"知识树已变化，请手动录入"}
                val draft=saveDraft(childId,null,DraftInput(originalImagePaths=listOf(path))) as? DraftSaveResult.Saved
                    ?:error("草稿保存失败")
                val ticket=beginAnalysis(childId,draft.questionId,listOf(path),allowed)
                val raw=prepared.snapshot.draftResponse(candidate.index,ticket.requestId)
                val result=completeAnalysis(ticket,raw)
                check(result.status in setOf(QuestionStatus.DRAFT,QuestionStatus.NEED_CONFIRM))
                ids.add(result.questionId)
            }
            RegionDraftBatch(ids,duplicates)
        }
    }

    /** Only run on process initialization; no retry of possibly billed requests. */
    suspend fun recoverInterruptedAnalysis() = db.withTransaction {
        dao.interruptPendingAnalysis()
        dao.recoverAnalyzingQuestions()
    }

    suspend fun beginAnalysis(childId: String, questionId: String, paths: List<String>, candidateIds: Set<String>): AnalysisTicket =
        db.withTransaction {
            val q = dao.question(questionId) ?: error("草稿不存在")
            require(q.childId == childId && q.archivedAt == null &&
                q.statusEnum() in setOf(QuestionStatus.DRAFT, QuestionStatus.NEED_CONFIRM)) { "草稿当前不能分析" }
            val attempt = dao.firstAttempt(q.id) ?: error("缺少原始作答")
            require(paths.isNotEmpty() && paths == evidencePaths(attempt.originalImagePathsJson)) { "原图已变化，请重新预览" }
            val rid = UUID.randomUUID().toString()
            val revision = q.revision + 1
            check(dao.updateQuestion(q.copy(status = QuestionStatus.ANALYZING.name, revision = revision, updatedAt = clock.nowMillis())) == 1)
            dao.insertAnalysis(AnalysisRecordEntity(rid, q.id, revision, "PENDING", null, clock.nowMillis()))
            AnalysisTicket(q.id, rid, revision, candidateIds.toSet())
        }

    suspend fun failAnalysis(ticket: AnalysisTicket) = db.withTransaction {
        val record = dao.analysis(ticket.requestId) ?: return@withTransaction
        if (record.status != "PENDING" || record.questionId != ticket.questionId || record.draftRevision != ticket.revision) return@withTransaction
        dao.updateAnalysis(record.copy(status = "FAILED"))
        val q = dao.question(ticket.questionId)
        if (q != null && q.statusEnum() == QuestionStatus.ANALYZING && q.revision == ticket.revision) {
            check(dao.updateQuestion(q.copy(status = QuestionStatus.DRAFT.name, revision = q.revision + 1,
                updatedAt = clock.nowMillis())) == 1)
        }
    }

    /** Only a validated real envelope bound to the pending draft revision can fill a draft. Never confirms it. */
    suspend fun completeAnalysis(ticket: AnalysisTicket, raw: String): DraftSnapshot = db.withTransaction {
        val record = dao.analysis(ticket.requestId) ?: error("分析请求已失效")
        val q = dao.question(ticket.questionId) ?: error("草稿已不存在")
        require(record.status == "PENDING" && record.questionId == q.id && record.draftRevision == ticket.revision &&
            q.revision == ticket.revision && q.statusEnum() == QuestionStatus.ANALYZING) { "旧分析结果已拒绝，未覆盖草稿" }
        val envelope = (AnalysisValidator.validate(raw, AnalysisContext(ticket.requestId, ticket.candidateIds)) as? AnalysisValidation.Valid)
            ?.envelope ?: error("分析结果契约无效")
        val a = envelope.analysis
        val node = a.primaryNodeId?.let { dao.node(it) }?.takeIf { it.active && it.isLeaf && it.verified }
        val attempt = dao.firstAttempt(q.id) ?: error("原始作答记录不存在")
        val now = clock.nowMillis()
        val priorCard = dao.errorSummary(q.id)
        val suggestedStem = a.stemText.trim()
        val suggestedAnswer = a.correctAnswer?.trim()?.takeIf { it.isNotEmpty() }
        val suggestedChildAnswer = a.originalAnswer?.trim()?.ifEmpty { null }
        val suggestedNote = a.observedError?.trim()?.ifEmpty { null }
        fun conflicts(existing: String?, suggested: String?): Boolean =
            !existing.isNullOrBlank() && !suggested.isNullOrBlank() && existing.trim() != suggested.trim()
        val stemConflict = q.stemText.isNotBlank() && suggestedStem.isNotBlank() &&
            !StemNormalizer.equivalentForAnalysis(q.stemText, suggestedStem)
        val conflict = stemConflict ||
            conflicts(q.correctAnswer, suggestedAnswer) ||
            conflicts(attempt.originalAnswer, suggestedChildAnswer) ||
            conflicts(q.primaryNodeId, node?.id) ||
            conflicts(priorCard?.observedError, suggestedNote) ||
            (priorCard != null && priorCard.errorType != ErrorType.UNKNOWN.name &&
                priorCard.errorType != a.errorType.name)
        // A conflicting result may refer to a different question. Keep the complete
        // existing form and derived data together; the raw response remains a suggestion.
        if (conflict) {
            var kept = q.copy(source = QuestionSource.REAL.name, status = QuestionStatus.DRAFT.name,
                revision = q.revision + 1, updatedAt = now)
            val keptNode = kept.primaryNodeId?.let { dao.node(it) }?.let { facts(it) }
            if (ConfirmValidator.blockers(candidate(kept, keptNode)).isEmpty())
                kept = kept.copy(status = QuestionStatus.NEED_CONFIRM.name)
            check(dao.updateQuestion(kept) == 1)
            check(dao.updateAnalysis(record.copy(status = "SUCCESS", responseJson = raw)) == 1)
            return@withTransaction loadDraft(q.id) ?: error("分析草稿回读失败")
        }
        val stem = q.stemText.ifBlank { suggestedStem }
        val chosenNode = q.primaryNodeId ?: node?.id
        var changed = q.copy(
            stemText = stem, correctAnswer = q.correctAnswer?.takeIf { it.isNotBlank() } ?: suggestedAnswer,
            primaryNodeId = chosenNode, answerType = a.answerType.name,
            solutionStepsJson = org.json.JSONArray(a.solutionSteps).toString(), needsCleanImage = q.needsCleanImage || a.needsCleanImage || QuestionGates.requiresCleanImage(stem),
            cleanImageVerified = q.cleanImageVerified && stem == q.stemText, textHash = StemNormalizer.textHash(stem), source = QuestionSource.REAL.name,
            status = QuestionStatus.DRAFT.name, revision = q.revision + 1, updatedAt = now,
        )
        if (ConfirmValidator.blockers(candidate(changed, chosenNode?.let { dao.node(it) }?.let { facts(it) })).isEmpty())
            changed = changed.copy(status = QuestionStatus.NEED_CONFIRM.name)
        check(dao.updateQuestion(changed) == 1)
        dao.upsertAttempt(attempt.copy(originalAnswer = attempt.originalAnswer?.takeIf { it.isNotBlank() } ?: suggestedChildAnswer,
            originalWork = attempt.originalWork?.takeIf { it.isNotBlank() } ?: a.originalWork))
        dao.upsertErrorSummary(ErrorSummaryEntity(
            questionId = q.id, sourceAttemptId = attempt.id,
            errorType = priorCard?.errorType?.takeIf { it != ErrorType.UNKNOWN.name } ?: a.errorType.name,
            evidenceStatus = a.evidenceStatus.name, errorLocation = a.errorLocation,
            observedError = priorCard?.observedError?.takeIf { it.isNotBlank() } ?: suggestedNote,
            possibleCause = a.possibleCause, correctAction = a.correctAction, tip = a.tip,
            studentSummaryJson = org.json.JSONObject().put("where", a.studentSummary.where ?: org.json.JSONObject.NULL)
                .put("why", a.studentSummary.why ?: org.json.JSONObject.NULL).put("next", a.studentSummary.next ?: org.json.JSONObject.NULL).toString(),
            confidence = a.confidence, confirmedAt = null, model = envelope.model, promptVersion = envelope.promptVersion,
        ))
        check(dao.updateAnalysis(record.copy(status = "SUCCESS", responseJson = raw)) == 1)
        loadDraft(q.id) ?: error("分析草稿回读失败")
    }

    /** 放弃草稿（仅限未确认的题）。返回是否真的删除。 */
    suspend fun discardDraft(questionId: String): Boolean = db.withTransaction {
        val q = dao.question(questionId) ?: return@withTransaction false
        if (q.statusEnum() in setOf(QuestionStatus.CONFIRMED, QuestionStatus.ANALYZING)) return@withTransaction false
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

    private suspend fun candidate(q: QuestionEntity, node: NodeFacts?, imageValid: Boolean? = null) = ConfirmCandidate(
        status = q.statusEnum(),
        source = q.sourceEnum(),
        archived = q.archivedAt != null,
        stemText = q.stemText,
        correctAnswer = q.correctAnswer,
        needsCleanImage = q.needsCleanImage,
        hasCleanImage = imageValid ?: isCleanImage(q.cleanImagePath, q.id),
        cleanImageVerified = q.cleanImageVerified,
        primaryNodeId = q.primaryNodeId,
        node = node,
    )

    private fun evidencePaths(json: String): List<String> {
        val a = org.json.JSONArray(json)
        return (0 until a.length()).map { a.getString(it) }
    }

    /** Exact allow-list plus file hash and explicit separation from evidence. */
    private suspend fun isCleanImage(path: String?, questionId: String?): Boolean {
        val file = withContext(Dispatchers.IO) { cleanImages?.verifiedFile(path) } ?: return false
        val attempt = questionId?.let { dao.firstAttempt(it) } ?: return true
        return runCatching {
            val evidence = evidencePaths(attempt.originalImagePathsJson)
            val actualHashes = withContext(Dispatchers.IO) { evidence.map { originals?.normalizedHash(it) ?: error("原图存储不可用") } }
            if (file.nameWithoutExtension in actualHashes) return false
            val paths = org.json.JSONArray(attempt.originalImagePathsJson)
            val hashes = org.json.JSONArray(attempt.imageHashesJson)
            (0 until paths.length()).none { paths.optString(it) == path } &&
                (0 until hashes.length()).none { hashes.optString(it).equals(file.nameWithoutExtension, ignoreCase = true) }
        }.getOrDefault(false)
    }

    /** Re-read selected records in one transaction; fail closed, never silently drop a selected question. */
    suspend fun studentSheet(childId: String, questionIds: Set<String>): List<StudentSheetItem> = db.withTransaction {
        require(questionIds.isNotEmpty() && questionIds.size <= 50) { "请选择1～50道错题" }
        questionIds.map { id ->
            val q = dao.question(id)?.takeIf { it.childId == childId } ?: error("题目不存在或不属于当前孩子")
            val node = q.primaryNodeId?.let { dao.node(it) }
            require(node != null && node.active && node.verified && node.isLeaf) { "第 ${q.displayNo} 题的知识点待核对" }
            val imageValid = isCleanImage(q.cleanImagePath, q.id)
            require(!q.cleanImageVerified || imageValid) { "第 ${q.displayNo} 题已确认的题图缺失或损坏" }
            val gate = QuestionGate(q.statusEnum(), q.sourceEnum(), q.archivedAt != null, q.primaryNodeId,
                q.correctAnswer, q.stemText, q.needsCleanImage, imageValid, q.cleanImageVerified)
            StudentSheet.project(gate, q.displayNo, q.cleanImagePath)
        }.sortedBy { it.number }
    }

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
