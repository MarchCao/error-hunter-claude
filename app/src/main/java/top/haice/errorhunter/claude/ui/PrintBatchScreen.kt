package top.haice.errorhunter.claude.ui

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.print.PrintAttributes
import android.print.PrintManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import top.haice.errorhunter.claude.AppContainer
import top.haice.errorhunter.claude.data.*
import top.haice.errorhunter.claude.data.local.ChildEntity
import top.haice.errorhunter.claude.domain.*
import java.time.DayOfWeek
import java.time.temporal.TemporalAdjusters

private val paperOptions=listOf(ReviewResult.INDEPENDENT_CORRECT to "独立对",ReviewResult.HINT_CORRECT to "提示对",
    ReviewResult.WRONG to "错",ReviewResult.DONT_KNOW to "不会",ReviewResult.NOT_DONE to "未做")

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PrintBatchScreen(container:AppContainer,child:ChildEntity,onBack:()->Unit) {
    val repo=container.printBatches
    val scope=rememberCoroutineScope()
    val context=LocalContext.current
    val writer=remember(container){StudentPdfWriter(container.contextForPdf,container.cleanImages)}
    var candidates by remember{mutableStateOf(emptyList<PrintCandidate>())}
    var batches by remember{mutableStateOf(emptyList<PrintBatchView>())}
    var batch by remember{mutableStateOf<PrintBatchView?>(null)}
    var selected by remember{mutableStateOf(emptySet<String>())}
    var results by remember{mutableStateOf(emptyMap<String,ReviewResult>())}
    var node by remember{mutableStateOf<String?>(null)}
    var filter by remember{mutableStateOf("手选")}
    var practiceKind by remember{mutableStateOf(PracticeKind.SCHEDULED)}
    var picker by remember{mutableStateOf(false)}
    var parent by remember{mutableStateOf(false)}
    var pdf by remember{mutableStateOf<StudentPdf?>(null)}
    var bitmap by remember{mutableStateOf<Bitmap?>(null)}
    var page by remember{mutableIntStateOf(0)}
    var busy by remember{mutableStateOf(false)}
    var message by remember{mutableStateOf("")}
    var shareWarning by remember{mutableStateOf(false)}
    fun run(block:suspend ()->Unit) {
        if(busy)return
        busy=true
        scope.launch{
            try{block()}
            catch(e:CancellationException){throw e}
            catch(e:Exception){message=e.message?:"操作失败"}
            finally{busy=false}
        }
    }
    LaunchedEffect(Unit){
        try{candidates=repo.candidates(child.id);batches=repo.batches(child.id)}
        catch(e:CancellationException){throw e}
        catch(_:Exception){message="批次读取失败"}
    }
    LaunchedEffect(pdf,page){
        bitmap=null
        pdf?.let{
            try{bitmap=writer.preview(it,page)}
            catch(e:CancellationException){throw e}
            catch(_:Exception){message="预览失败"}
        }
    }
    val saver=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")){uri->
        val output=pdf
        if(uri!=null&&output!=null)run{writer.save(output,uri);message="PDF已保存"}
    }
    BackHandler(enabled=busy){}
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
        TextButton(enabled=!busy,onClick={
            if(batch!=null){batch=null;pdf=null;results=emptyMap();run{batches=repo.batches(child.id)}}
            else onBack()
        }){Text("‹ 返回")}
        Text("双版打印与纸面批改",style=MaterialTheme.typography.titleLarge)
        val current=batch
        if(current==null){
            SectionCard(title="新建批次"){
                Text("学生与家长版共用题号、批次号和不可变快照；默认隐藏知识点标题。")
                FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    TextButton(enabled=!busy,onClick={
                        filter="本周到期";val sunday=container.clock.today().with(TemporalAdjusters.nextOrSame(DayOfWeek.SUNDAY))
                        selected=candidates.filter{!it.mastered&&it.nextDate?.let{d->!d.isAfter(sunday)}==true}.take(50).map{it.id}.toSet()
                    }){Text("本周到期")}
                    TextButton(enabled=!busy,onClick={filter="未掌握";selected=candidates.filter{!it.mastered}.take(50).map{it.id}.toSet()}){Text("未掌握")}
                    listOf(3,6).forEach{count->
                        TextButton(enabled=!busy,onClick={
                            val today=container.clock.today()
                            filter="到期精选${count}题";practiceKind=PracticeKind.SCHEDULED
                            val due=candidates.filter{!it.mastered&&it.nextDate?.let{d->!d.isAfter(today)}==true}
                                .sortedWith(compareBy({it.nextDate},{it.number}))
                            val seen=mutableSetOf<String>()
                            val diverse=due.filter{it.nodeId?.let{n->seen.add(n)}==true}
                            selected=(diverse+due.filter{it !in diverse}).take(count).map{it.id}.toSet()
                        },modifier=Modifier.testTag("batch_quick_$count")){Text("到期精选${count}题")}
                    }
                    TextButton(enabled=!busy,onClick={picker=true}){Text("按知识点")}
                    TextButton(enabled=!busy,onClick={selected=emptySet();filter="手选"}){Text("清空")}
                }
                Text("纸面练习类型（批次创建后固定）")
                FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    listOf(PracticeKind.SCHEDULED to "正式复测",PracticeKind.IMMEDIATE to "当天订正",PracticeKind.FREE to "自由练习").forEach{(k,label)->
                        FilterChip(selected=practiceKind==k,enabled=!busy,onClick={practiceKind=k},label={Text(label)})
                    }
                }
                Text("筛选：$filter · 已选 ${selected.size} / 50")
                candidates.forEach{q->
                    Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
                        Checkbox(q.id in selected,{checked->selected=if(checked)selected+q.id else selected-q.id;filter="手选"},
                            enabled=!busy&&(selected.size<50||q.id in selected))
                        Text("第 ${q.number} 题 · "+q.stem.take(100))
                    }
                }
                Button(enabled=!busy&&selected.isNotEmpty(),onClick={run{
                    batch=repo.create(child.id,selected,container.knowledgeTree.leafOrder(),filter,practiceKind)
                    results=emptyMap();pdf=null;message="批次快照已创建";batches=repo.batches(child.id)
                }},modifier=Modifier.fillMaxWidth().testTag("batch_create")){Text("创建同编号双版批次")}
            }
            SectionCard(title="历史批次"){
                if(batches.isEmpty())Text("暂无批次")
                batches.forEach{b->
                    OutlinedButton(enabled=!busy,onClick={batch=b;results=emptyMap();pdf=null;message=""},modifier=Modifier.fillMaxWidth()){
                        Text("${b.number} · ${b.items.size}题 · 已登记${b.items.count{it.result!=null}}题")
                    }
                }
            }
        }else{
            Text("批次 ${current.number} · ${current.items.size} 道",modifier=Modifier.testTag("batch_number"))
            Text(when(current.kind){PracticeKind.SCHEDULED->"正式复测（仅到期且版本一致时晋级）";PracticeKind.IMMEDIATE->"当天订正（仅记录历史）";else->"自由练习（仅记录历史）"})
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                listOf(false,true).forEach{isParent->
                    Button(enabled=!busy,onClick={run{
                        parent=isParent;pdf=null;page=0
                        val storedPath=if(isParent)current.parentPath else current.studentPath
                        val existing=if(storedPath!=null)container.batchPdfs.load(current.id,isParent) else null
                        val generated=existing ?: if(isParent)container.batchPdfs.parent(current.id,current.number,repo.parent(child.id,current.id))
                            else container.batchPdfs.student(current.id,current.number,repo.student(child.id,current.id))
                        repo.savePdfPath(child.id,current.id,isParent,"print-batches/${current.id}/"+(if(isParent)"parent.pdf" else "student.pdf"))
                        pdf=generated;batch=repo.get(child.id,current.id)
                    }}){Text(if(isParent)"家长版" else "学生版")}
                }
            }
            val output=pdf
            if(output!=null){
                Text((if(parent)"家长批改卷（含答案）" else "学生练习卷")+" · A4 · ${output.pages}页")
                bitmap?.let{Image(it.asImageBitmap(),contentDescription="打印预览第${page+1}页",modifier=Modifier.fillMaxWidth())}
                Row{
                    TextButton(enabled=page>0&&!busy,onClick={page--}){Text("上一页")}
                    Text("${page+1}/${output.pages}")
                    TextButton(enabled=page+1<output.pages&&!busy,onClick={page++}){Text("下一页")}
                }
                Row(horizontalArrangement=Arrangement.spacedBy(4.dp)){
                    TextButton(enabled=!busy,onClick={saver.launch(current.number+if(parent)"-家长.pdf" else "-学生.pdf")}){Text("保存PDF")}
                    TextButton(enabled=!busy,onClick={shareWarning=true}){Text("分享")}
                    TextButton(enabled=!busy,onClick={
                        try{
                            val manager=context.getSystemService(Context.PRINT_SERVICE) as PrintManager
                            manager.print(current.number,BatchPrintAdapter(context,output),PrintAttributes.Builder()
                                .setMediaSize(PrintAttributes.MediaSize.ISO_A4).setColorMode(PrintAttributes.COLOR_MODE_MONOCHROME).build())
                            message="已发起系统打印，是否出纸由打印服务确认"
                        }catch(_:Exception){message="系统打印不可用，请保存PDF"}
                    }){Text("系统打印")}
                }
            }
            SectionCard(title="纸面批改"){
                Text("只有正式复测类型、实际到期且状态版本一致的题会晋级；提前完成、自由练习、当天订正、旧批次仅记历史。纸面不占APP每日配额。")
                current.items.forEach{item->
                    Text("第 ${item.number} 题："+item.stem.take(100))
                    if(item.result!=null)Text("已登记："+(paperOptions.firstOrNull{it.first.name==item.result}?.second?:"已记录"))
                    else FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                        paperOptions.forEach{(r,label)->FilterChip(selected=(results[item.id]?:ReviewResult.NOT_DONE)==r,
                            enabled=!busy,onClick={results=results+(item.id to r)},label={Text(label)})}
                    }
                }
                Button(enabled=!busy&&results.any{it.value!=ReviewResult.NOT_DONE},onClick={run{
                    val dispositions=repo.record(child.id,current.id,results)
                    message="登记完成：推进 ${dispositions.count{it==Disposition.APPLIED}}，仅历史 ${dispositions.count{it.name.startsWith("HISTORY_ONLY")}}，重复忽略 ${dispositions.count{it==Disposition.DUPLICATE_IGNORED}}"
                    batch=repo.get(child.id,current.id);results=emptyMap()
                }},modifier=Modifier.fillMaxWidth().testTag("batch_record")){Text("批量保存结果")}
            }
        }
        if(busy)CircularProgressIndicator()
        if(message.isNotBlank())Text(message)
    }
    if(picker)KnowledgePickerDialog(container.knowledgeTree,node,onSelect={id->
        node=id;picker=false;filter="知识点"
        val leaves=container.knowledgeTree.descendantLeafIds(id).toSet()
        selected=candidates.filter{it.nodeId in leaves}.take(50).map{it.id}.toSet()
    },onDismiss={picker=false})
    if(shareWarning)AlertDialog(onDismissRequest={shareWarning=false},title={Text("确认分享PDF？")},text={
        Text(if(parent)"家长版含正确答案、错点及作答相关信息。请确认接收人，不要交给孩子。外部文件无法自动撤回。" else "学生版包含题目内容。请确认接收人。")
    },confirmButton={TextButton(onClick={
        shareWarning=false
        try{
            val f=checkNotNull(pdf).file
            val uri=FileProvider.getUriForFile(context,context.packageName+".batch",f)
            val send=Intent(Intent.ACTION_SEND).setType("application/pdf").putExtra(Intent.EXTRA_STREAM,uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            send.clipData=android.content.ClipData.newRawUri("PDF",uri)
            context.startActivity(Intent.createChooser(send,"分享练习卷"))
        }catch(_:Exception){message="分享失败，可先保存PDF"}
    }){Text("确认分享")}},dismissButton={TextButton(onClick={shareWarning=false}){Text("取消")}})
}
