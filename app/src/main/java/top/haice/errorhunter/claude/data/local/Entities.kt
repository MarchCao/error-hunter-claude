package top.haice.errorhunter.claude.data.local

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 设计书 §6 的 C1 子集：child / knowledge_node / question / question_attempt / error_summary(错点卡) /
 * review_state / review_history。枚举以字符串名存储，转换集中在仓库层。
 * 其余表（print_batch、analysis_result、textbook…）在各自阶段通过显式 Migration 加入，禁止破坏性迁移。
 */
@Entity(tableName = "child")
data class ChildEntity(
    @PrimaryKey val id: String,
    val nickname: String,
    val grade: Int,
    val curriculumId: String,
    /** 1=上册 2=下册 */
    val term: Int,
    /** 已分配的最大题号；display_no 只增不复用。 */
    val displayCounter: Int,
    val createdAt: Long,
)

@Entity(
    tableName = "knowledge_node",
    foreignKeys = [
        ForeignKey(
            entity = KnowledgeNodeEntity::class,
            parentColumns = ["id"], childColumns = ["parentId"],
            onDelete = ForeignKey.NO_ACTION,
        ),
    ],
    indices = [Index("parentId")],
)
data class KnowledgeNodeEntity(
    @PrimaryKey val id: String,
    val parentId: String?,
    val subjectId: String,
    val grade: Int,
    val curriculumId: String,
    val term: Int,
    val name: String,
    val orderNo: Int,
    val isLeaf: Boolean,
    val treeVersion: String,
    val active: Boolean,
    /** 是否已对照教材核对；未核对节点不能被选为主知识点。 */
    val verified: Boolean,
    val origin: String,
)

@Entity(
    tableName = "question",
    foreignKeys = [
        ForeignKey(
            entity = ChildEntity::class,
            parentColumns = ["id"], childColumns = ["childId"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = KnowledgeNodeEntity::class,
            parentColumns = ["id"], childColumns = ["primaryNodeId"],
            onDelete = ForeignKey.NO_ACTION,
        ),
    ],
    indices = [
        Index(value = ["childId", "status", "primaryNodeId"]),
        Index(value = ["childId", "displayNo"], unique = true),
        Index("primaryNodeId"),
    ],
)
data class QuestionEntity(
    @PrimaryKey val id: String,
    val childId: String,
    /** 确认入库时才分配（只增不复用）；草稿为 null。SQLite 唯一索引允许多个 NULL。 */
    val displayNo: Int?,
    val subjectId: String,
    val grade: Int,
    val curriculumId: String,
    val primaryNodeId: String?,
    val stemText: String,
    val answerType: String,
    val correctAnswer: String?,
    val solutionStepsJson: String,
    val needsCleanImage: Boolean,
    val cleanImagePath: String?,
    val cleanImageVerified: Boolean,
    val textHash: String?,
    val status: String,
    val source: String,
    val createdAt: Long,
    val updatedAt: Long,
    val revision: Int,
    val archivedAt: Long?,
)

@Entity(
    tableName = "question_attempt",
    foreignKeys = [
        ForeignKey(
            entity = QuestionEntity::class,
            parentColumns = ["id"], childColumns = ["questionId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("questionId")],
)
data class QuestionAttemptEntity(
    @PrimaryKey val id: String,
    val questionId: String,
    val originalImagePathsJson: String,
    val imageHashesJson: String,
    val originalAnswer: String?,
    val originalWork: String?,
    val capturedAt: Long,
)

/** 错点卡。草稿阶段 confirmedAt 为 null；确认入库时在同一事务内写入时间。 */
@Entity(
    tableName = "error_summary",
    foreignKeys = [
        ForeignKey(
            entity = QuestionEntity::class,
            parentColumns = ["id"], childColumns = ["questionId"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = QuestionAttemptEntity::class,
            parentColumns = ["id"], childColumns = ["sourceAttemptId"],
            onDelete = ForeignKey.NO_ACTION,
        ),
    ],
    indices = [Index("sourceAttemptId")],
)
data class ErrorSummaryEntity(
    @PrimaryKey val questionId: String,
    val sourceAttemptId: String,
    val errorType: String,
    val evidenceStatus: String,
    val errorLocation: String?,
    val observedError: String?,
    val possibleCause: String?,
    val correctAction: String?,
    val tip: String?,
    val studentSummaryJson: String,
    val confidence: Double?,
    val confirmedAt: Long?,
    val model: String?,
    val promptVersion: String?,
)

@Entity(
    tableName = "review_state",
    foreignKeys = [
        ForeignKey(
            entity = QuestionEntity::class,
            parentColumns = ["id"], childColumns = ["questionId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["nextReviewDate", "status"])],
)
data class ReviewStateEntity(
    @PrimaryKey val questionId: String,
    /** ISO LocalDate */
    val cycleStartDate: String,
    val stage: Int,
    val nextReviewDate: String?,
    val status: String,
    val lastReviewAt: Long?,
    val stateRevision: Int,
)

@Entity(
    tableName = "review_history",
    foreignKeys = [
        ForeignKey(
            entity = QuestionEntity::class,
            parentColumns = ["id"], childColumns = ["questionId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["eventId"], unique = true),
        Index(value = ["questionId", "reviewedAt"]),
    ],
)
data class ReviewHistoryEntity(
    @PrimaryKey val id: String,
    val questionId: String,
    val eventId: String,
    val source: String,
    val practiceKind: String,
    val batchItemId: String?,
    val reviewedAt: Long,
    val result: String,
    val hintUsed: Boolean,
    val answerRevealed: Boolean,
    val textbookAssisted: Boolean,
    val responseText: String?,
    val stageBefore: Int,
    val stageAfter: Int,
    val resultingNextDate: String?,
    val needsParentExplanation: Boolean,
)

/** Local-only provenance. Pending requests survive process death; never retried automatically. */
@Entity(tableName = "analysis_record",
    foreignKeys = [ForeignKey(entity = QuestionEntity::class, parentColumns = ["id"],
        childColumns = ["questionId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("questionId")])
data class AnalysisRecordEntity(
    @PrimaryKey val requestId: String,
    val questionId: String,
    val draftRevision: Int,
    val status: String,
    val responseJson: String?,
    val createdAt: Long,
)

@Entity(tableName = "practice_session", foreignKeys = [
    ForeignKey(entity = QuestionEntity::class, parentColumns = ["id"], childColumns = ["questionId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("questionId")])
data class PracticeSessionEntity(
    @PrimaryKey val id: String, val questionId: String, val kind: String,
    val day: String, val stateRevision: Int, val questionRevision: Int,
    val hintUsed: Boolean, val answerRevealed: Boolean, val submitted: Boolean,
    val responseText: String?, val finished: Boolean,
)

@Entity(tableName = "print_batch", foreignKeys = [
    ForeignKey(entity = ChildEntity::class, parentColumns = ["id"], childColumns = ["childId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index(value = ["childId", "createdAt"]), Index(value = ["batchNo"], unique = true)])
data class PrintBatchEntity(
    @PrimaryKey val id: String, val childId: String, val batchNo: String, val createdAt: Long,
    val filterJson: String, val studentPdfPath: String?, val parentPdfPath: String?, val status: String,
)

@Entity(tableName = "print_batch_item", foreignKeys = [
    ForeignKey(entity = PrintBatchEntity::class, parentColumns = ["id"], childColumns = ["batchId"], onDelete = ForeignKey.CASCADE),
    ForeignKey(entity = QuestionEntity::class, parentColumns = ["id"], childColumns = ["questionId"], onDelete = ForeignKey.NO_ACTION)],
    indices = [Index(value = ["batchId", "questionId"], unique = true), Index("questionId")])
data class PrintBatchItemEntity(
    @PrimaryKey val id: String, val batchId: String, val questionId: String, val questionRevision: Int,
    val stateRevisionAtExport: Int, val orderNo: Int, val questionSnapshotJson: String,
    val result: String?, val recordedAt: Long?, val eventId: String?,
)

@Entity(tableName="textbook", indices=[Index(value=["fileHash"],unique=true)])
data class TextbookEntity(
    @PrimaryKey val id:String,val bookId:String,val term:Int,val title:String,val publisher:String,
    val edition:String,val isbn:String,val fileHash:String,val pageCount:Int,val firstBodyIndex:Int?,
    val seedRevision:Int,val archived:Boolean,val lastPage:Int,
)
@Entity(tableName="textbook_chapter",foreignKeys=[
    ForeignKey(entity=TextbookEntity::class,parentColumns=["id"],childColumns=["textbookId"],onDelete=ForeignKey.CASCADE)],
    indices=[Index(value=["textbookId","orderNo"]),Index(value=["textbookId","chapterCode"],unique=true)])
data class TextbookChapterEntity(
    @PrimaryKey val id:String,val textbookId:String,val chapterCode:String,val type:String,val title:String,
    val orderNo:Int,val printedStart:Int?,val printedEnd:Int?,val startIndex:Int?,val endIndex:Int?,
)
@Entity(tableName="textbook_mapping",foreignKeys=[
    ForeignKey(entity=TextbookEntity::class,parentColumns=["id"],childColumns=["textbookId"],onDelete=ForeignKey.CASCADE),
    ForeignKey(entity=KnowledgeNodeEntity::class,parentColumns=["id"],childColumns=["nodeId"],onDelete=ForeignKey.NO_ACTION)],
    indices=[Index(value=["textbookId","nodeId","startIndex","endIndex"],unique=true),Index("nodeId")])
data class TextbookMappingEntity(
    @PrimaryKey val id:String,val textbookId:String,val nodeId:String,val chapterCode:String?,
    val startIndex:Int,val endIndex:Int,val printedStart:Int?,val printedEnd:Int?,val source:String,val confirmed:Boolean,
)
@Entity(tableName="child_current_textbook",primaryKeys=["childId","term"],foreignKeys=[
    ForeignKey(entity=ChildEntity::class,parentColumns=["id"],childColumns=["childId"],onDelete=ForeignKey.CASCADE),
    ForeignKey(entity=TextbookEntity::class,parentColumns=["id"],childColumns=["textbookId"],onDelete=ForeignKey.CASCADE)],
    indices=[Index("textbookId")])
data class CurrentTextbookEntity(val childId:String,val term:Int,val textbookId:String)
