package top.haice.errorhunter.claude

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import top.haice.errorhunter.claude.data.*
import top.haice.errorhunter.claude.data.local.AppDatabase
import top.haice.errorhunter.claude.domain.*
import java.io.File
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.UUID
import java.util.zip.ZipOutputStream
import java.util.zip.ZipEntry

@RunWith(AndroidJUnit4::class)
class BackupDeviceTest{
    private val context:Context get()=ApplicationProvider.getApplicationContext()
    private val password="synthetic-pass-12983"
    @Test fun encryptedSnapshotRestoresConfirmedQuestionHistoryImagesAndBookMetadataAcrossDatabases()=runBlocking{
        val name="backup-source-${UUID.randomUUID()}.db";val targetName="backup-target-${UUID.randomUUID()}.db"
        val source=AppDatabase.open(context,name);val target=AppDatabase.open(context,targetName)
        val file=File.createTempFile("synthetic-backup-",".ehbak",context.cacheDir)
        val photo=File.createTempFile("synthetic-photo-",".png",context.cacheDir)
        val cleanFile=File.createTempFile("synthetic-clean-",".png",context.cacheDir)
        val tree=KnowledgeAssets.loadMathGrade5(context)
        val clock=SystemFamilyClock()
        val images=CleanImageStore(context);val originals=EvidenceStore(context)
        var evidence:String?=null;var clean:String?=null
        try{
            val bitmap=Bitmap.createBitmap(32,20,Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(Color.RED);photo.outputStream().use{bitmap.compress(Bitmap.CompressFormat.PNG,100,it)}
            bitmap.eraseColor(Color.BLUE);cleanFile.outputStream().use{bitmap.compress(Bitmap.CompressFormat.PNG,100,it)};bitmap.recycle()
            val p=originals.importFrom(Uri.fromFile(photo));evidence=p
            val c=images.importFrom(Uri.fromFile(cleanFile));clean=c
            val repo=ErrorRepository(source,clock,cleanImages=images,originals=originals)
            repo.seedKnowledge(tree)
            val child=repo.createChildIfAbsent("合成备份档案",1)
            val draft=repo.saveDraft(child.id,null,DraftInput(stemText="备份题面",correctAnswer="42",primaryNodeId="M_DEC_DIV_02",
                needsFigure=true,cleanImagePath=c,cleanImageVerified=true,originalImagePaths=listOf(p))) as DraftSaveResult.Saved
            assertTrue(repo.confirm(draft.questionId) is ConfirmResult.Confirmed)
            val practice=PracticeRepository(source,repo,clock)
            val session=practice.start(child.id,draft.questionId,PracticeKind.FREE)
            practice.submit(child.id,session.id,"42")
            practice.finish(child.id,session.id,ReviewResult.INDEPENDENT_CORRECT)
            val batches=PrintBatchRepository(source,repo,practice,clock)
            val batch=batches.create(child.id,setOf(draft.questionId),tree.leafOrder(),"手选",PracticeKind.FREE)
            val books=TextbookRepository(context,source);books.seedKnown()
            val book=books.current(child.id,1)!!;books.select(child.id,book.id)
            val manager=BackupManager(context,source,tree.version)
            manager.export(Uri.fromFile(file),password.toCharArray(),false)
            assertEquals("EHBAK001",String(file.inputStream().use{it.readNBytesCompat(8)},Charsets.US_ASCII))
            assertFalse(file.readBytes().toString(Charsets.ISO_8859_1).contains("synthetic-pass"))
            val targetRepo=ErrorRepository(target,clock,cleanImages=images,originals=originals)
            targetRepo.seedKnowledge(tree)
            val old=targetRepo.createChildIfAbsent("原档案",1)
            val oldDraft=targetRepo.saveDraft(old.id,null,DraftInput(stemText="恢复前新增题",correctAnswer="8",
                primaryNodeId="M_DEC_DIV_02")) as DraftSaveResult.Saved
            assertTrue(targetRepo.confirm(oldDraft.questionId) is ConfirmResult.Confirmed)
            val restore=BackupManager(context,target,tree.version)
            assertTrue(runCatching{restore.inspect(Uri.fromFile(file),"incorrect-pass".toCharArray())}.isFailure)
            assertEquals(old.id,target.errorDao().firstChild()!!.id)
            // Files must actually be restored, not just survive in the same app files directory.
            assertTrue(File(context.filesDir,p).delete());assertTrue(File(context.filesDir,c).delete())
            val plan=restore.inspect(Uri.fromFile(file),password.toCharArray())
            assertEquals(1,plan.children);assertEquals(1,plan.questions);assertEquals(1,plan.books);assertEquals(1,plan.missingBooks)
            assertNotNull(plan.backupTime);assertEquals(1,plan.currentQuestions)
            assertEquals(old.id,target.errorDao().firstChild()!!.id)
            assertTrue(runCatching{restore.restore(plan,"short".toCharArray())}.isFailure)
            assertNotNull(target.errorDao().question(oldDraft.questionId))
            restore.restore(plan,password.toCharArray())
            assertNotNull(restore.safetyBackupUri())
            assertEquals(child.id,target.errorDao().firstChild()!!.id)
            assertEquals("CONFIRMED",target.errorDao().question(draft.questionId)!!.status)
            assertEquals(2,target.errorDao().historyCount(draft.questionId))
            assertNotNull(originals.verifiedFile(p));assertNotNull(images.verifiedFile(c))
            assertEquals(c,targetRepo.studentSheet(child.id,setOf(draft.questionId)).single().cleanImagePath)
            val restoredBooks=TextbookRepository(context,target)
            assertEquals(book.id,restoredBooks.current(child.id,1)!!.id);assertEquals(23,restoredBooks.mappings(book.id).size)
            assertEquals("42",PrintBatchRepository(target,targetRepo,PracticeRepository(target,targetRepo,clock),clock).parent(child.id,batch.id).single().answer)
            val corrupted=File.createTempFile("corrupt-",".ehbak",context.cacheDir)
            try{
                val bytes=file.readBytes();bytes[bytes.lastIndex]=(bytes.last().toInt() xor 1).toByte();corrupted.writeBytes(bytes)
                assertTrue(runCatching{restore.inspect(Uri.fromFile(corrupted),password.toCharArray())}.isFailure)
                corrupted.writeBytes(file.readBytes().dropLast(1).toByteArray())
                assertTrue(runCatching{restore.inspect(Uri.fromFile(corrupted),password.toCharArray())}.isFailure)
                assertEquals(child.id,target.errorDao().firstChild()!!.id)
            }finally{corrupted.delete()}
            // Recover the exact pre-restore family, including its newly confirmed question.
            val safety=restore.inspect(checkNotNull(restore.safetyBackupUri()),password.toCharArray())
            assertEquals(1,safety.questions)
            restore.restore(safety,password.toCharArray())
            assertEquals(old.id,target.errorDao().firstChild()!!.id)
            assertEquals("恢复前新增题",target.errorDao().question(oldDraft.questionId)!!.stemText)
            assertEquals("CONFIRMED",target.errorDao().question(oldDraft.questionId)!!.status)
            assertNull(target.errorDao().question(draft.questionId))
        }finally{BackupManager(context,target,tree.version).safetyBackupUri()?.path?.let{File(it).delete()}
            source.close();target.close();context.deleteDatabase(name);context.deleteDatabase(targetName);file.delete();photo.delete();cleanFile.delete()
            evidence?.let{File(context.filesDir,it).delete()};clean?.let{File(context.filesDir,it).delete()}}
    }

    @Test fun authenticatedArchiveRejectsPathTraversalWithoutTouchingDatabase()=runBlocking{
        val name="backup-malicious-${UUID.randomUUID()}.db";val db=AppDatabase.open(context,name)
        val f=File.createTempFile("malicious-",".ehbak",context.cacheDir)
        val tree=KnowledgeAssets.loadMathGrade5(context)
        try{
            val bytes=ByteArrayOutputStream()
            ZipOutputStream(bytes).use{z->z.putNextEntry(ZipEntry("../outside"));z.write("bad".toByteArray());z.closeEntry()}
            f.outputStream().use{BackupCipher.encrypt(ByteArrayInputStream(bytes.toByteArray()),it,password.toCharArray())}
            val repo=ErrorRepository(db,SystemFamilyClock());repo.seedKnowledge(tree);val child=repo.createChildIfAbsent("保留",1)
            assertTrue(runCatching{BackupManager(context,db,tree.version).inspect(Uri.fromFile(f),password.toCharArray())}.isFailure)
            assertEquals(child.id,db.errorDao().firstChild()!!.id)
        }finally{db.close();context.deleteDatabase(name);f.delete()}
    }
    private fun java.io.InputStream.readNBytesCompat(n:Int)=ByteArray(n).also{java.io.DataInputStream(this).readFully(it)}
}
