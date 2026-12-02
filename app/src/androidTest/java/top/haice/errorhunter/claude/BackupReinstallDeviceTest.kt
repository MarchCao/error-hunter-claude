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

/** These two methods are invoked separately with a real uninstall/reinstall between them. */
@RunWith(AndroidJUnit4::class)
class BackupReinstallDeviceTest {
    private val context:Context get()=ApplicationProvider.getApplicationContext()
    private val archive:File get()=File(context.filesDir,"reinstall-synthetic.ehbak")
    private val password="test-reinstall-92831"
    private val tree get()=KnowledgeAssets.loadMathGrade5(context)

    @Test fun phaseA_export()=runBlocking{
        val db=AppDatabase.open(context,"reinstall-source.db")
        val img=File(context.cacheDir,"reinstall-diagram.png")
        val clean=CleanImageStore(context)
        try{
            val b=Bitmap.createBitmap(40,30,Bitmap.Config.ARGB_8888)
            b.eraseColor(Color.GREEN)
            img.outputStream().use{b.compress(Bitmap.CompressFormat.PNG,100,it)}
            b.recycle()
            val path=clean.importFrom(Uri.fromFile(img))
            val clock=SystemFamilyClock()
            val repo=ErrorRepository(db,clock,cleanImages=clean)
            repo.seedKnowledge(tree)
            val child=repo.createChildIfAbsent("跨安装合成档案",1)
            val d=repo.saveDraft(child.id,null,DraftInput(stemText="合成几何题",correctAnswer="17",
                primaryNodeId="M_DEC_DIV_02",needsFigure=true,cleanImagePath=path,cleanImageVerified=true)) as DraftSaveResult.Saved
            assertTrue(repo.confirm(d.questionId) is ConfirmResult.Confirmed)
            val practice=PracticeRepository(db,repo,clock)
            val session=practice.start(child.id,d.questionId,PracticeKind.FREE)
            practice.submit(child.id,session.id,"17")
            practice.finish(child.id,session.id,ReviewResult.INDEPENDENT_CORRECT)
            TextbookRepository(context,db).seedKnown()
            BackupManager(context,db,tree.version).export(Uri.fromFile(archive),password.toCharArray(),false)
            assertTrue(archive.length()>100)
        }finally{db.close();img.delete()}
    }

    @Test fun phaseB_restore()=runBlocking{
        assertFalse(context.getDatabasePath("reinstall-source.db").exists())
        assertFalse(File(context.filesDir,"clean-images").exists())
        assertFalse(ParentPinStore(context).enabled())
        assertNull(ProxySettingsStore(context).load())
        val db=AppDatabase.open(context,"reinstall-target.db")
        try{
            assertNull(db.errorDao().firstChild())
            val manager=BackupManager(context,db,tree.version)
            val plan=manager.inspect(Uri.fromFile(archive),password.toCharArray())
            assertEquals(1,plan.questions)
            manager.restore(plan,password.toCharArray())
            assertNull(manager.safetyBackupUri())
            val child=db.errorDao().firstChild()!!
            assertEquals("跨安装合成档案",child.nickname)
            val q=db.errorDao().confirmed(child.id).single()
            assertEquals("17",q.correctAnswer)
            assertEquals(2,db.errorDao().historyCount(q.id))
            val clean=CleanImageStore(context)
            assertNotNull(clean.verifiedFile(q.cleanImagePath!!))
            assertEquals(23,TextbookRepository(context,db).mappings(TextbookRepository(context,db).current(child.id,1)!!.id).size)
            val safe=ErrorRepository(db,SystemFamilyClock(),cleanImages=clean).studentSheet(child.id,setOf(q.id)).single()
            assertEquals("合成几何题",safe.stem)
            assertEquals(q.cleanImagePath,safe.cleanImagePath)
        }finally{db.close();archive.delete()}
    }
}
