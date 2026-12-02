package top.haice.errorhunter.claude.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import top.haice.errorhunter.claude.data.local.AppDatabase
import java.io.*
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class RestorePreview internal constructor(internal val dir:File,internal val snapshot:JSONObject,
    internal val files:Set<String>,val children:Int,val questions:Int,val books:Int,val missingBooks:Int,
    val backupTime:Long?,val currentQuestions:Int){
    fun discard(){dir.deleteRecursively()}
}

class BackupManager(private val context:Context,private val db:AppDatabase,private val treeVersion:String){
    private val tables=listOf("child","knowledge_node","question","question_attempt","error_summary",
        "review_state","review_history","analysis_record","practice_session","print_batch","print_batch_item",
        "textbook","textbook_chapter","textbook_mapping","child_current_textbook")
    private val dir=File(context.cacheDir,"eh-backup")
    private val imagePattern=Regex("(clean-images/[a-f0-9]{64}[.]png|original-evidence/[a-f0-9]{64}[.]img)")
    private val bookPattern=Regex("textbooks/[a-f0-9]{64}[.]pdf")
    private val limit=BackupCipher.MAX_BYTES
    private fun temporary():File {
        check(dir.isDirectory||dir.mkdirs())
        val f=File(dir,UUID.randomUUID().toString());check(f.mkdir());return f
    }
    fun pruneTemporary(){val cutoff=System.currentTimeMillis()-24L*60*60*1000
        dir.listFiles()?.filter{it.lastModified()<cutoff}?.forEach{it.deleteRecursively()}}
    private fun validPath(path:String)=imagePattern.matches(path)||bookPattern.matches(path)
    private fun fileHash(path:String)=path.substringAfterLast('/').substringBefore('.')
    private fun rows(snapshot:JSONObject,table:String):List<JSONObject>{
        val a=snapshot.getJSONArray(table);require(a.length()<=100_000){"数据条数过多"}
        return (0 until a.length()).map{a.getJSONObject(it)}
    }
    private fun requiredImages(s:JSONObject):Set<String> = buildSet{
        rows(s,"question").forEach{q->if(!q.isNull("cleanImagePath"))add(q.getString("cleanImagePath"))}
        rows(s,"question_attempt").forEach{a->
            val paths=JSONArray(a.getString("originalImagePathsJson"))
            for(i in 0 until paths.length())add(paths.getString(i))
        }
        rows(s,"print_batch_item").forEach{r->
            val snapshot=JSONObject(r.getString("questionSnapshotJson"))
            if(!snapshot.isNull("image"))add(snapshot.getString("image"))
        }
    }.also{paths->require(paths.all{imagePattern.matches(it)}){"存在无效图片引用"}}
    private fun bookFiles(s:JSONObject):Set<String> = rows(s,"textbook").map{"textbooks/"+it.getString("fileHash")+".pdf"}.toSet()
        .also{require(it.all{path->bookPattern.matches(path)})}
    private fun capture(sql:SupportSQLiteDatabase):JSONObject{
        val s=JSONObject()
        tables.forEach{table->
            val array=JSONArray()
            sql.query("SELECT * FROM $table").use{c->
                while(c.moveToNext()){
                    require(array.length()<100_000)
                    val row=JSONObject()
                    for(i in 0 until c.columnCount){
                        val value=when(c.getType(i)){
                            Cursor.FIELD_TYPE_NULL->JSONObject.NULL
                            Cursor.FIELD_TYPE_INTEGER->c.getLong(i)
                            Cursor.FIELD_TYPE_FLOAT->c.getDouble(i)
                            Cursor.FIELD_TYPE_STRING->c.getString(i)
                            else->error("备份遇到不支持的数据类型")
                        }
                        row.put(c.getColumnName(i),value)
                    }
                    if(table=="print_batch"){row.put("studentPdfPath",JSONObject.NULL);row.put("parentPdfPath",JSONObject.NULL)}
                    array.put(row)
                }
            }
            s.put(table,array)
        }
        require(rows(s,"question").none{it.getString("source")=="MOCK"}){"含Mock数据，不能作为家庭备份"}
        require(rows(s,"analysis_record").none{it.getString("status")=="PENDING"}){"请先结束AI分析"}
        return s
    }
    private fun copyBounded(input:InputStream,out:OutputStream,maximum:Long):Long{
        val buf=ByteArray(65536);var total=0L
        while(true){val n=input.read(buf);if(n<0)break;total+=n;require(total<=maximum){"归档或文件超过限制"};out.write(buf,0,n)}
        return total
    }
    private val safetyFile=File(context.filesDir,"restore-safety/latest.ehbak")
    fun safetyBackupUri():Uri?=safetyFile.takeIf{it.isFile}?.let{Uri.fromFile(it)}

    /** Caller holds a Room transaction so the rows and referenced resources agree. */
    private fun writeArchive(snapshot:JSONObject,zip:File,includeBooks:Boolean){
        validateRows(snapshot)
        val data=snapshot.toString().toByteArray(Charsets.UTF_8)
        require(data.size<=24*1024*1024){"数据库快照超过24MB"}
        val images=requiredImages(snapshot)
        val books=if(includeBooks)bookFiles(snapshot).filter{File(context.filesDir,it).isFile}.toSet()else emptySet()
        val paths=(images+books).sorted();require(paths.size<=4000)
        val manifest=JSONObject().put("format",1).put("databaseVersion",4).put("treeVersion",treeVersion).put("createdAtEpochMillis",System.currentTimeMillis())
        val entries=JSONObject();var total=data.size.toLong()
        ZipOutputStream(BufferedOutputStream(FileOutputStream(zip))).use{out->
            fun entry(name:String,bytes:ByteArray){
                out.putNextEntry(ZipEntry(name));out.write(bytes);out.closeEntry()
            }
            entry("snapshot.json",data)
            entries.put("snapshot.json",hash(data))
            for(path in paths){
                val f=File(context.filesDir,path)
                require(f.isFile&&ImageFiles.sha256(f)==fileHash(path)){"备份引用文件缺失或损坏：$path"}
                require(f.length()<=limit-total){"备份资源超过256MB"}
            require(f.length()<=(if(bookPattern.matches(path))100L*1024*1024 else 48L*1024*1024)){"备份单个资源超过限制"}
                out.putNextEntry(ZipEntry(path))
                total+=f.inputStream().use{copyBounded(it,out,limit-total)}
                out.closeEntry();entries.put(path,fileHash(path))
            }
            val manifestBytes=manifest.put("files",entries).toString().toByteArray(Charsets.UTF_8)
        require(manifestBytes.size<=1024*1024&&total+manifestBytes.size<=limit){"备份清单或资源超过限制"}
        entry("manifest.json",manifestBytes)
        }
    }

    /** Authenticate and read every record back before replacing the previous safety file. */
    private fun createSafetyBackup(sql:SupportSQLiteDatabase,password:CharArray,work:File){
        val snapshot=capture(sql)
        if(rows(snapshot,"child").isEmpty())return
        val zip=File(work,"safety-plain.zip")
        writeArchive(snapshot,zip,true)
        val parent=checkNotNull(safetyFile.parentFile)
        check(parent.isDirectory||parent.mkdirs()){"无法建立本机保底目录"}
        val encrypted=File.createTempFile("safety-",".tmp",parent)
        try{
            zip.inputStream().use{input->FileOutputStream(encrypted).use{out->
                BackupCipher.encrypt(input,out,password);out.fd.sync()
            }}
            val digest=java.security.MessageDigest.getInstance("SHA-256")
            val sink=object:OutputStream(){
                override fun write(b:Int){}
                override fun write(b:ByteArray,off:Int,len:Int){}
            }
            encrypted.inputStream().use{input->
                java.security.DigestOutputStream(sink,digest).use{out->BackupCipher.decrypt(input,out,password)}
            }
            require(digest.digest().joinToString(""){"%02x".format(it)}==ImageFiles.sha256(zip)){"保底备份回读校验失败"}
            // Atomic same-directory replacement only after authentication succeeds.
            android.system.Os.rename(encrypted.absolutePath,safetyFile.absolutePath)
            val directoryFd=android.system.Os.open(parent.absolutePath,android.system.OsConstants.O_RDONLY or android.system.OsConstants.O_DIRECTORY,0)
            try{android.system.Os.fsync(directoryFd)}finally{android.system.Os.close(directoryFd)}
        }finally{encrypted.delete();zip.delete()}
    }

    /** Logical transaction captures all rows and copies referenced immutable resources in that same snapshot. */
    suspend fun export(uri:Uri,password:CharArray,includeBooks:Boolean)=withContext(Dispatchers.IO){
        val work=temporary()
        try{
            val zip=File(work,"plain.zip")
            db.withTransaction{
                val snapshot=capture(db.openHelper.writableDatabase)
                writeArchive(snapshot,zip,includeBooks)
            }
            // Encrypt to private temporary file before opening external SAF destination.
            val encrypted=File(work,"encrypted.ehbak")
            zip.inputStream().use{input->FileOutputStream(encrypted).use{out->BackupCipher.encrypt(input,out,password);out.fd.sync()}}
            zip.delete()
            context.contentResolver.openOutputStream(uri,"wt")?.use{out->encrypted.inputStream().use{it.copyTo(out)}}?:error("无法写入备份位置")
            // SAF providers can report a successful write even if the destination is incomplete.
            // Compare every encrypted byte by length and digest, without exposing plaintext.
            val expectedLength=encrypted.length()
            val digest=java.security.MessageDigest.getInstance("SHA-256")
            var total=0L
            context.contentResolver.openInputStream(uri)?.use{input->
                val buf=ByteArray(65536)
                while(true){
                    val n=input.read(buf)
                    if(n<0)break
                    total+=n
                    require(total<=expectedLength){"备份文件回读长度异常"}
                    digest.update(buf,0,n)
                }
            }?:error("无法回读备份文件")
            require(total==expectedLength&&digest.digest().joinToString(""){"%02x".format(it)}==ImageFiles.sha256(encrypted)){"备份文件回读校验失败"}
        }finally{work.deleteRecursively();password.fill('\u0000')}
    }
    private fun hash(bytes:ByteArray)=java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it)}
    /** Authenticate the entire archive before ZIP parsing; stage all entries in private storage. */
    suspend fun inspect(uri:Uri,password:CharArray):RestorePreview=withContext(Dispatchers.IO){
        val work=temporary()
        try{
            val zip=File(work,"archive.zip")
            context.contentResolver.openInputStream(uri)?.use{input->
                FileOutputStream(zip).use{out->BackupCipher.decrypt(BufferedInputStream(input),out,password)}
            }?:error("无法读取备份")
            val payload=File(work,"payload");check(payload.mkdir())
            val names=linkedSetOf<String>();var total=0L
            ZipInputStream(BufferedInputStream(zip.inputStream())).use{zin->
                while(true){
                    val e=zin.nextEntry?:break
                    val name=e.name
                    require(!e.isDirectory&&(name=="manifest.json"||name=="snapshot.json"||validPath(name))){"归档路径不合法"}
                    require(names.add(name)&&names.size<=4002){"重复条目或文件过多"}
                    val f=File(payload,name);check(f.parentFile!!.isDirectory||f.parentFile!!.mkdirs())
                    val max=when(name){"manifest.json"->1024L*1024;"snapshot.json"->24L*1024*1024;else->if(bookPattern.matches(name))100L*1024*1024 else 48L*1024*1024}
                    total+=FileOutputStream(f).use{copyBounded(zin,it,minOf(max,limit-total))}
                    zin.closeEntry()
                }
            }
            zip.delete()
            require("manifest.json" in names&&"snapshot.json" in names){"缺少归档清单或快照"}
            val manifest=JSONObject(File(payload,"manifest.json").readText())
            require(manifest.getInt("format")==1&&manifest.getInt("databaseVersion")==4){"备份格式或数据库版本不支持"}
            require(manifest.getString("treeVersion")==treeVersion){"知识树版本不兼容"}
            val entries=manifest.getJSONObject("files")
            require(entries.keys().asSequence().toSet()==names-"manifest.json"){"归档清单不一致"}
            entries.keys().forEach{n->
                val h=entries.getString(n)
                require(h.matches(Regex("[a-f0-9]{64}"))&&ImageFiles.sha256(File(payload,n))==h){"备份文件校验失败"}
                if(validPath(n))require(h==fileHash(n)){"文件名与内容哈希不一致"}
            }
            val s=JSONObject(File(payload,"snapshot.json").readText())
            require(s.keys().asSequence().toSet()==tables.toSet()){"数据快照表不完整"}
            val images=requiredImages(s);val books=bookFiles(s);val assets=names-setOf("manifest.json","snapshot.json")
            require(assets.containsAll(images)&&assets.all{it in images||it in books}){"资源引用不完整"}
            validateRows(s)
            // Validate the complete relational snapshot against a fresh Room schema before preview.
            val validationName="restore-validation-${UUID.randomUUID()}.db"
            val validation=AppDatabase.open(context,validationName)
            try{validation.withTransaction{replaceRows(validation.openHelper.writableDatabase,s)}}
            finally{validation.close();context.deleteDatabase(validationName)}
            val currentQuestions=db.withTransaction{
                db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM question").use{c->check(c.moveToFirst());c.getInt(0)}
            }
            RestorePreview(work,s,assets,rows(s,"child").size,rows(s,"question").size,books.size,(books-assets).size,
                manifest.optLong("createdAtEpochMillis",0L).takeIf{it>0L},currentQuestions)
        }catch(t:Throwable){work.deleteRecursively();throw t}finally{password.fill('\u0000')}
    }
    private fun validateRows(s:JSONObject){
        require(rows(s,"child").size==1){"备份必须包含一个孩子档案"}
        require(rows(s,"question").none{it.getString("source")=="MOCK"}){"不能恢复Mock数据"}
        val ids=rows(s,"question").map{it.getString("id")}.toSet()
        val knowledge=rows(s,"knowledge_node").associateBy{it.getString("id")}
        require(knowledge.size==rows(s,"knowledge_node").size)
        knowledge.values.forEach{node->
            val seen=mutableSetOf<String>();var current:JSONObject?=node
            while(current!=null){val id=current.getString("id");require(seen.add(id)){"知识树存在循环"}
                current=if(current.isNull("parentId"))null else knowledge[current.getString("parentId")]?:error("知识树父节点缺失")}
        }
        rows(s,"question").forEach{q->
            if(!q.isNull("primaryNodeId"))require(q.getString("primaryNodeId") in knowledge)
            if(q.getInt("cleanImageVerified")!=0)require(!q.isNull("cleanImagePath"))
            if(q.getString("status")=="CONFIRMED"){
                require(!q.isNull("displayNo")&&!q.isNull("correctAnswer")&&!q.isNull("primaryNodeId"))
                if(q.getInt("needsCleanImage")!=0)require(q.getInt("cleanImageVerified")!=0)
            }
        }
        rows(s,"review_state").forEach{require(it.getString("questionId") in ids&&it.getInt("stage") in 0..4)}
        val books=rows(s,"textbook").associateBy{it.getString("id")}
        rows(s,"textbook_mapping").forEach{m->
            val b=books[m.getString("textbookId")]?:error("教材映射无教材")
            require(m.getString("nodeId") in knowledge&&m.getInt("startIndex") in 0 until b.getInt("pageCount")&&m.getInt("endIndex") in m.getInt("startIndex") until b.getInt("pageCount"))
        }
        rows(s,"child_current_textbook").forEach{r->require(books[r.getString("textbookId")]?.getInt("term")==r.getInt("term"))}
    }
    private fun columns(sql:SupportSQLiteDatabase,table:String):Set<String> = buildSet{
        sql.query("PRAGMA table_info($table)").use{c->while(c.moveToNext())add(c.getString(c.getColumnIndexOrThrow("name")))}
    }
    private fun replaceRows(sql:SupportSQLiteDatabase,snapshot:JSONObject){
        sql.execSQL("PRAGMA defer_foreign_keys=ON")
        tables.asReversed().forEach{sql.execSQL("DELETE FROM $it")}
        for(table in tables){
            val cols=columns(sql,table)
            val sourceRows=rows(snapshot,table)
            // Parents precede children even on SQLite versions that do not defer this constraint.
            val ordered=if(table=="knowledge_node"){
                val byId=sourceRows.associateBy{it.getString("id")}
                fun depth(r:JSONObject):Int {var n=0;var x=r;while(!x.isNull("parentId")){n++;x=checkNotNull(byId[x.getString("parentId")])};return n}
                sourceRows.sortedBy{depth(it)}
            }else sourceRows
            for(row in ordered){
                require(row.keys().asSequence().toSet()==cols){"数据列与当前数据库不匹配"}
                val v=ContentValues()
                cols.forEach{k->
                    when(val x=row.get(k)){
                        JSONObject.NULL->v.putNull(k)
                        is String->v.put(k,x)
                        is Int->v.put(k,x)
                        is Long->v.put(k,x)
                        is Double->v.put(k,x)
                        else->error("恢复数据类型不合法")
                    }
                }
                if(table=="print_batch"){v.putNull("studentPdfPath");v.putNull("parentPdfPath")}
                require(sql.insert(table,SQLiteDatabase.CONFLICT_ABORT,v)!=-1L){"恢复写入失败"}
            }
        }
        sql.execSQL("UPDATE analysis_record SET status='INTERRUPTED' WHERE status='PENDING'")
        sql.execSQL("UPDATE question SET status='DRAFT',revision=revision+1 WHERE status='ANALYZING'")
        sql.query("PRAGMA foreign_key_check").use{require(!it.moveToFirst()){"恢复数据引用不完整"}}
    }
    /** New content-addressed files are published first; existing referenced files are never overwritten.
     * All row replacement is atomic. On failure the old database and its files remain untouched.
     */
    suspend fun restore(plan:RestorePreview,safetyPassword:CharArray)=withContext(Dispatchers.IO+NonCancellable){
        val newly=mutableListOf<File>()
        var work:File?=null
        try{
            require(plan.dir.parentFile==dir&&plan.dir.isDirectory){"恢复预览已失效"}
            require(safetyPassword.size in 8..128){"保底密码须为8～128字符"}
            val safetyWork=temporary()
            work=safetyWork
            db.withTransaction{
                val sql=db.openHelper.writableDatabase
                validateRows(plan.snapshot)
                // Snapshot and replacement share the same transaction: no intervening writes.
                createSafetyBackup(sql,safetyPassword,safetyWork)
                for(path in plan.files){
                    require(validPath(path))
                    val source=File(plan.dir,"payload/$path")
                    require(source.isFile&&ImageFiles.sha256(source)==fileHash(path)){"恢复资源已损坏"}
                    val dest=File(context.filesDir,path)
                    if(dest.exists()){require(dest.isFile&&ImageFiles.sha256(dest)==fileHash(path)){"设备已有同名损坏文件"};continue}
                    check(dest.parentFile!!.isDirectory||dest.parentFile!!.mkdirs())
                    val temp=File.createTempFile("restore-",".tmp",dest.parentFile)
                    try{
                        source.inputStream().use{input->FileOutputStream(temp).use{out->input.copyTo(out);out.fd.sync()}}
                        check(temp.renameTo(dest));newly.add(dest)
                    }finally{temp.delete()}
                }
                replaceRows(sql,plan.snapshot)
            }
        }catch(t:Throwable){newly.forEach{it.delete()};throw t}
        finally{work?.deleteRecursively();safetyPassword.fill('\u0000')}
        plan.discard()
    }
}
