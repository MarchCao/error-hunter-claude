package top.haice.errorhunter.claude.ui

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import top.haice.errorhunter.claude.AppContainer
import top.haice.errorhunter.claude.data.TextbookPreview
import top.haice.errorhunter.claude.data.TextbookLink
import top.haice.errorhunter.claude.data.local.*

@Composable
fun TextbookScreen(container:AppContainer,child:ChildEntity,onBack:()->Unit){
    val repo=container.textbooks
    val books by repo.observeBooks().collectAsState(initial=emptyList())
    val scope=rememberCoroutineScope()
    var busy by remember{mutableStateOf(false)}
    var message by remember{mutableStateOf("")}
    var preview by remember{mutableStateOf<TextbookPreview?>(null)}
    var current by remember{mutableStateOf<String?>(null)}
    var reader by remember{mutableStateOf<TextbookEntity?>(null)}
    var delete by remember{mutableStateOf<TextbookEntity?>(null)}
    var reload by remember{mutableIntStateOf(0)}
    fun run(block:suspend ()->Unit){
        if(busy)return
        busy=true
        scope.launch{try{block()}catch(e:CancellationException){throw e}catch(e:Exception){message=e.message?:"教材操作失败"}finally{busy=false}}
    }
    LaunchedEffect(reload){
        try{repo.seedKnown();current=repo.current(child.id,child.term)?.id}
        catch(e:CancellationException){throw e}catch(e:Exception){message=e.message?:"教材种子初始化失败"}
    }
    val importer=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null)run{repo.seedKnown();preview?.file?.delete();preview=repo.prepare(uri)}
    }
    BackHandler(enabled=busy||reader!=null){if(!busy)reader=null}
    val reading=reader
    if(reading!=null){TextbookReader(container,reading,reading.lastPage,true,onImport={reader=null;importer.launch(arrayOf("application/pdf"))}){reader=null;reload++};return}
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
        TextButton(onClick=onBack,enabled=!busy){Text("‹ 返回")}
        Text("我的教材",style=MaterialTheme.typography.titleLarge)
        Text("预置目录和知识点映射；PDF须由家长自行导入合法取得的文件，不自动下载或上传。")
        Button(enabled=!busy,onClick={importer.launch(arrayOf("application/pdf"))},modifier=Modifier.testTag("textbook_import")){Text("导入教材PDF")}
        if(busy)CircularProgressIndicator()
        books.forEach{book->
            val exists=repo.present(book)
            SectionCard(title=book.title){
                Text("${book.publisher} · ${book.edition}")
                if(book.isbn.isNotBlank())Text("ISBN ${book.isbn}")
                Text("${book.pageCount} 页 · "+if(book.archived)"已归档" else if(exists)"已导入" else "PDF尚未导入 · 预置目录可用")
                if(book.id==current)Text("本学期当前教材")
                Button(enabled=!busy&&!book.archived,onClick={reader=book},modifier=Modifier.testTag("textbook_open_directory")){Text(if(exists)"阅读及映射" else "查看目录及映射")}
                if(!exists&&!book.archived) OutlinedButton(enabled=!busy,onClick={importer.launch(arrayOf("application/pdf"))}){Text("导入此版本PDF")}
                TextButton(enabled=!busy&&!book.archived,onClick={run{repo.select(child.id,book.id);reload++;message="已设置当前教材"}}){Text("设为本册当前教材")}
                TextButton(enabled=!busy&&exists,onClick={delete=book}){Text("删除本地PDF（保留目录）")}
                TextButton(enabled=!busy,onClick={run{repo.archive(book.id,!book.archived);reload++}}){Text(if(book.archived)"取消归档" else "归档")}
            }
        }
        if(message.isNotBlank())Text(message)
    }
    val p=preview
    if(p!=null){
        var title by remember(p){mutableStateOf("五年级数学")}
        var publisher by remember(p){mutableStateOf("")}
        var edition by remember(p){mutableStateOf("")}
        var term by remember(p){mutableIntStateOf(child.term)}
        var setCurrent by remember(p){mutableStateOf(false)}
        AlertDialog(onDismissRequest={if(!busy){p.file.delete();preview=null}},title={Text("确认导入教材")},text={
            Column(Modifier.heightIn(max=440.dp).verticalScroll(rememberScrollState())){
                Text("共 ${p.pages} 页 · SHA-256 ${p.hash.take(16)}…")
                if(p.seedMatch)Text("与2026年7月苏教版种子完全匹配，自动关联13个目录、23个映射。")
                else{
                    Text("未命中已知版本，不自动关联任何旧页码。")
                    OutlinedTextField(title,{title=it},label={Text("教材标题")})
                    OutlinedTextField(publisher,{publisher=it},label={Text("出版社")})
                    OutlinedTextField(edition,{edition=it},label={Text("版次")})
                    Row{FilterChip(term==1,{term=1},{Text("上册")});FilterChip(term==2,{term=2},{Text("下册")})}
                }
                Row{Checkbox(setCurrent,{setCurrent=it});Text("设为当前教材")}
                if(message.isNotBlank())Text(message)
            }
        },confirmButton={TextButton(enabled=!busy&&title.isNotBlank(),onClick={run{
            repo.accept(p,child.id,term,title,publisher,edition,setCurrent);preview=null;reload++;message="导入成功"
        }}){Text("确认导入")}},dismissButton={TextButton(enabled=!busy,onClick={p.file.delete();preview=null}){Text("取消")}})
    }
    delete?.let{book->AlertDialog(onDismissRequest={delete=null},title={Text("删除本地教材文件？")},text={Text("仅删除PDF，目录、映射及错题历史保留。可重新导入同一文件。")},confirmButton={
        TextButton(onClick={delete=null;run{repo.deleteFile(book.id);reload++;message="已删除本地PDF"}}){Text("确认删除")}
    },dismissButton={TextButton(onClick={delete=null}){Text("取消")}})}
}

@Composable
fun TextbookReader(container:AppContainer,book:TextbookEntity,start:Int,editable:Boolean,onImport:(()->Unit)?=null,onClose:()->Unit){
    val repo=container.textbooks
    val scope=rememberCoroutineScope()
    val hasPdf=repo.present(book)
    var page by remember(book.id,start){mutableIntStateOf(start.coerceIn(0,book.pageCount-1))}
    var chapters by remember{mutableStateOf(emptyList<TextbookChapterEntity>())}
    var links by remember{mutableStateOf(emptyList<TextbookMappingEntity>())}
    var bitmap by remember{mutableStateOf<Bitmap?>(null)}
    var scale by remember{mutableFloatStateOf(1f)}
    var x by remember{mutableFloatStateOf(0f)}
    var y by remember{mutableFloatStateOf(0f)}
    var message by remember{mutableStateOf("")}
    var jump by remember{mutableStateOf("")}
    var printed by remember{mutableStateOf(false)}
    var picker by remember{mutableStateOf(false)}
    var node by remember{mutableStateOf<String?>(null)}
    var end by remember{mutableStateOf("")}
    var mappingBusy by remember{mutableStateOf(false)}
    var refresh by remember{mutableIntStateOf(0)}
    var chapterEdit by remember { mutableStateOf<TextbookChapterEntity?>(null) }
    var chapterDialog by remember { mutableStateOf(false) }
    var chapterDelete by remember { mutableStateOf<TextbookChapterEntity?>(null) }
    LaunchedEffect(book.id,refresh){
        try { chapters=repo.chapters(book.id).sortedBy { it.startIndex ?: Int.MAX_VALUE }; if(editable)links=repo.mappings(book.id) }
        catch(e:CancellationException){throw e}catch(_:Exception){message="目录读取失败"}
    }
    LaunchedEffect(book.id,page){
        bitmap=null;scale=1f;x=0f;y=0f;message=""
        if(repo.present(book))try{bitmap=repo.render(book.id,page);repo.rememberPage(book.id,page)}
        catch(e:CancellationException){throw e}catch(e:Exception){message=e.message?:"教材无法阅读"}
        else message=""
    }
    BackHandler{if(!mappingBusy)onClose()}
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
        TextButton(onClick=onClose,enabled=!mappingBusy){Text("‹ 返回")}
        Text(book.title,style=MaterialTheme.typography.titleLarge)
        if(!hasPdf) SectionCard(title="尚未导入教材PDF") {
            Text("目录和映射已预置，可以直接查看。导入对应版本的PDF后才能阅读正文。",modifier=Modifier.testTag("textbook_no_pdf"))
            if(editable && onImport!=null) Button(onClick=onImport,enabled=!mappingBusy,modifier=Modifier.testTag("textbook_reader_import")){Text("导入教材PDF")}
            else Text("请家长在我的教材中导入对应文件。")
        }
        if(hasPdf) {
        Text("PDF 第 ${page+1} / ${book.pageCount} 页"+(book.firstBodyIndex?.let{if(page>=it)" · 印刷 P${page-it+1}" else ""}?:""))
        Row{
            TextButton(enabled=page>0,onClick={page--}){Text("上一页")}
            TextButton(enabled=page+1<book.pageCount,onClick={page++}){Text("下一页")}
            TextButton(onClick={scale=1f;x=0f;y=0f}){Text("还原缩放")}
        }
        Row{
            OutlinedTextField(jump,{jump=it},label={Text(if(printed)"印刷页" else "PDF页")},singleLine=true,modifier=Modifier.weight(1f))
            TextButton(onClick={
                val p=jump.toIntOrNull()?.takeIf{it>0}?.let{if(printed)it-1+(book.firstBodyIndex?:0) else it-1}
                if(p!=null&&p in 0 until book.pageCount)page=p else message="页码超出范围"
            }){Text("跳转")}
        }
        if(book.firstBodyIndex!=null)Row{Checkbox(printed,{printed=it});Text("使用印刷页码")}
        bitmap?.let{b->
            // Claim image gestures before the surrounding vertical scroll sees them.
            // Controls and the directory remain scrollable outside the page viewport.
            Box(Modifier.fillMaxWidth().heightIn(max=620.dp).clipToBounds().pointerInput(book.id,page){
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed=false,pass=PointerEventPass.Initial)
                    do {
                        val event=awaitPointerEvent(PointerEventPass.Initial)
                        val pan=event.calculatePan()
                        val zoom=event.calculateZoom()
                        if(pan.x!=0f||pan.y!=0f||zoom!=1f){
                            scale=(scale*zoom).coerceIn(1f,4f)
                            x=(x+pan.x).coerceIn(-size.width*scale/2f,size.width*scale/2f)
                            y=(y+pan.y).coerceIn(-size.height*scale/2f,size.height*scale/2f)
                            event.changes.forEach{if(it.position!=it.previousPosition)it.consume()}
                        }
                    }while(event.changes.any{it.pressed})
                }
            }.testTag("textbook_page_viewport")){
                Image(b.asImageBitmap(),"教材第${page+1}页",Modifier.fillMaxWidth().graphicsLayer{scaleX=scale;scaleY=scale;translationX=x;translationY=y})
            }
        }
        }
        if(message.isNotBlank())Text(message)
        SectionCard(title="目录"){
            if(chapters.isEmpty())Text("此版本暂无已确认目录，可按PDF页码阅读。")
            chapters.forEach{c->
                Row {
                    TextButton(enabled=hasPdf&&c.startIndex!=null,onClick={c.startIndex?.let{page=it}},modifier=Modifier.weight(1f)){Text(c.title+" · "+(c.printedStart?.let{"P$it"}?:c.startIndex?.let{"PDF ${it+1}"}?:"待核对"))}
                    if(editable&&hasPdf){
                        TextButton(enabled=!mappingBusy,onClick={chapterEdit=c;chapterDialog=true}){Text("编辑")}
                        TextButton(enabled=!mappingBusy,onClick={chapterDelete=c}){Text("移除")}
                    }
                }
            }
            if(editable&&hasPdf)OutlinedButton(enabled=!mappingBusy,onClick={chapterEdit=null;chapterDialog=true}){Text("新增目录")}

        }
        if(editable && book.seedRevision==0 && repo.present(book)) CatalogPanel(container,book,page){refresh++}
        if(editable)SectionCard(title="知识点页码关联"){
            if(hasPdf){
            Text("选择标准知识点，关联当前PDF页或连续页范围。不会修改错题知识点ID。")
            Button(onClick={picker=true},enabled=!mappingBusy){Text(node?.let{container.knowledgeTree.path(it).lastOrNull()?.name}?:"选择知识点")}
            OutlinedTextField(end,{end=it},label={Text("结束PDF页（空=当前页）")},singleLine=true)
            Button(enabled=node!=null&&!mappingBusy,onClick={
                mappingBusy=true;scope.launch{try{
                    repo.addMapping(book.id,checkNotNull(node),page,if(end.isBlank())page else (end.toIntOrNull()?:error("页码无效"))-1)
                    refresh++;message="关联已保存"
                }catch(e:CancellationException){throw e}catch(e:Exception){message=e.message?:"关联失败"}finally{mappingBusy=false}}
            }){Text("确认页码映射")}
            } else Text("已确认映射可查看；导入相同版本PDF后才能编辑页码。")
            links.forEach{l->
                val name=container.knowledgeTree.path(l.nodeId).lastOrNull()?.name?:l.nodeId
                Row{TextButton(enabled=hasPdf,onClick={page=l.startIndex},modifier=Modifier.weight(1f)){Text("$name · PDF ${l.startIndex+1}–${l.endIndex+1}")}
                    if(hasPdf) TextButton(enabled=!mappingBusy,onClick={scope.launch{try{repo.removeMapping(book.id,l.id);refresh++}catch(e:CancellationException){throw e}catch(_:Exception){message="删除关联失败"}}}){Text("移除")}}
            }
        }
    }
    if(chapterDialog){
        val old=chapterEdit
        var title by remember(old){mutableStateOf(old?.title.orEmpty())}
        var type by remember(old){mutableStateOf(old?.type?:"unit")}
        var startPage by remember(old){mutableStateOf(((old?.startIndex?:page)+1).toString())}
        var endPage by remember(old){mutableStateOf(((old?.endIndex?:page)+1).toString())}
        var chapterError by remember(old){mutableStateOf("")}
        AlertDialog(onDismissRequest={if(!mappingBusy)chapterDialog=false},title={Text("家长确认目录")},text={
            Column(Modifier.heightIn(max=420.dp).verticalScroll(rememberScrollState())){
                Text("输入实际PDF页码（从1开始），不会自动改写已确认的知识点映射。")
                OutlinedTextField(title,{title=it},label={Text("章节名称")},singleLine=true)
                listOf("unit" to "单元","activity" to "活动","review" to "复习").forEach{(v,label)->FilterChip(type==v,{type=v},{Text(label)})}
                OutlinedTextField(startPage,{startPage=it},label={Text("起始PDF页")},singleLine=true)
                OutlinedTextField(endPage,{endPage=it},label={Text("结束PDF页")},singleLine=true)
                if(chapterError.isNotBlank())Text(chapterError,color=MaterialTheme.colorScheme.error)
            }
        },confirmButton={TextButton(enabled=!mappingBusy&&title.isNotBlank(),onClick={
            mappingBusy=true;scope.launch{try{
                repo.saveChapter(book.id,old?.id,title,type,(startPage.toIntOrNull()?:error("起始页无效"))-1,(endPage.toIntOrNull()?:error("结束页无效"))-1)
                chapterDialog=false;refresh++
            }catch(e:CancellationException){throw e}catch(e:Exception){chapterError=e.message?:"保存失败"}finally{mappingBusy=false}}
        }){Text("保存")}},dismissButton={TextButton(enabled=!mappingBusy,onClick={chapterDialog=false}){Text("取消")}})
    }
    chapterDelete?.let{c->AlertDialog(onDismissRequest={chapterDelete=null},title={Text("移除目录？")},text={Text("仅移除此目录，保留已确认知识点实际PDF页码。")},confirmButton={TextButton(onClick={
        chapterDelete=null;scope.launch{try{repo.removeChapter(book.id,c.id);refresh++}catch(e:CancellationException){throw e}catch(_:Exception){message="移除失败"}}
    }){Text("确认")}},dismissButton={TextButton(onClick={chapterDelete=null}){Text("取消")}})}
    if(picker)KnowledgePickerDialog(container.knowledgeTree,node,{node=it;picker=false},{picker=false})
}

@Composable
fun TextbookReview(container:AppContainer,childId:String,term:Int,nodeId:String?,editable:Boolean){
    var links by remember{mutableStateOf(emptyList<TextbookLink>())}
    var opened by remember{mutableStateOf<TextbookLink?>(null)}
    LaunchedEffect(childId,term,nodeId){
        try{container.textbooks.seedKnown();links=nodeId?.let{container.textbooks.links(childId,term,it)}.orEmpty()}
        catch(e:CancellationException){throw e}catch(_:Exception){links=emptyList()}
    }
    SectionCard(title="教材回顾"){
        if(links.isEmpty())Text("当前教材暂无已确认的知识点页码关联。")
        links.forEach{l->
            TextButton(onClick={opened=l}){Text(l.book.title+" · "+l.chapter.orEmpty()+" · "+
                (l.mapping.printedStart?.let{"P$it–${l.mapping.printedEnd}"}?:"PDF ${l.mapping.startIndex+1}–${l.mapping.endIndex+1}"))}
        }
    }
    opened?.let{l->
        // Dialog owns its navigation and never exposes the parent book editor to a student.
        androidx.compose.ui.window.Dialog(onDismissRequest={opened=null},properties=androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth=false)){
            Surface(Modifier.fillMaxSize()){TextbookReader(container,l.book,l.mapping.startIndex,editable){opened=null}}
        }
    }
}
