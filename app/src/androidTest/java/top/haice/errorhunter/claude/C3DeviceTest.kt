package top.haice.errorhunter.claude

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import top.haice.errorhunter.claude.data.*
import top.haice.errorhunter.claude.data.local.AppDatabase
import top.haice.errorhunter.claude.domain.*
import java.time.LocalDate
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class C3DeviceTest {
    private val context:Context get()=ApplicationProvider.getApplicationContext()
    private class Fixture(val db:AppDatabase,val clock:FixedFamilyClock,val repo:ErrorRepository,val practice:PracticeRepository,
        val batches:PrintBatchRepository,val child:String,val tree:KnowledgeTree) {
        suspend fun add(stem:String="3.6÷0.4",answer:String="9"):String {
            val draft=repo.saveDraft(child,null,DraftInput(stemText=stem,correctAnswer=answer,primaryNodeId="M_DEC_DIV_02",
                childAnswer="0.9",note="PRIVATE_PARENT_NOTE")) as DraftSaveResult.Saved
            assertTrue(repo.confirm(draft.questionId) is ConfirmResult.Confirmed)
            return draft.questionId
        }
        fun day(n:Long){clock.millis=LocalDate.of(2026,1,1).plusDays(n).atStartOfDay(clock.zone).toInstant().toEpochMilli()}
        suspend fun state(id:String)=db.errorDao().reviewState(id)!!.toDomain()
        suspend fun correct(id:String,kind:PracticeKind):ReviewOutcome {
            val p=practice.start(child,id,kind)
            assertNull(p.answer)
            val submitted=practice.submit(child,p.id,"9")
            assertEquals("9",submitted.answer)
            return practice.finish(child,p.id,ReviewResult.INDEPENDENT_CORRECT)
        }
    }
    private suspend fun fixture(block:suspend (Fixture)->Unit) {
        val name="c3-${UUID.randomUUID()}.db"
        val db=AppDatabase.open(context,name)
        try {
            val clock=FixedFamilyClock(0)
            val tree=KnowledgeAssets.loadMathGrade5(context)
            val repo=ErrorRepository(db,clock)
            repo.seedKnowledge(tree)
            val child=repo.createChildIfAbsent("合成练习",1)
            val p=PracticeRepository(db,repo,clock)
            val f=Fixture(db,clock,repo,p,PrintBatchRepository(db,repo,p,clock),child.id,tree)
            f.day(0);block(f)
        }finally{db.close();context.deleteDatabase(name)}
    }

    @Test fun immediateAndFreeNeverAdvanceAndFourSpacedSuccessesMaster()=runBlocking {
        fixture{f->
            val id=f.add()
            assertTrue(f.practice.queue(f.child,PracticeKind.SCHEDULED).items.isEmpty())
            repeat(4){assertFalse(f.correct(id,PracticeKind.IMMEDIATE).stateChanged)}
            assertFalse(f.correct(id,PracticeKind.FREE).stateChanged)
            assertEquals(0,f.state(id).stage)
            for((i,day) in listOf(1L,3L,7L,14L).withIndex()){
                f.day(day)
                val out=f.correct(id,PracticeKind.SCHEDULED)
                assertTrue(out.stateChanged)
                assertEquals(i+1,out.newState.stage)
                assertTrue(f.practice.queue(f.child,PracticeKind.SCHEDULED).items.none{it.id==id})
            }
            assertEquals(ReviewStatus.MASTERED,f.state(id).status)
            assertNull(f.state(id).nextReviewDate)
        }
    }

    @Test fun hintAndAnswerExposurePersistAndDuplicateSubmissionNeverAdvances()=runBlocking {
        fixture{f->
            val id=f.add()
            f.day(1)
            val start=f.practice.start(f.child,id,PracticeKind.SCHEDULED)
            assertNull(start.answer)
            f.practice.hint(f.child,start.id)
            val reopened=f.practice.start(f.child,id,PracticeKind.SCHEDULED)
            assertEquals(start.id,reopened.id);assertTrue(reopened.hintUsed);assertNull(reopened.answer)
            f.practice.submit(f.child,reopened.id,"9")
            val result=f.practice.finish(f.child,reopened.id,ReviewResult.INDEPENDENT_CORRECT)
            assertEquals(ReviewResult.HINT_CORRECT,result.history!!.result)
            assertEquals(0,result.newState.stage)
            assertEquals(Disposition.DUPLICATE_IGNORED,f.practice.finish(f.child,reopened.id,ReviewResult.INDEPENDENT_CORRECT).disposition)
            f.day(2)
            val p=f.practice.start(f.child,id,PracticeKind.SCHEDULED)
            val revealed=f.practice.reveal(f.child,p.id)
            assertEquals("9",revealed.answer)
            val free=f.practice.start(f.child,id,PracticeKind.FREE)
            assertNull(free.answer);assertTrue(free.answerRevealed)
            f.practice.submit(f.child,free.id,"9")
            assertEquals(ReviewResult.WRONG,f.practice.finish(f.child,free.id,ReviewResult.INDEPENDENT_CORRECT).history!!.result)
            val formal=f.practice.start(f.child,id,PracticeKind.SCHEDULED)
            assertTrue(formal.answerRevealed)
            f.practice.submit(f.child,formal.id,"9")
            assertEquals(ReviewResult.WRONG,f.practice.finish(f.child,formal.id,ReviewResult.INDEPENDENT_CORRECT).history!!.result)
            assertEquals(0,f.state(id).stage)
        }
    }

    @Test fun quotaOldestFirstPaperDoesNotConsumeQuotaAndStaleBatchDoesNotOverwrite()=runBlocking {
        fixture{f->
            val old=f.add("旧题")
            f.day(1)
            val ids=listOf(f.add("题2"),f.add("题3"),f.add("题4"),f.add("题5"))
            f.day(4)
            val q=f.practice.queue(f.child,PracticeKind.SCHEDULED)
            assertEquals(5,q.due);assertEquals(3,q.items.size)
            // The four newer questions share exactly the same timestamp. UUID, not insertion
            // order, breaks ties per ReviewQueue. Check the complete expected ranking.
            assertEquals(listOf(old)+ids.sorted().take(2),q.items.map{it.id})
            val initiallyExcluded=ids.sorted().last()
            assertTrue(runCatching{f.practice.start(f.child,initiallyExcluded,PracticeKind.SCHEDULED)}.isFailure)
            val b=f.batches.create(f.child,setOf(old,ids[0]),f.tree.leafOrder(),"手选")
            val first=b.items.first()
            assertEquals(1,first.number)
            assertTrue(f.correct(old,PracticeKind.SCHEDULED).stateChanged)
            assertEquals(2,f.practice.queue(f.child,PracticeKind.SCHEDULED).remaining)
            val dispositions=f.batches.record(f.child,b.id,mapOf(first.id to ReviewResult.WRONG,b.items[1].id to ReviewResult.INDEPENDENT_CORRECT))
            assertEquals(1,dispositions.count{it==Disposition.APPLIED})
            assertEquals(1,dispositions.count{it.name.startsWith("HISTORY_ONLY")})
            assertEquals(1,f.state(old).stage)
            assertEquals(1,f.state(ids[0]).stage)
            assertEquals(2,f.practice.queue(f.child,PracticeKind.SCHEDULED).remaining)
            assertEquals(Disposition.DUPLICATE_IGNORED,f.batches.record(f.child,b.id,mapOf(first.id to ReviewResult.WRONG)).single())
            val remaining=ids.drop(1).sorted()
            val afterPaper=f.practice.queue(f.child,PracticeKind.SCHEDULED)
            assertEquals(3,afterPaper.due)
            assertEquals(remaining.take(2),afterPaper.items.map{it.id})
            assertEquals(1,afterPaper.overQuota)
            assertTrue(runCatching{f.practice.start(f.child,remaining.last(),PracticeKind.SCHEDULED)}.isFailure)
            for(id in remaining.take(2)) assertTrue(f.correct(id,PracticeKind.SCHEDULED).stateChanged)
            val exhausted=f.practice.queue(f.child,PracticeKind.SCHEDULED)
            assertEquals(0,exhausted.remaining)
            assertEquals(1,exhausted.due)
            assertEquals(1,exhausted.overQuota)
            assertTrue(exhausted.items.isEmpty())
            assertEquals(0,f.state(remaining.last()).stage)
            assertTrue(runCatching{f.practice.start(f.child,remaining.last(),PracticeKind.SCHEDULED)}.isFailure)
        }
    }

    @Test fun snapshotsStudentWhitelistAndParentPdfStayStableAndNotDoneCreatesNoEvent()=runBlocking {
        fixture{f->
            val id=f.add("小数除法 3.6÷0.4","SECRET_ANSWER_9")
            val b=f.batches.create(f.child,setOf(id),f.tree.leafOrder(),"手选")
            val student=f.batches.student(f.child,b.id).single()
            val parent=f.batches.parent(f.child,b.id).single()
            assertEquals(student.number,parent.number)
            assertEquals(student.stem,parent.stem)
            assertFalse(student.toString().contains("SECRET_ANSWER"))
            assertFalse(student.toString().contains("PRIVATE_PARENT"))
            assertEquals("SECRET_ANSWER_9",parent.answer)
            assertEquals("PRIVATE_PARENT_NOTE",parent.error)
            val q=f.db.errorDao().question(id)!!
            f.db.errorDao().updateQuestion(q.copy(correctAnswer="CHANGED",revision=q.revision+1))
            assertEquals("SECRET_ANSWER_9",f.batches.parent(f.child,b.id).single().answer)
            assertTrue(f.batches.record(f.child,b.id,mapOf(b.items.single().id to ReviewResult.NOT_DONE)).isEmpty())
            assertEquals(1,f.db.errorDao().historyCount(id))
            assertNull(f.batches.get(f.child,b.id).items.single().result)
            val files=BatchPdfFiles(context,CleanImageStore(context))
            try{
                val s=files.student(b.id,b.number,listOf(student))
                val p=files.parent(b.id,b.number,listOf(parent))
                assertTrue(s.file.isFile&&p.file.isFile)
                assertNotEquals(s.file.path,p.file.path)
                assertEquals(1,s.pages);assertTrue(p.pages>=1)
                assertEquals(s.pages,files.load(b.id,false)!!.pages)
                assertEquals(p.pages,files.load(b.id,true)!!.pages)
                val renderer=StudentPdfWriter(context,CleanImageStore(context))
                val studentBitmap=renderer.preview(s,0)
                val parentBitmap=renderer.preview(p,0)
                assertFalse(studentBitmap.sameAs(parentBitmap))
                studentBitmap.recycle();parentBitmap.recycle()
            }finally{java.io.File(context.filesDir,"print-batches/${b.id}").deleteRecursively()}
        }
    }

    @Test fun textbookNodeOnlyAvailableAfterRecordedResult()=runBlocking {
        fixture{f->
            val id=f.add()
            val p=f.practice.start(f.child,id,PracticeKind.IMMEDIATE)
            assertNull(f.practice.completedTextbookNode(f.child,p.id))
            f.practice.submit(f.child,p.id,"9")
            assertNull(f.practice.completedTextbookNode(f.child,p.id))
            f.practice.finish(f.child,p.id,ReviewResult.INDEPENDENT_CORRECT)
            assertEquals("M_DEC_DIV_02",f.practice.completedTextbookNode(f.child,p.id))
            assertNull(f.practice.completedTextbookNode("other-child",p.id))
            assertEquals(0,f.state(id).stage)
        }
    }

    @Test fun paperFreePracticeDoesNotAdvanceEvenIfDue()=runBlocking {
        fixture{f->
            val id=f.add()
            f.day(1)
            val batch=f.batches.create(f.child,setOf(id),f.tree.leafOrder(),"手选",PracticeKind.FREE)
            assertEquals(PracticeKind.FREE,f.batches.get(f.child,batch.id).kind)
            assertEquals(Disposition.HISTORY_ONLY_NOT_FORMAL,
                f.batches.record(f.child,batch.id,mapOf(batch.items.single().id to ReviewResult.INDEPENDENT_CORRECT)).single())
            assertEquals(0,f.state(id).stage)
            assertEquals(3,f.practice.queue(f.child,PracticeKind.SCHEDULED).remaining)
        }
    }

    @Test fun pinChangeAndDisableRequireOriginalAndNeverStorePlainText()=runBlocking {
        // Use the real Android provider on the test device.
        val store=ParentPinStore(context)
        if(store.enabled()) error("unexpected existing PIN in synthetic device")
        try{
            store.change("","579163")
            assertTrue(store.enabled())
            assertTrue(store.verify("579163"))
            assertFalse(store.verify("000000"))
            assertTrue(runCatching{store.disable("000000")}.isFailure)
            assertTrue(runCatching{store.change("000000","246810")}.isFailure)
            assertTrue(store.verify("579163"))
            assertFalse(context.getSharedPreferences("parent_role_v1",Context.MODE_PRIVATE).all.toString().contains("579163"))
            store.change("579163","246810")
            assertTrue(store.verify("246810"))
            store.disable("246810")
            assertFalse(store.enabled())
        }finally{if(store.enabled()){runCatching{store.disable("246810")};runCatching{store.disable("579163")}}}
    }
    @Test fun wrongNumericAnswerCannotAdvanceEvenIfCallerClaimsCorrect()=runBlocking {
        fixture{f->
            val id=f.add("0.024×35","0.84")
            f.day(1)
            val p=f.practice.start(f.child,id,PracticeKind.SCHEDULED)
            assertTrue(p.numericInput);assertNull(p.answer);assertNull(p.hintText)
            val submitted=f.practice.submit(f.child,p.id,"0.084")
            assertEquals(AnswerCheck.WRONG,submitted.answerCheck)
            val outcome=f.practice.finish(f.child,p.id,ReviewResult.INDEPENDENT_CORRECT)
            assertEquals(ReviewResult.WRONG,outcome.history!!.result)
            assertEquals(0,outcome.newState.stage)
            f.day(2)
            val next=f.practice.start(f.child,id,PracticeKind.SCHEDULED)
            assertNotNull(f.practice.hint(f.child,next.id).hintText)
            assertEquals(AnswerCheck.CORRECT,f.practice.submit(f.child,next.id,"0.840").answerCheck)
            assertEquals(ReviewResult.HINT_CORRECT,f.practice.finish(f.child,next.id,ReviewResult.INDEPENDENT_CORRECT).history!!.result)
        }
    }

    @Test fun activitySummarySeparatesActualAttemptsFromStageAdvancement()=runBlocking {
        fixture{f->
            val id=f.add()
            val a=f.practice.start(f.child,id,PracticeKind.IMMEDIATE)
            f.practice.submit(f.child,a.id,"9")
            f.practice.finish(f.child,a.id,ReviewResult.INDEPENDENT_CORRECT)
            f.day(1)
            repeat(2) {
                val wrong=f.practice.start(f.child,id,PracticeKind.FREE)
                f.practice.submit(f.child,wrong.id,"0.9")
                f.practice.finish(f.child,wrong.id,ReviewResult.WRONG)
            }
            val summary=f.practice.observeRecentActivity(f.child).first()
            assertEquals(3,summary.attempts)
            assertEquals(1,summary.independent)
            assertEquals(2,summary.wrong)
            assertEquals(1,summary.repeatedQuestionFailures)
            val repeated=summary.repeatedExamples.single()
            assertEquals(id,repeated.questionId)
            assertEquals(1,repeated.number)
            assertEquals("3.6÷0.4",repeated.stem)
            assertEquals(2,repeated.failureCount)
            assertEquals(0,summary.advanced)
        }
    }

    @Test fun variantEvidenceIsDurableIdempotentAndDoesNotAdvanceOriginal()=runBlocking {
        fixture{f->
            val id=f.add("0.024×35","0.84")
            f.day(1)
            val p=f.practice.start(f.child,id,PracticeKind.SCHEDULED)
            f.practice.submit(f.child,p.id,"0.084")
            assertNull(f.practice.variantFor(f.child,p.id))
            f.practice.finish(f.child,p.id,ReviewResult.WRONG)
            val before=f.state(id)
            val v=checkNotNull(f.practice.variantFor(f.child,p.id))
            assertNull(v.reference)
            assertNull(f.practice.variantFor("another-child",p.id))
            val checked=f.practice.submitVariant(f.child,p.id,"0.252")
            assertEquals(true,checked.correct)
            val reopened=PracticeRepository(f.db,f.repo,f.clock)
            assertEquals(checked,reopened.variantFor(f.child,p.id))
            assertEquals(checked,reopened.submitVariant(f.child,p.id,"99"))
            assertEquals(before,f.state(id))
            val summary=reopened.observeRecentActivity(f.child).first()
            assertEquals(1,summary.attempts)
            assertEquals(1,summary.wrong)
            assertEquals(1,summary.variants)
            assertEquals(1,summary.variantCorrect)
            assertTrue(summary.repeatedExamples.isEmpty())
            assertEquals(0,summary.advanced)
            f.day(2)
            assertNull(reopened.variantFor(f.child,p.id))
            assertTrue(runCatching{reopened.submitVariant(f.child,p.id,"0.084")}.isFailure)
        }
    }

}
