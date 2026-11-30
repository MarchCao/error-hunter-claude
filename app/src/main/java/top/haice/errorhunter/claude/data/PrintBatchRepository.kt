package top.haice.errorhunter.claude.data

import androidx.room.withTransaction
import org.json.JSONObject
import top.haice.errorhunter.claude.data.local.*
import top.haice.errorhunter.claude.domain.*
import java.time.LocalDate
import java.util.UUID

data class ParentSheetItem(val number:Int,val stem:String,val cleanImagePath:String?,
    val answer:String,val steps:String,val error:String,val cause:String,val action:String)
data class PrintItemView(val id:String,val number:Int,val stem:String,val result:String?,val stateRevision:Int)
data class PrintBatchView(val id:String,val number:String,val items:List<PrintItemView>,val studentPath:String?,val parentPath:String?,val kind:PracticeKind)
data class PrintCandidate(val id:String,val number:Int,val stem:String,val nodeId:String?,val nextDate:LocalDate?,val mastered:Boolean)

class PrintBatchRepository(private val db:AppDatabase,private val errors:ErrorRepository,private val practice:PracticeRepository,private val clock:FamilyClock) {
    private val dao=db.errorDao()
    suspend fun candidates(childId:String):List<PrintCandidate> = db.withTransaction {
        dao.confirmed(childId).mapNotNull{q->
            val item=try{errors.studentSheet(childId,setOf(q.id)).single()}
            catch(e:kotlinx.coroutines.CancellationException){throw e}
            catch(_:Exception){return@mapNotNull null}
            val state=dao.reviewState(q.id)?.toDomain() ?: return@mapNotNull null
            PrintCandidate(q.id,item.number,item.stem,q.primaryNodeId,state.nextReviewDate,state.status==ReviewStatus.MASTERED)
        }
    }
    suspend fun create(childId:String,ids:Set<String>,order:Map<String,Int>,filter:String,kind:PracticeKind=PracticeKind.SCHEDULED):PrintBatchView = db.withTransaction {
        require(ids.isNotEmpty()&&ids.size<=50&&kind!=PracticeKind.NEW_ERROR)
        val sorted=ids.map{id->dao.question(id)?.takeIf{it.childId==childId}?:error("题目不存在")}
            .sortedWith(compareBy<QuestionEntity>{it.primaryNodeId?.let { n -> order[n] } ?: Int.MAX_VALUE}.thenBy{it.displayNo})
        val id=UUID.randomUUID().toString()
        val batch=PrintBatchEntity(id,childId,"B-"+id.take(12),clock.nowMillis(),
            JSONObject().put("filter",filter).put("kind",kind.name).toString(),null,null,"READY")
        dao.insertPrintBatch(batch)
        val items=sorted.mapIndexed{i,q->
            val safe=errors.studentSheet(childId,setOf(q.id)).single()
            val state=dao.reviewState(q.id)?:error("复习状态缺失")
            val card=dao.errorSummary(q.id)
            val snapshot=JSONObject().put("number",safe.number).put("stem",safe.stem)
                .put("image",safe.cleanImagePath?:JSONObject.NULL).put("space",safe.workSpacePt)
                .put("answer",q.correctAnswer.orEmpty()).put("steps",q.solutionStepsJson)
                .put("error",card?.observedError.orEmpty()).put("cause",card?.possibleCause.orEmpty()).put("action",card?.correctAction.orEmpty())
            PrintBatchItemEntity(UUID.randomUUID().toString(),id,q.id,q.revision,state.stateRevision,i+1,
                snapshot.toString(),null,null,null)
        }
        dao.insertPrintItems(items)
        view(batch,items)
    }
    private fun image(s:JSONObject)=s.optString("image").takeIf{it.isNotBlank()&&it!="null"}
    private fun view(b:PrintBatchEntity,items:List<PrintBatchItemEntity>)=PrintBatchView(b.id,b.batchNo,
        items.map{val s=JSONObject(it.questionSnapshotJson);PrintItemView(it.id,s.getInt("number"),s.getString("stem"),it.result,it.stateRevisionAtExport)},
        b.studentPdfPath,b.parentPdfPath,batchKind(b))
    private fun batchKind(b:PrintBatchEntity)=PracticeKind.valueOf(JSONObject(b.filterJson).optString("kind",PracticeKind.SCHEDULED.name))
    private suspend fun owned(childId:String,id:String)=dao.printBatch(id)?.takeIf{it.childId==childId}?:error("批次不存在")
    suspend fun batches(childId:String):List<PrintBatchView> = db.withTransaction {dao.printBatches(childId).map{view(it,dao.printItems(it.id))}}
    suspend fun get(childId:String,id:String):PrintBatchView = db.withTransaction{view(owned(childId,id),dao.printItems(id))}
    suspend fun student(childId:String,id:String):List<StudentSheetItem> = db.withTransaction {
        owned(childId,id)
        dao.printItems(id).map{val s=JSONObject(it.questionSnapshotJson);StudentSheetItem(s.getInt("number"),s.getString("stem"),image(s),s.getInt("space"))}
    }
    suspend fun parent(childId:String,id:String):List<ParentSheetItem> = db.withTransaction {
        owned(childId,id)
        dao.printItems(id).map{
            val s=JSONObject(it.questionSnapshotJson)
            val steps=org.json.JSONArray(s.getString("steps"))
            ParentSheetItem(s.getInt("number"),s.getString("stem"),image(s),s.getString("answer"),
                (0 until steps.length()).joinToString("\n"){i->"${i+1}. "+steps.optString(i)},s.getString("error"),s.getString("cause"),s.getString("action"))
        }
    }
    suspend fun savePdfPath(childId:String,id:String,parent:Boolean,path:String) = db.withTransaction {
        val batch=owned(childId,id)
        require(path=="print-batches/$id/"+(if(parent)"parent.pdf" else "student.pdf"))
        check(dao.updatePrintBatch(if(parent)batch.copy(parentPdfPath=path) else batch.copy(studentPdfPath=path))==1)
    }
    /** All selected paper results are committed together, with immutable batch revision and event id. */
    suspend fun record(childId:String,id:String,results:Map<String,ReviewResult>):List<Disposition> = db.withTransaction {
        val batch=owned(childId,id)
        val items=dao.printItems(id)
        require(results.keys.all{k->items.any{it.id==k}})
        val out=mutableListOf<Disposition>()
        for(item in items) {
            val result=results[item.id]?:continue
            if(result==ReviewResult.NOT_DONE)continue
            if(item.result!=null){out.add(Disposition.DUPLICATE_IGNORED);continue}
            val q=dao.question(item.questionId)?.takeIf{it.childId==childId}?:error("批次题目不存在")
            val state=dao.reviewState(q.id)?.toDomain()?:error("复习状态不存在")
            val valid=q.statusEnum()==QuestionStatus.CONFIRMED&&q.archivedAt==null&&q.revision==item.questionRevision
            val kind=batchKind(batch)
            val ev=ReviewEvent(ReviewEngine.paperEventId(item.id),q.id,ReviewSource.PAPER,kind,result,
                hintUsed=result==ReviewResult.HINT_CORRECT,reviewedAtMillis=clock.nowMillis(),
                batchItemId=item.id,expectedStateRevision=if(valid)item.stateRevisionAtExport else -1)
            val outcome=practice.applyEvent(state,ev,clock.today())
            out.add(outcome.disposition)
            check(dao.updatePrintItem(item.copy(result=outcome.history?.result?.name?:result.name,recordedAt=ev.reviewedAtMillis,eventId=ev.eventId))==1)
        }
        out
    }
}
