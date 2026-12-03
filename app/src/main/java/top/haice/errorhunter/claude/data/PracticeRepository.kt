package top.haice.errorhunter.claude.data

import androidx.room.withTransaction
import kotlinx.coroutines.flow.map
import top.haice.errorhunter.claude.data.local.*
import top.haice.errorhunter.claude.domain.*
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/** The student view never contains the parent entity, answer, analysis, or evidence path. */
data class StudentChoice(val id: String, val number: Int, val stem: String, val cleanImagePath: String?, val kind: PracticeKind)
data class StudentQueue(val items: List<StudentChoice>, val due: Int, val remaining: Int, val overQuota: Int, val nextDate: LocalDate?)
data class StudentVariant(val sessionId:String,val stem:String,val submitted:String?=null,val correct:Boolean?=null,val reference:String?=null)
data class StudentPractice(val id: String, val item: StudentChoice, val hintUsed: Boolean,
    val answerRevealed: Boolean, val submitted: Boolean, val responseText: String?, val answer: String?,
    val numericInput: Boolean = false, val answerCheck: AnswerCheck = AnswerCheck.MANUAL, val hintText: String? = null)

class PracticeRepository(private val db: AppDatabase, private val errors: ErrorRepository, private val clock: FamilyClock) {
    private val dao = db.errorDao()
    private fun dayBounds(today: LocalDate) = today.atStartOfDay(clock.zone).toInstant().toEpochMilli() to
        today.plusDays(1).atStartOfDay(clock.zone).toInstant().toEpochMilli()

    data class RepeatedFailure(val questionId:String,val number:Int,val stem:String,val failureCount:Int,val lastFailureAt:Long)
    data class ActivitySummary(val attempts:Int,val independent:Int,val assisted:Int,val wrong:Int,val unknown:Int,
        val paper:Int,val repeatedQuestionFailures:Int,val advanced:Int,val variants:Int,val variantCorrect:Int,val repeatedExamples:List<RepeatedFailure> = emptyList())
    /** Last seven calendar days in the family timezone. Counts are events, not skill mastery. */
    fun observeRecentActivity(childId:String,today:LocalDate=clock.today()) =
        dao.observeReviewActivity(childId,dayBounds(today.minusDays(6)).first,dayBounds(today).second).map{rows->
            val variants=rows.filter{it.eventId.startsWith("variant-v1:")}
            val originals=rows.filterNot{it.eventId.startsWith("variant-v1:")}
            val failures=originals.filter{it.result in setOf(ReviewResult.WRONG.name,ReviewResult.DONT_KNOW.name)}
            // Only original-question attempts are counted here. A historical
            // failure count is an observation, not a diagnosis of a skill gap.
            val examples=failures.filter{it.displayNo!=null&&it.archivedAt==null}
                .groupBy{it.questionId}.values.filter{it.size>=2}.map{group->
                    val latest=group.maxBy{it.reviewedAt}
                    RepeatedFailure(latest.questionId,checkNotNull(latest.displayNo),latest.stemText,group.size,latest.reviewedAt)
                }.sortedWith(compareByDescending<RepeatedFailure>{it.failureCount}.thenByDescending{it.lastFailureAt}.thenBy{it.number}).take(3)
            ActivitySummary(originals.size,originals.count{it.result==ReviewResult.INDEPENDENT_CORRECT.name},
                originals.count{it.result==ReviewResult.HINT_CORRECT.name},originals.count{it.result==ReviewResult.WRONG.name},
                originals.count{it.result==ReviewResult.DONT_KNOW.name},originals.count{it.source==ReviewSource.PAPER.name},
                failures.groupingBy{it.questionId}.eachCount().count{it.value>=2},
                originals.count{it.stageAfter>it.stageBefore},variants.size,variants.count{it.result==ReviewResult.INDEPENDENT_CORRECT.name},examples)
        }

    private suspend fun choice(q: QuestionEntity, kind: PracticeKind): StudentChoice? {
        val surface = try { errors.studentSheet(q.childId, setOf(q.id)).single() }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { return null }
        return StudentChoice(q.id, surface.number, surface.stem, surface.cleanImagePath, kind)
    }

    suspend fun queue(childId: String, kind: PracticeKind): StudentQueue = db.withTransaction {
        require(kind != PracticeKind.NEW_ERROR)
        val today = clock.today()
        val (start,end) = dayBounds(today)
        val qs = dao.confirmed(childId)
        val choices = qs.mapNotNull { choice(it, kind) }.associateBy { it.id }
        if (kind != PracticeKind.SCHEDULED) {
            val items = qs.filter { q -> kind == PracticeKind.FREE || dao.errorSummary(q.id)?.confirmedAt?.let {
                Instant.ofEpochMilli(it).atZone(clock.zone).toLocalDate() == today
            } == true }.mapNotNull { choices[it.id] }
            return@withTransaction StudentQueue(items, 0, 0, 0, null)
        }
        val done = dao.formalAppDone(start,end).toSet()
        suspend fun group(q:QuestionEntity):String? {
            val node=q.primaryNodeId ?: return null
            val observed=PracticeFeedback.observedPattern(q.stemText,q.correctAnswer,dao.firstAttempt(q.id)?.originalAnswer,
                q.answerType,q.needsCleanImage||q.cleanImagePath!=null)
            if(observed!=null) return "$node:observed:${observed.name}"
            val type=dao.errorSummary(q.id)?.errorType ?: return null
            if(type==ErrorType.UNKNOWN.name || type==ErrorType.OTHER.name) return null
            return "$node:$type"
        }
        val groupsDone=qs.filter{it.id in done}.mapNotNull{group(it)}.toSet()
        val candidates = qs.filter { it.id in choices && it.id !in done }.mapNotNull { q ->
            val category=group(q)
            dao.reviewState(q.id)?.toDomain()?.let { QueueCandidate(q.id,it,q.createdAt,category) }
        }
        val daily = ReviewQueue.build(candidates,today,dao.formalAppCount(childId,start,end),groupsAlreadyPracticed=groupsDone)
        StudentQueue(daily.items.mapNotNull { choices[it.questionId] },daily.totalDue,daily.quotaRemaining,daily.overQuota,daily.nextReviewDate)
    }

    private suspend fun checked(childId: String, session: PracticeSessionEntity): Pair<QuestionEntity, StudentChoice> {
        val q = dao.question(session.questionId)?.takeIf { it.childId == childId && it.revision == session.questionRevision }
            ?: error("题目已变化，请请家长重新核对")
        check(!session.finished) { "练习已完成" }
        return q to (choice(q, PracticeKind.valueOf(session.kind)) ?: error("题面不可用"))
    }

    private suspend fun view(childId: String, session: PracticeSessionEntity): StudentPractice {
        val (q, item) = checked(childId,session)
        return StudentPractice(session.id,item,session.hintUsed,session.answerRevealed,session.submitted,session.responseText,
            q.correctAnswer.takeIf { session.submitted },
            PracticeFeedback.numericMode(q.stemText,q.correctAnswer,q.answerType,q.needsCleanImage || q.cleanImagePath != null),
            if (session.submitted && !session.answerRevealed)
                PracticeFeedback.grade(q.stemText,q.correctAnswer,q.answerType,q.needsCleanImage || q.cleanImagePath != null,session.responseText)
            else AnswerCheck.MANUAL,
            PracticeFeedback.hint(q.primaryNodeId).takeIf { session.hintUsed && !session.submitted })
    }

    suspend fun start(childId: String, questionId: String, kind: PracticeKind): StudentPractice = db.withTransaction {
        val eligible = queue(childId,kind).items.any { it.id == questionId }
        require(eligible) { "该题当前不在这个练习队列中" }
        val q = dao.question(questionId) ?: error("找不到题")
        val s = dao.reviewState(questionId)?.toDomain() ?: error("缺少复习计划")
        val previous = dao.openPractice(questionId)
        // Reopening or switching modes cannot erase a previously viewed answer or hint.
        if (previous != null) {
            if (previous.questionRevision == q.revision && previous.stateRevision == s.stateRevision &&
                previous.day == clock.today().toString() && previous.kind == kind.name) return@withTransaction view(childId,previous)
            dao.updatePractice(previous.copy(finished=true))
        }
        val day = clock.today().toString()
        val prior = dao.sameDayPractices(q.id, day).filter { it.questionRevision == q.revision }
        // A child who has already seen the answer today cannot start a fresh independent attempt.
        val exposed = prior.any { it.answerRevealed || it.submitted }
        val session = PracticeSessionEntity(UUID.randomUUID().toString(),q.id,kind.name,day,
            s.stateRevision,q.revision,prior.any { it.hintUsed } || exposed,exposed,false,null,false)
        dao.insertPractice(session)
        view(childId,session)
    }

    suspend fun hint(childId: String, id: String): StudentPractice = mutate(childId,id) { it.copy(hintUsed=true) }
    suspend fun reveal(childId: String, id: String): StudentPractice = mutate(childId,id) {
        it.copy(answerRevealed=true,submitted=true,responseText=it.responseText ?: "")
    }
    suspend fun submit(childId: String, id: String, text: String): StudentPractice {
        require(text.isNotBlank() && text.length <= 2000) { "请输入自己的作答（或选择不会）" }
        return mutate(childId,id) { if (it.submitted) it else it.copy(submitted=true,responseText=text) }
    }

    private suspend fun mutate(childId: String, id: String, change: (PracticeSessionEntity)->PracticeSessionEntity): StudentPractice = db.withTransaction {
        val s = dao.practice(id) ?: error("练习不存在")
        checked(childId,s)
        val next = change(s)
        check(dao.updatePractice(next)==1)
        view(childId,next)
    }

    suspend fun finish(childId: String, id: String, result: ReviewResult): ReviewOutcome = db.withTransaction {
        val s = dao.practice(id) ?: error("练习不存在")
        val q = dao.question(s.questionId)?.takeIf { it.childId==childId } ?: error("题目不存在")
        val state = dao.reviewState(q.id)!!.toDomain()
        if(s.finished) return@withTransaction ReviewOutcome(state,null,Disposition.DUPLICATE_IGNORED,false)
        checked(childId,s)
        require(result==ReviewResult.DONT_KNOW || result==ReviewResult.NOT_DONE || s.submitted) { "先提交自己的答案" }
        val kind = PracticeKind.valueOf(s.kind)
        val today = clock.today()
        val (start,end)=dayBounds(today)
        val idempotent = "app-practice:$id"
        // A stale or over-quota session may record history but never advance the schedule.
        val formalAllowed = s.day==today.toString() && dao.formalAppCount(childId,start,end)<ReviewQueue.DAILY_LIMIT &&
            q.id !in dao.formalAppDone(start,end)
        // Never trust a client-supplied positive result for deterministically gradable answers.
        val checkedResult = if (s.submitted && !s.answerRevealed &&
            result in setOf(ReviewResult.INDEPENDENT_CORRECT,ReviewResult.HINT_CORRECT)) {
            if (PracticeFeedback.grade(q.stemText,q.correctAnswer,q.answerType,q.needsCleanImage || q.cleanImagePath != null,s.responseText)
                == AnswerCheck.WRONG) ReviewResult.WRONG else result
        } else result
        val ev = ReviewEvent(idempotent,q.id,ReviewSource.APP,kind,checkedResult,s.hintUsed,s.answerRevealed,false,
            clock.nowMillis(),expectedStateRevision=if(kind==PracticeKind.SCHEDULED && !formalAllowed) -1 else s.stateRevision,
            responseText=s.responseText)
        val out = applyEvent(state,ev,today)
        if(result!=ReviewResult.NOT_DONE) check(dao.updatePractice(s.copy(finished=true))==1)
        out
    }

    internal suspend fun applyEvent(state: ReviewState, event: ReviewEvent, today: LocalDate): ReviewOutcome {
        val out = ReviewEngine.apply(state,event,today,dao.historyEvent(event.eventId)!=null)
        out.history?.let { h ->
            check(dao.insertHistoryIfAbsent(ReviewHistoryEntity(UUID.randomUUID().toString(),h.questionId,h.eventId,
                h.source.name,h.practiceKind.name,h.batchItemId,h.reviewedAtMillis,h.result.name,h.hintUsed,h.answerRevealed,
                h.textbookAssisted,h.responseText,h.stageBefore,h.stageAfter,h.resultingNextDate?.toString(),h.needsParentExplanation))!=-1L)
        }
        if(out.stateChanged) check(dao.updateReviewState(out.newState.toEntity())==1)
        return out
    }

    /** Optional same-day variant tied to a finished wrong original attempt.
     * Reuse the FREE history format to preserve backup compatibility; the event
     * prefix distinguishes the record. Never update state or quota for a variant.
     */
    private suspend fun variantSource(childId:String,sessionId:String):Pair<QuestionEntity,CalculationVariant>? {
        val s=dao.practice(sessionId)?.takeIf{it.finished&&it.submitted&&!it.answerRevealed&&it.day==clock.today().toString()}?:return null
        dao.historyEvent("app-practice:$sessionId")?.takeIf{it.questionId==s.questionId&&it.result==ReviewResult.WRONG.name}?:return null
        val q=dao.question(s.questionId)?.takeIf{it.childId==childId&&it.revision==s.questionRevision&&it.archivedAt==null&&it.statusEnum()==QuestionStatus.CONFIRMED}?:return null
        if(!PracticeFeedback.numericMode(q.stemText,q.correctAnswer,q.answerType,q.needsCleanImage||q.cleanImagePath!=null))return null
        return q to (PracticeFeedback.variant(q.stemText,q.correctAnswer,s.responseText)?:return null)
    }
    suspend fun variantFor(childId:String,sessionId:String):StudentVariant? = db.withTransaction {
        val (q,v)=variantSource(childId,sessionId)?:return@withTransaction null
        val h=dao.historyEvent("variant-v1:$sessionId")
        if(h!=null) {
            check(h.questionId==q.id)
            return@withTransaction StudentVariant(sessionId,v.stem,h.responseText,h.result==ReviewResult.INDEPENDENT_CORRECT.name,v.answer)
        }
        StudentVariant(sessionId,v.stem)
    }
    suspend fun submitVariant(childId:String,sessionId:String,text:String):StudentVariant = db.withTransaction {
        require(PracticeFeedback.validNumericInput(text)){"请输入有效数字"}
        val (q,v)=variantSource(childId,sessionId)?:error("这次巩固题已不可用")
        val event="variant-v1:$sessionId"
        val existing=dao.historyEvent(event)
        if(existing!=null) {
            check(existing.questionId==q.id)
            return@withTransaction StudentVariant(sessionId,v.stem,existing.responseText,existing.result==ReviewResult.INDEPENDENT_CORRECT.name,v.answer)
        }
        val correct=PracticeFeedback.grade(v.stem,v.answer,AnswerType.NUMERIC.name,false,text)==AnswerCheck.CORRECT
        val state=checkNotNull(dao.reviewState(q.id))
        check(dao.insertHistoryIfAbsent(ReviewHistoryEntity(UUID.randomUUID().toString(),q.id,event,
            ReviewSource.APP.name,PracticeKind.FREE.name,null,clock.nowMillis(),
            if(correct)ReviewResult.INDEPENDENT_CORRECT.name else ReviewResult.WRONG.name,
            false,false,false,text,state.stage,state.stage,state.nextReviewDate,false))!=-1L)
        StudentVariant(sessionId,v.stem,text,correct,v.answer)
    }

    /** Only a finished session owned by the child may expose the associated textbook node. */
    suspend fun completedTextbookNode(childId: String, sessionId: String): String? = db.withTransaction {
        val s = dao.practice(sessionId) ?: return@withTransaction null
        if (!s.finished || dao.historyEvent("app-practice:$sessionId") == null) return@withTransaction null
        val q = dao.question(s.questionId)?.takeIf { it.childId == childId && it.revision == s.questionRevision &&
            it.statusEnum() == QuestionStatus.CONFIRMED && it.archivedAt == null } ?: return@withTransaction null
        q.primaryNodeId
    }

    suspend fun restart(childId: String, questionId: String) = db.withTransaction {
        val q = dao.question(questionId)?.takeIf { it.childId==childId && it.statusEnum()==QuestionStatus.CONFIRMED } ?: error("题目不存在")
        val old=dao.reviewState(q.id)!!.toDomain()
        val next=ReviewEngine.restartCycle(old,clock.today())
        check(dao.updateReviewState(next.toEntity())==1)
        check(dao.insertHistoryIfAbsent(ReviewHistoryEntity(UUID.randomUUID().toString(),q.id,"restart:${q.id}:${next.stateRevision}",
            ReviewSource.APP.name,PracticeKind.NEW_ERROR.name,null,clock.nowMillis(),"RECORDED",false,false,false,null,
            old.stage,next.stage,next.nextReviewDate?.toString(),false))!=-1L)
    }
}
