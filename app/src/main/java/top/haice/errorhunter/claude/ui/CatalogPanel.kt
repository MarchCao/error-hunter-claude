package top.haice.errorhunter.claude.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import java.io.ByteArrayOutputStream
import java.util.UUID
import top.haice.errorhunter.claude.AppContainer
import top.haice.errorhunter.claude.data.CatalogResult
import top.haice.errorhunter.claude.data.CatalogSuggestion
import top.haice.errorhunter.claude.data.local.TextbookEntity

@Composable
fun CatalogPanel(container:AppContainer,book:TextbookEntity,page:Int,onSaved:()->Unit){
    val scope=rememberCoroutineScope()
    var pages by remember(book.id){mutableStateOf<Map<Int,ByteArray>>(emptyMap())}
    var result by remember(book.id){mutableStateOf<CatalogResult?>(null)}
    var busy by remember{mutableStateOf(false)}
    var confirm by remember{mutableStateOf(false)}
    var message by remember{mutableStateOf("")}
    var chosen by remember{mutableStateOf<CatalogSuggestion?>(null)}
    var batch by remember{mutableStateOf(false)}
    fun run(block:suspend ()->Unit){
        if(busy)return
        busy=true
        scope.launch{try{block()}catch(e:CancellationException){throw e}catch(e:Exception){message=e.message?:"目录操作失败"}finally{busy=false}}
    }
    SectionCard(title="千问辅助目录（可选）"){
        Text("仅选择目录页，最多两页。识别结果不自动入库；已知种子教材无需调用。")
        OutlinedButton(enabled=!busy&&pages.size<2&&page !in pages,onClick={run{
            val bmp=container.textbooks.render(book.id,page)
            val bytes=withContext(Dispatchers.Default){try{
                ByteArrayOutputStream().use{out->check(bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG,88,out));out.toByteArray()}
            }finally{bmp.recycle()}}
            require(bytes.size<=5*1024*1024)
            pages=pages+(page to bytes)
        }}){Text("选择当前PDF第${page+1}页")}
        pages.toSortedMap().forEach{(i,bytes)->
            val preview=remember(bytes){BitmapFactory.decodeByteArray(bytes,0,bytes.size)}
            Text("待发送PDF第${i+1}页")
            preview?.let{Image(it.asImageBitmap(),"待发送目录第${i+1}页",Modifier.fillMaxWidth().heightIn(max=320.dp))}
            TextButton(enabled=!busy,onClick={pages=pages-i}){Text("移除")}
        }
        Button(enabled=!busy&&pages.isNotEmpty(),onClick={confirm=true}){Text("核对后发送")}
        if(busy)CircularProgressIndicator()
        result?.let{r->
            Text("以下为AI待核对建议，不是正式目录。印刷页不能直接当作PDF页。")
            fun flatten(entries:List<CatalogSuggestion>,depth:Int):List<Pair<Int,CatalogSuggestion>> =
                entries.flatMap{listOf(depth to it)+flatten(it.sections,depth+1)}
            flatten(r.chapters,0).forEach{(depth,c)->
                val local=container.knowledgeTree.leaves().filter{it.name.trim()==c.name.trim()}.map{it.id}
                Text("  ".repeat(depth)+c.name+" · "+(c.printedPage?.let{"印刷P$it"}?:"页码待核对"))
                val ids=(local+c.nodes).distinct()
                if(ids.isNotEmpty())Text("知识点建议："+ids.joinToString("、"){container.knowledgeTree.node(it)?.name?:it})
                if(depth==0)TextButton(enabled=!busy,onClick={chosen=c}){Text("核对并录入章节")}
            }
            r.unknown.forEach{Text("未识别：$it")}
            OutlinedButton(enabled=!busy&&r.chapters.isNotEmpty()&&r.unknown.isEmpty()&&r.chapters.all{it.printedPage!=null},
                onClick={batch=true}){Text("批量生成目录及知识点关联")}
        }
        if(message.isNotBlank())Text(message)
    }
    if(confirm){
        var agree by remember{mutableStateOf(false)}
        AlertDialog(onDismissRequest={confirm=false},title={Text("确认发送选中目录页？")},text={
            Column{
                Text("仅发送上方预览的JPEG副本，不上传整本教材。使用与错题分析相同的预算。")
                Row{Checkbox(agree,{agree=it});Text("我有权发送这些页面，已核对无个人信息并同意本次费用。")}
            }
        },confirmButton={TextButton(enabled=agree&&!busy,onClick={
            confirm=false
            val selected=pages.toMap()
            run{
                val settings=container.proxySettings.load()?:error("请先配置真实AI代理")
                result=container.analysisClient.catalog(settings,UUID.randomUUID().toString(),container.knowledgeTree,book,selected)
                message="识别完成，尚未写入正式目录"
            }
        }){Text("确认发送")}},dismissButton={TextButton(onClick={confirm=false}){Text("取消")}})
    }
    if(batch){
        var first by remember{mutableStateOf("")}
        var last by remember{mutableStateOf("")}
        AlertDialog(onDismissRequest={if(!busy)batch=false},title={Text("一次校准并批量保存")},text={
            Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
                Text("请核对印刷第1页对应的实际PDF页，以及正文最后一页。系统将自动计算所有章节范围；知识点仅关联到对应章节，未验证知识点不会自动关联。已有目录或映射不会被覆盖。")
                OutlinedTextField(first,{first=it},label={Text("印刷第1页对应PDF页")},singleLine=true)
                OutlinedTextField(last,{last=it},label={Text("正文最后PDF页")},singleLine=true)
                if(message.isNotBlank())Text(message)
            }
        },confirmButton={TextButton(enabled=!busy&&first.toIntOrNull()!=null&&last.toIntOrNull()!=null,onClick={run{
            val counts=container.textbooks.acceptCatalog(book.id,checkNotNull(result),checkNotNull(first.toIntOrNull())-1,checkNotNull(last.toIntOrNull())-1)
            batch=false;result=null;onSaved()
            message="已批量保存 ${counts.first} 个章节、${counts.second} 个章节级知识点关联。未匹配知识点仍待补充。"
        }}){Text("确认全部保存")}},dismissButton={TextButton(enabled=!busy,onClick={batch=false}){Text("取消")}})
    }
    chosen?.let{c->
        var title by remember(c){mutableStateOf(c.name)}
        var start by remember(c){mutableStateOf("")}
        var end by remember(c){mutableStateOf("")}
        var type by remember(c){mutableStateOf("unit")}
        AlertDialog(onDismissRequest={if(!busy)chosen=null},title={Text("核对实际PDF页范围")},text={
            Column{
                OutlinedTextField(title,{title=it},label={Text("章节名称")})
                Text("AI印刷页：${c.printedPage?:"未知"}。请实际翻页确认，不自动换算。")
                OutlinedTextField(start,{start=it},label={Text("实际起始PDF页")})
                OutlinedTextField(end,{end=it},label={Text("实际结束PDF页")})
                listOf("unit" to "单元","activity" to "活动","review" to "复习").forEach{(v,label)->FilterChip(type==v,{type=v},{Text(label)})}
                if(message.isNotBlank())Text(message)
            }
        },confirmButton={TextButton(enabled=!busy&&start.toIntOrNull()!=null&&end.toIntOrNull()!=null,onClick={run{
            container.textbooks.saveChapter(book.id,null,title,type,checkNotNull(start.toIntOrNull())-1,checkNotNull(end.toIntOrNull())-1)
            chosen=null;onSaved();message="已确认目录；知识点建议仍需单独核对关联"
        }}){Text("确认保存")}},dismissButton={TextButton(enabled=!busy,onClick={chosen=null}){Text("取消")}})
    }
}
