package top.haice.errorhunter.claude

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import top.haice.errorhunter.claude.data.*
import top.haice.errorhunter.claude.data.local.AppDatabase
import top.haice.errorhunter.claude.domain.QuestionStatus
import top.haice.errorhunter.claude.domain.SystemFamilyClock
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class AiDeviceTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private fun response(id: String) = """{"request_id":"REQUEST_ID","schema_version":1,"model":"qwen3-vl-plus","prompt_version":"analyze-v1","source":"real","provider":"dashscope","usage":{"input_tokens":1234,"output_tokens":456,"estimated_cost_cny":0.0123},"analysis":{"stem_text":"计算：3.6 ÷ 0.4","answer_type":"NUMERIC","needs_clean_image":false,"original_answer":"0.9","original_work":"3.6 ÷ 4 = 0.9","correct_answer":"9","solution_steps":["被除数和除数同时乘10","36 ÷ 4 = 9"],"knowledge_candidates":["M_DEC_DIV_02"],"primary_node_id":"M_DEC_DIV_02","error_type":"RULE","evidence_status":"OBSERVED","error_location":"除数变为4的步骤","observed_error":"被除数仍为3.6，未同步扩大10倍","possible_cause":"可能未正确运用商不变规律","correct_action":"两个数同时扩大10倍，再计算","tip":"除数变整数，被除数同步走","student_summary":{"where":"只移动了除数的小数点","why":"可能忘了商不变规律","next":"两个数同时扩大10倍"},"confidence":0.87,"warnings":[]}}""".replace("REQUEST_ID", id)
    private val nodes = setOf("M_DEC_DIV_02")

    @Test
    fun responseIsBoundToDraftAndRevisionAndRequiresParentConfirmation() = runBlocking {
        val name = "ai-${UUID.randomUUID()}.db"
        val db = AppDatabase.open(context, name)
        val raw = File.createTempFile("synthetic-ai", ".jpg", context.cacheDir)
        val bitmap = Bitmap.createBitmap(40, 30, Bitmap.Config.ARGB_8888)
        raw.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 85, it) }
        bitmap.recycle()
        val store = EvidenceStore(context)
        var original: String? = null
        try {
            val path = store.importFrom(Uri.fromFile(raw))
            original = path
            val repo = ErrorRepository(db, SystemFamilyClock(), originals = store)
            repo.seedKnowledge(KnowledgeAssets.loadMathGrade5(context))
            val child = repo.createChildIfAbsent("合成", 1)
            val form = DraftInput(originalImagePaths = listOf(path))
            val draft = repo.saveDraft(child.id, null, form) as DraftSaveResult.Saved
            val other = repo.saveDraft(child.id, null, form.copy(stemText = "另一道题")) as DraftSaveResult.Saved
            val first = repo.beginAnalysis(child.id, draft.questionId, listOf(path), nodes)
            assertTrue(runCatching { repo.completeAnalysis(first, response("wrong-id")) }.isFailure)
            assertTrue(runCatching { repo.saveDraft(child.id, draft.questionId, form) }.isFailure)
            assertTrue(repo.confirm(draft.questionId) is ConfirmResult.Blocked)
            repo.recoverInterruptedAnalysis()
            assertEquals(QuestionStatus.DRAFT, repo.loadDraft(draft.questionId)!!.status)
            assertEquals("INTERRUPTED", db.errorDao().analysis(first.requestId)!!.status)
            val second = repo.beginAnalysis(child.id, draft.questionId, listOf(path), nodes)
            assertTrue(runCatching { repo.completeAnalysis(first, response(first.requestId)) }.isFailure)
            val updated = repo.completeAnalysis(second, response(second.requestId))
            assertEquals("9", updated.input.correctAnswer)
            assertEquals("real", updated.analysis!!.source)
            assertEquals(QuestionStatus.NEED_CONFIRM, updated.status)
            assertEquals("另一道题", repo.loadDraft(other.questionId)!!.input.stemText)
            val formatOnly = form.copy(stemText = "计算:3.6÷0.4")
            val formatDraft = repo.saveDraft(child.id, null, formatOnly) as DraftSaveResult.Saved
            val formatTicket = repo.beginAnalysis(child.id, formatDraft.questionId, listOf(path), nodes)
            val formatResult = repo.completeAnalysis(formatTicket, response(formatTicket.requestId))
            assertEquals(formatOnly.stemText, formatResult.input.stemText)
            assertEquals("9", formatResult.input.correctAnswer)
            assertEquals("0.9", formatResult.input.childAnswer)
            assertEquals("M_DEC_DIV_02", formatResult.input.primaryNodeId)
            val manual = form.copy(stemText = "另一道题", correctAnswer = "42", childAnswer = "41",
                primaryNodeId = "M_DEC_DIV_02", note = "家长记录")
            repo.saveDraft(child.id, other.questionId, manual)
            val conflictTicket = repo.beginAnalysis(child.id, other.questionId, listOf(path), nodes)
            val conflict = repo.completeAnalysis(conflictTicket, response(conflictTicket.requestId))
            assertEquals(manual, conflict.input)
            assertEquals("9", conflict.analysis!!.analysis.correctAnswer)
            assertEquals("[]", db.errorDao().question(other.questionId)!!.solutionStepsJson)
            assertEquals("SUCCESS", db.errorDao().analysis(conflictTicket.requestId)!!.status)
            assertEquals("SUCCESS", db.errorDao().analysis(second.requestId)!!.status)
            assertEquals(0, db.errorDao().confirmedCountAll())
            assertTrue(runCatching { repo.completeAnalysis(second, response(second.requestId)) }.isFailure)
            repo.saveDraft(child.id, draft.questionId, updated.input)
            assertEquals("qwen3-vl-plus", db.errorDao().errorSummary(draft.questionId)!!.model)
            assertTrue(db.errorDao().question(draft.questionId)!!.solutionStepsJson.contains("36"))
            repo.saveDraft(child.id, draft.questionId, updated.input.copy(correctAnswer = "10"))
            assertEquals("[]", db.errorDao().question(draft.questionId)!!.solutionStepsJson)
            assertNull(db.errorDao().errorSummary(draft.questionId)!!.possibleCause)
            assertTrue(repo.confirm(draft.questionId) is ConfirmResult.Confirmed)
            assertEquals(1, db.errorDao().confirmedCountAll())
        } finally {
            db.close(); context.deleteDatabase(name); raw.delete()
            original?.let { store.verifiedFile(it)?.delete() }
        }
    }

    @Test
    fun encryptedProxySettingsAndLocalHttpRules() = runBlocking {
        val store = ProxySettingsStore(context)
        val secret = "synthetic-credential-12345678"
        try {
            store.clear()
            assertNull(store.load())
            assertTrue(runCatching { store.save("https://example.invalid", secret, false) }.isFailure)
            assertTrue(runCatching { ProxyAddress.normalize("http://example.invalid", true) }.isFailure)
            assertTrue(runCatching { ProxyAddress.normalize("http://127.0.0.1:8000", false) }.isFailure)
            store.save("https://example.invalid/", secret, true)
            assertEquals("https://example.invalid", store.load()!!.baseUrl)
            assertEquals(secret, store.load()!!.token)
            val prefs = context.getSharedPreferences("proxy_encrypted_v1", Context.MODE_PRIVATE)
            assertFalse(prefs.all.toString().contains(secret))
            assertFalse(store.load().toString().contains(secret))
        } finally { store.clear() }
    }

    @Test
    fun familyActivationChecksDeviceIdentityAndNeverSendsPersonalData()=runBlocking{
        val server=MockWebServer()
        server.start()
        try{
            val settings=ProxySettings(server.url("/").toString().replace("localhost","127.0.0.1"),"a".repeat(64))
            val id=FamilyActivationClient.fingerprint(settings.token)
            val client=FamilyActivationClient()
            server.enqueue(MockResponse().setBody("""{"status":"pending","device_id":"$id"}"""))
            assertEquals("pending",client.requestAccess(settings).status)
            val req=server.takeRequest()
            assertEquals("/v1/device/request",req.path)
            assertEquals("Bearer "+settings.token,req.getHeader("Authorization"))
            assertEquals("{}",req.body.readUtf8())
            server.enqueue(MockResponse().setBody("""{"status":"active","device_id":"wrong"}"""))
            assertTrue(runCatching{client.requestAccess(settings)}.isFailure)
            server.enqueue(MockResponse().setBody("""{"status":"active","device_id":"$id"}"""))
            assertEquals("active",client.requestAccess(settings).status)
            server.enqueue(MockResponse().setResponseCode(503))
            assertTrue(runCatching{client.requestAccess(settings)}.isFailure)
        }finally{server.shutdown()}
    }

    @Test
    fun narrowImageHttp400ShowsSafeServerCodeAndActualJpegDimensions()=runBlocking {
        val server=MockWebServer()
        server.start()
        try {
            val settings=ProxySettings(server.url("/").toString().replace("localhost","127.0.0.1"),"b".repeat(64))
            val health="""{"status":"ready","mock_mode":false,"key_configured":true,"real_analysis_enabled":true,"pricing_confirmed":true,"model":"qwen3-vl-plus"}"""
            val bitmap=Bitmap.createBitmap(128,1400,Bitmap.Config.ARGB_8888)
            val image=try{bitmap.eraseColor(android.graphics.Color.WHITE);java.io.ByteArrayOutputStream().use{out->check(bitmap.compress(Bitmap.CompressFormat.JPEG,85,out));out.toByteArray()}}finally{bitmap.recycle()}
            server.enqueue(MockResponse().setBody(health))
            server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":{"code":"invalid_image","message":"DO_NOT_DISPLAY_UNTRUSTED_BODY"}}"""))
            val result=runCatching{AnalysisClient().analyze(settings,UUID.randomUUID().toString(),KnowledgeAssets.loadMathGrade5(context),listOf(image))}
            val message=result.exceptionOrNull()?.message.orEmpty()
            assertTrue(message.contains("HTTP 400")&&message.contains("invalid_image")&&message.contains("128×1400px"))
            assertFalse(message.contains("DO_NOT_DISPLAY_UNTRUSTED_BODY"))
            assertEquals(2,server.requestCount)
        }finally{server.shutdown()}
    }

    @Test
    fun interruptedHealthCheckReportsPhaseAndNeverSubmitsAiRequest()=runBlocking {
        val server=MockWebServer()
        server.start()
        try {
            val settings=ProxySettings(server.url("/").toString().replace("localhost","127.0.0.1"),"b".repeat(64))
            server.enqueue(MockResponse().setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_AFTER_REQUEST))
            val message=AnalysisClient().checkConnection(settings)
            assertTrue(message.contains("健康检查"))
            assertTrue(message.contains("未提交AI分析请求"))
            assertEquals(1,server.requestCount)
            assertEquals("/health",server.takeRequest().path)
        }finally{server.shutdown()}
    }

    @Test
    fun freeConnectionCheckDistinguishesDeviceStateAndNeverUploadsImages()=runBlocking {
        val server=MockWebServer()
        server.start()
        try {
            val settings=ProxySettings(server.url("/").toString().replace("localhost","127.0.0.1"),"b".repeat(64))
            val id=FamilyActivationClient.fingerprint(settings.token)
            val health="""{"status":"ready","mock_mode":false,"key_configured":true,"real_analysis_enabled":true,"pricing_confirmed":true,"model":"qwen3-vl-plus"}"""
            val client=AnalysisClient()
            for((status,expected) in listOf("active" to "设备授权正常","pending" to "等待管理员批准","missing" to "设备未登记","revoked" to "已撤销")) {
                server.enqueue(MockResponse().setBody(health))
                server.enqueue(MockResponse().setBody("""{"status":"$status","device_id":"$id"}"""))
                val message=client.checkConnection(settings)
                assertTrue(message.contains(expected))
                assertTrue(message.contains("整页AI暂未开放"))
                val probe=server.takeRequest()
                assertEquals("/health",probe.path)
                assertNull(probe.getHeader("Authorization"))
                val device=server.takeRequest()
                assertEquals("/v1/device/status",device.path)
                assertEquals("{}",device.body.readUtf8())
            }
            server.enqueue(MockResponse().setBody(health))
            server.enqueue(MockResponse().setBody("""{"status":"active","device_id":"wrong"}"""))
            assertTrue(client.checkConnection(settings).contains("身份响应不匹配"))
            server.enqueue(MockResponse().setBody(health))
            server.enqueue(MockResponse().setResponseCode(403))
            assertTrue(client.checkConnection(settings).contains("HTTP 403"))
            assertEquals(12,server.requestCount)
        } finally { server.shutdown() }
    }

    @Test
    fun clientRejectsMockWrongModelAndWrongIdAndSendsOnlyApprovedBytes() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            val settings = ProxySettings(server.url("/").toString().replace("localhost", "127.0.0.1"), "synthetic-token-123456")
            val tree = KnowledgeAssets.loadMathGrade5(context)
            val client = AnalysisClient()
            val rid = UUID.randomUUID().toString()
            val health = """{"status":"ready","mock_mode":false,"key_configured":true,"real_analysis_enabled":true,"pricing_confirmed":true,"model":"qwen3-vl-plus"}"""
            val image = byteArrayOf(1, 2, 3, 4)
            fun enqueue(body: String) {
                server.enqueue(MockResponse().setBody(health))
                server.enqueue(MockResponse().setBody(body))
            }
            enqueue(response(rid))
            assertEquals("9", client.analyze(settings, rid, tree, listOf(image)).envelope.analysis.correctAnswer)
            assertEquals("/health", server.takeRequest().path)
            val sent = server.takeRequest()
            assertEquals("/v1/analyze", sent.path)
            assertEquals("Bearer synthetic-token-123456", sent.getHeader("Authorization"))
            val body = JSONObject(sent.body.readUtf8())
            assertFalse(body.has("child_id")); assertFalse(body.has("nickname"))
            assertEquals("AQIDBA==", body.getJSONArray("images").getJSONObject(0).getString("base64"))
            for (invalid in listOf(
                response("wrong"),
                response(rid).replace("\"source\":\"real\"", "\"source\":\"mock\""),
                response(rid).replace("qwen3-vl-plus", "other-model")
            )) {
                enqueue(invalid)
                assertTrue(runCatching { client.analyze(settings, rid, tree, listOf(image)) }.isFailure)
            }
            assertEquals(8, server.requestCount)
        } finally { server.shutdown() }
    }

    @Test
    fun exactImageRetryAfter422RequiresExplicitApprovalAcrossClientInstances() = runBlocking {
        val name = "synthetic-dispatch-" + UUID.randomUUID()
        val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
        val server = MockWebServer()
        server.start()
        var clock = 1_000_000L
        try {
            val settings = ProxySettings(server.url("/").toString().replace("localhost","127.0.0.1"),"synthetic-token-123456")
            val tree = KnowledgeAssets.loadMathGrade5(context)
            val first = RecentAnalysisGuard(prefs) { clock }
            val image = byteArrayOf(1,2,3,4)
            val health = """{"status":"ready","mock_mode":false,"key_configured":true,"real_analysis_enabled":true,"pricing_confirmed":true,"model":"qwen3-vl-plus"}"""
            server.enqueue(MockResponse().setBody(health))
            server.enqueue(MockResponse().setResponseCode(422).setBody("""{"error":{"code":"invalid_analysis","validation_rule":"bad_type"}}"""))
            assertTrue(runCatching { AnalysisClient(first).analyze(settings,UUID.randomUUID().toString(),tree,listOf(image)) }.isFailure)
            assertEquals(2,server.requestCount)
            val restarted = RecentAnalysisGuard(context.getSharedPreferences(name,Context.MODE_PRIVATE)) { clock }
            assertTrue(restarted.wasRecentlySent(listOf(image)))
            assertFalse(restarted.wasRecentlySent(listOf(byteArrayOf(1,2,3,5))))
            server.enqueue(MockResponse().setBody(health))
            val denied = runCatching { AnalysisClient(restarted).analyze(settings,UUID.randomUUID().toString(),tree,listOf(image)) }
            assertTrue(denied.exceptionOrNull()!!.message!!.contains("本次未发送"))
            assertEquals(3,server.requestCount) // only a free health request, no second POST
            val rid = UUID.randomUUID().toString()
            server.enqueue(MockResponse().setBody(health))
            server.enqueue(MockResponse().setBody(response(rid)))
            assertEquals("9",AnalysisClient(restarted).analyze(settings,rid,tree,listOf(image),true).envelope.analysis.correctAnswer)
            assertEquals(5,server.requestCount)
            clock += 600_000L
            assertFalse(restarted.wasRecentlySent(listOf(image)))
            // Same bytes with different image boundaries/order are different payloads.
            val a=byteArrayOf(10); val b=byteArrayOf(20)
            restarted.claim(listOf(a,b),false)
            assertFalse(restarted.wasRecentlySent(listOf(b,a)))
            assertFalse(restarted.wasRecentlySent(listOf(a+b)))
            // A rollback of the device clock must not silently authorize retry.
            clock -= 1_000L
            assertTrue(restarted.wasRecentlySent(listOf(a,b)))
        } finally { prefs.edit().clear().commit(); server.shutdown() }
    }

    @Test
    fun migrationFromV1PreservesExistingChildAndCreatesAnalysisTable() = runBlocking {
        val name = "migration-v1-${UUID.randomUUID()}.db"
        val dbFile = context.getDatabasePath(name)
        dbFile.parentFile?.mkdirs()
        val schema = JSONObject(androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().context.assets.open("top.haice.errorhunter.claude.data.local.AppDatabase/1.json").bufferedReader().use { it.readText() }).getJSONObject("database")
        SQLiteDatabase.openOrCreateDatabase(dbFile, null).use { sql ->
            val entities = schema.getJSONArray("entities")
            for (i in 0 until entities.length()) {
                val e = entities.getJSONObject(i)
                val table = e.getString("tableName")
                sql.execSQL(e.getString("createSql").replace("\${TABLE_NAME}", table))
                val indexes = e.optJSONArray("indices")
                if (indexes != null) for (j in 0 until indexes.length()) {
                    sql.execSQL(indexes.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", table))
                }
            }
            val queries = schema.getJSONArray("setupQueries")
            for (i in 0 until queries.length()) sql.execSQL(queries.getString(i))
            sql.execSQL("INSERT INTO child (id,nickname,grade,curriculumId,term,displayCounter,createdAt) VALUES ('old-child','合成旧档',5,'sujiao',1,0,1)")
            sql.version = 1
        }
        val db = AppDatabase.open(context, name)
        try {
            assertEquals("old-child", db.errorDao().firstChild()!!.id)
            assertNull(db.errorDao().analysis("not-present"))
            assertEquals(4, db.openHelper.readableDatabase.version)
        } finally { db.close(); context.deleteDatabase(name) }
    }
    @Test
    fun historicalSchemasMigrateStepByStepWithoutLosingFamilyRows() {
        val instrumentation = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
        @Suppress("DEPRECATION")
        val helper = androidx.room.testing.MigrationTestHelper(
            instrumentation, AppDatabase::class.java.canonicalName!!,
            androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory()
        )
        val name = "migration-steps-${UUID.randomUUID()}.db"
        fun checkCount(sql: androidx.sqlite.db.SupportSQLiteDatabase, table: String, expected: Int) {
            sql.query("SELECT COUNT(*) FROM $table").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(table, expected, cursor.getInt(0))
            }
        }
        fun checkFamily(sql: androidx.sqlite.db.SupportSQLiteDatabase) {
            checkCount(sql, "child", 1)
            checkCount(sql, "knowledge_node", 1)
            checkCount(sql, "question", 1)
            checkCount(sql, "question_attempt", 1)
            sql.query("SELECT stemText, correctAnswer, primaryNodeId FROM question WHERE id='old-q'").use {
                assertTrue(it.moveToFirst())
                assertEquals("合成旧题", it.getString(0))
                assertEquals("9", it.getString(1))
                assertEquals("old-node", it.getString(2))
            }
            sql.query("SELECT originalAnswer FROM question_attempt WHERE id='old-attempt'").use {
                assertTrue(it.moveToFirst())
                assertEquals("8", it.getString(0))
            }
            sql.query("PRAGMA foreign_key_check").use { assertFalse(it.moveToFirst()) }
        }
        try {
            helper.createDatabase(name, 1).use { sql ->
                sql.execSQL("INSERT INTO child VALUES ('old-child','合成旧档',5,'sujiao',1,0,1)")
                sql.execSQL("INSERT INTO knowledge_node (id,subjectId,grade,curriculumId,term,name,orderNo,isLeaf,treeVersion,active,verified,origin) VALUES ('old-node','math',5,'sujiao',1,'合成节点',1,1,'old-tree',1,1,'MANUAL')")
                sql.execSQL("INSERT INTO question (id,childId,subjectId,grade,curriculumId,primaryNodeId,stemText,answerType,correctAnswer,solutionStepsJson,needsCleanImage,cleanImageVerified,status,source,createdAt,updatedAt,revision) VALUES ('old-q','old-child','math',5,'sujiao','old-node','合成旧题','NUMERIC','9','[]',0,0,'DRAFT','MANUAL',1,1,0)")
                sql.execSQL("INSERT INTO question_attempt (id,questionId,originalImagePathsJson,imageHashesJson,originalAnswer,capturedAt) VALUES ('old-attempt','old-q','[]','[]','8',1)")
                checkFamily(sql)
            }
            helper.runMigrationsAndValidate(name, 2, true, AppDatabase.MIGRATION_1_2).use { sql ->
                checkFamily(sql)
                sql.execSQL("INSERT INTO analysis_record VALUES ('old-analysis','old-q',0,'FAILED',NULL,1)")
                checkCount(sql, "analysis_record", 1)
            }
            helper.runMigrationsAndValidate(name, 3, true, AppDatabase.MIGRATION_2_3).use { sql ->
                checkFamily(sql)
                checkCount(sql, "analysis_record", 1)
                sql.execSQL("INSERT INTO practice_session (id,questionId,kind,day,stateRevision,questionRevision,hintUsed,answerRevealed,submitted,responseText,finished) VALUES ('old-practice','old-q','FREE','2026-01-01',0,0,0,0,1,'9',1)")
                sql.execSQL("INSERT INTO print_batch (id,childId,batchNo,createdAt,filterJson,status) VALUES ('old-batch','old-child','0001',1,'{}','READY')")
                sql.execSQL("INSERT INTO print_batch_item (id,batchId,questionId,questionRevision,stateRevisionAtExport,orderNo,questionSnapshotJson) VALUES ('old-item','old-batch','old-q',0,0,1,'{}')")
                checkCount(sql, "practice_session", 1)
                checkCount(sql, "print_batch_item", 1)
            }
            helper.runMigrationsAndValidate(name, 4, true, AppDatabase.MIGRATION_3_4).use { sql ->
                checkFamily(sql)
                checkCount(sql, "analysis_record", 1)
                checkCount(sql, "practice_session", 1)
                checkCount(sql, "print_batch", 1)
                checkCount(sql, "print_batch_item", 1)
                checkCount(sql, "textbook", 0)
                sql.query("SELECT responseText FROM practice_session WHERE id='old-practice'").use {
                    assertTrue(it.moveToFirst()); assertEquals("9", it.getString(0))
                }
            }
        } finally { context.deleteDatabase(name) }
    }

    @Test
    fun catalogRejectsWrongIdentityUnknownNodesAndInvalidPageWithoutWritingDirectory()=runBlocking{
        val server=MockWebServer()
        server.start()
        try{
            val settings=ProxySettings(server.url("/").toString().replace("localhost","127.0.0.1"),"synthetic-token-123456")
            val tree=KnowledgeAssets.loadMathGrade5(context)
            val seed=TextbookSeed.parse(context.assets.open(TextbookSeed.ASSET).bufferedReader().use{it.readText()})
            val unknown=seed.book.copy(seedRevision=0)
            val client=AnalysisClient()
            val rid=UUID.randomUUID().toString()
            val health="""{"status":"ready","mock_mode":false,"key_configured":true,"real_analysis_enabled":true,"pricing_confirmed":true,"model":"qwen3-vl-plus"}"""
            val response="""{"request_id":"$rid","schema_version":1,"source":"real","provider":"dashscope","model":"qwen3-vl-plus","prompt_version":"catalog-v1","usage":{"input_tokens":100,"output_tokens":20,"estimated_cost_cny":0.002},"catalog":{"chapters":[{"name":"合成章节","printed_page":null,"confidence":0.8,"knowledge_node_ids":["M_DEC_DIV_02"],"sections":[]}],"unrecognized_items":[]}}"""
            fun enqueue(body:String){server.enqueue(MockResponse().setBody(health));server.enqueue(MockResponse().setBody(body))}
            val pages=mapOf(2 to byteArrayOf(1,2,3,4))
            enqueue(response)
            val result=client.catalog(settings,rid,tree,unknown,pages)
            assertNull(result.chapters.single().printedPage)
            assertEquals(listOf("M_DEC_DIV_02"),result.chapters.single().nodes)
            assertEquals("/health",server.takeRequest().path)
            val req=server.takeRequest()
            assertEquals("/v1/analyze-textbook-catalog",req.path)
            val sent=JSONObject(req.body.readUtf8())
            assertFalse(sent.has("child_id"));assertFalse(sent.has("file_hash"))
            assertEquals(1,sent.getJSONArray("pages").length())
            val page=sent.getJSONArray("pages").getJSONObject(0)
            assertEquals(2,page.getInt("pdf_page_index"))
            assertEquals("AQIDBA==",page.getJSONObject("image").getString("base64"))
            for(bad in listOf(response.replace(rid,"wrong"),response.replace("M_DEC_DIV_02","UNKNOWN_NODE"),
                response.replace("\"printed_page\":null","\"printed_page\":0"),response.replace("\"source\":\"real\"","\"source\":\"mock\""))){
                enqueue(bad)
                assertTrue(runCatching{client.catalog(settings,rid,tree,unknown,pages)}.isFailure)
            }
            val count=server.requestCount
            assertTrue(runCatching{client.catalog(settings,rid,tree,seed.book,pages)}.isFailure)
            assertTrue(runCatching{client.catalog(settings,rid,tree,unknown,mapOf(-1 to byteArrayOf(1)))}.isFailure)
            assertEquals(count,server.requestCount)
        }finally{server.shutdown()}
    }

    @Test fun pageCandidatesKeepExactCropAndPageReceiptAndNeverAutoConfirm()=runBlocking {
        val name="page-candidates-${UUID.randomUUID()}.db"
        val db=AppDatabase.open(context,name)
        val store=EvidenceStore(context)
        val cleanup=mutableSetOf<String>()
        val pageId=UUID.randomUUID().toString()
        val bitmap=Bitmap.createBitmap(400,600,Bitmap.Config.ARGB_8888)
        val bytes=try {
            val canvas=android.graphics.Canvas(bitmap)
            canvas.drawColor(android.graphics.Color.WHITE)
            val paint=android.graphics.Paint().apply{color=android.graphics.Color.RED}
            canvas.drawRect(0f,0f,400f,300f,paint)
            paint.color=android.graphics.Color.BLUE
            canvas.drawRect(0f,300f,400f,600f,paint)
            java.io.ByteArrayOutputStream().use{out->check(bitmap.compress(Bitmap.CompressFormat.JPEG,90,out));out.toByteArray()}
        }finally{bitmap.recycle()}
        try {
            val root=JSONObject(response(pageId))
            val a=root.getJSONObject("analysis")
            root.remove("analysis")
            root.put("prompt_version","page-v1")
            root.put("page",JSONObject().put("requires_parent_review",true).put("more_possible",false)
                .put("rejected",org.json.JSONArray()).put("items",org.json.JSONArray()
                .put(JSONObject().put("index",0).put("box",org.json.JSONArray(listOf(0,0,1000,400))).put("analysis",a))
                .put(JSONObject().put("index",1).put("box",org.json.JSONArray(listOf(0,600,1000,1000))).put("analysis",a))))
            val snapshot=top.haice.errorhunter.claude.domain.PageAnalysisValidator.parse(root.toString(),
                top.haice.errorhunter.claude.domain.AnalysisContext(pageId,nodes),"qwen3-vl-plus",bytes)
            val prepared=PreparedPageIntake.prepare(snapshot)
            val left=prepared.previewCopy(0)
            val right=prepared.previewCopy(1)
            assertFalse(left.contentEquals(right))
            assertTrue(snapshot.matches(bytes))
            fun center(data:ByteArray):Int {
                val b=android.graphics.BitmapFactory.decodeByteArray(data,0,data.size)
                return try{assertEquals(400,b.width);assertEquals(240,b.height);b.getPixel(b.width/2,b.height/2)}finally{b.recycle()}
            }
            assertTrue(android.graphics.Color.red(center(left))>200)
            assertTrue(android.graphics.Color.blue(center(right))>200)
            val changed=prepared.previewCopy(1);changed[0]=0
            assertArrayEquals(right,prepared.previewCopy(1))
            val repo=ErrorRepository(db,SystemFamilyClock(),originals=store)
            repo.seedKnowledge(KnowledgeAssets.loadMathGrade5(context))
            val child=repo.createChildIfAbsent("整页测试",1)
            assertTrue(runCatching{repo.createPageCandidateDrafts(child.id,prepared,setOf(2))}.isFailure)
            assertEquals(0,db.errorDao().questionCount(child.id))
            val first=repo.createPageCandidateDrafts(child.id,prepared,setOf(1))
            val q=first.questionIds.single()
            val draft=repo.loadDraft(q)!!
            val path=draft.input.originalImagePaths.single();cleanup.add(path)
            assertArrayEquals(right,store.verifiedFile(path)!!.readBytes())
            assertEquals("9",draft.input.correctAnswer)
            assertEquals("0.9",draft.input.childAnswer)
            assertNull(draft.input.cleanImagePath)
            assertFalse(draft.input.cleanImageVerified)
            assertEquals(QuestionStatus.NEED_CONFIRM,draft.status)
            assertEquals(0,db.errorDao().confirmedCountAll())
            assertNull(db.errorDao().reviewState(q))
            val record=db.errorDao().latestSuccessfulAnalysis(q)!!
            val saved=JSONObject(record.responseJson!!)
            assertNotEquals(pageId,record.requestId)
            assertEquals(0.0,saved.getJSONObject("usage").getDouble("estimated_cost_cny"),0.0)
            val receipt=saved.getJSONObject("page_receipt")
            assertEquals(pageId,receipt.getString("request_id"))
            assertEquals(snapshot.sha256,receipt.getString("image_sha256"))
            assertEquals(1,receipt.getInt("index"))
            assertEquals(0.0123,receipt.getJSONObject("usage").getDouble("estimated_cost_cny"),0.0000001)
            val repeat=repo.createPageCandidateDrafts(child.id,prepared,setOf(1))
            assertEquals(1,repeat.duplicates)
            assertTrue(repeat.questionIds.isEmpty())
            assertEquals(1,db.errorDao().questionCount(child.id))
        }finally{db.close();context.deleteDatabase(name);cleanup.forEach{store.verifiedFile(it)?.delete()}}
    }

}
