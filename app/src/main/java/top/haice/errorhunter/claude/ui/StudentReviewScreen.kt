package top.haice.errorhunter.claude.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import top.haice.errorhunter.claude.AppContainer
import top.haice.errorhunter.claude.data.StudentPractice
import top.haice.errorhunter.claude.data.StudentQueue
import top.haice.errorhunter.claude.data.local.ChildEntity
import top.haice.errorhunter.claude.domain.*

@Composable
fun StudentReviewScreen(container:AppContainer,child:ChildEntity,onParent:()->Unit) {
    val repo=container.practice
    val scope=rememberCoroutineScope()
    val focus=LocalFocusManager.current
    var kind by remember {mutableStateOf(PracticeKind.SCHEDULED)}
    var queue by remember {mutableStateOf<StudentQueue?>(null)}
    var active by remember {mutableStateOf<StudentPractice?>(null)}
    var input by remember {mutableStateOf("")}
    var busy by remember {mutableStateOf(false)}
    var message by remember {mutableStateOf("")}
    var refresh by remember {mutableIntStateOf(0)}
    var reviewedNode by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(kind,refresh) {
        try {queue=repo.queue(child.id,kind)}
        catch(e:CancellationException){throw e}
        catch(_:Exception){message="读取练习失败，请让家长检查"}
    }
    fun run(block:suspend ()->Unit) {
        if(busy)return
        busy=true
        scope.launch {
            try{block()}
            catch(e:CancellationException){throw e}
            catch(e:Exception){message=e.message ?: "操作失败"}
            finally{busy=false}
        }
    }
    Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement=Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
            Text("我的练习",style=MaterialTheme.typography.headlineSmall)
            TextButton(onClick=onParent,enabled=!busy,modifier=Modifier.testTag("student_parent")){Text("家长模式")}
        }
        val current=active
        if(current==null) {
            listOf(PracticeKind.SCHEDULED to "今日到期",PracticeKind.IMMEDIATE to "当天订正",PracticeKind.FREE to "自由练习").forEach{(k,label)->
                FilterChip(selected=kind==k,onClick={kind=k;queue=null;message="";reviewedNode=null},label={Text(label)})
            }
            val list=queue
            if(list==null)Text("读取练习…")
            else {
                if(kind==PracticeKind.SCHEDULED) {
                    Text("到期 ${list.due} 道 · 今日还可做 ${list.remaining} 道")
                    if(list.overQuota>0)Text("超出今日配额 ${list.overQuota} 道，留待以后完成")
                    if(list.items.isEmpty())Text(list.nextDate?.let{"下次复习 $it"} ?: "今天没有需要做的题")
                } else Text("此练习只记录结果，不推进延迟复测阶段。")
                list.items.forEach{q->
                    OutlinedButton(enabled=!busy,onClick={run{active=repo.start(child.id,q.id,kind);input=active?.responseText.orEmpty();message="";reviewedNode=null}},
                        modifier=Modifier.fillMaxWidth().testTag("student_question")) { Text("第 ${q.number} 题  "+q.stem.take(80)) }
                }
                if(kind!=PracticeKind.SCHEDULED&&list.items.isEmpty())Text("暂无题目")
            }
        } else {
            TextButton(enabled=!busy,onClick={active=null;refresh++;message=""}){Text("返回列表（保留提示和作答状态）")}
            Text("第 ${current.item.number} 题",style=MaterialTheme.typography.titleLarge)
            Text(current.item.stem,modifier=Modifier.testTag("student_stem"))
            current.item.cleanImagePath?.let{CleanImagePreview(container.cleanImages,it)}
            if(!current.submitted) {
                OutlinedTextField(input,{input=it},label={Text("写下你的答案或计算过程")},minLines=3,
                    enabled=!busy,modifier=Modifier.fillMaxWidth().testTag("student_response"))
                if(current.hintUsed)Text("提示：先读清题意，找已知量与要求，检查单位，再列式。")
                TextButton(enabled=!busy&&!current.hintUsed,onClick={run{active=repo.hint(child.id,current.id)}}){Text("看提示")}
                Button(enabled=!busy&&input.isNotBlank(),onClick={
                    focus.clearFocus()
                    run{active=repo.submit(child.id,current.id,input)}
                },
                    modifier=Modifier.fillMaxWidth().testTag("student_submit")){Text("提交作答")}
                TextButton(enabled=!busy,onClick={run{
                    repo.finish(child.id,current.id,ReviewResult.DONT_KNOW);reviewedNode=repo.completedTextbookNode(child.id,current.id);active=null;refresh++;message="已记录不会做，请家长讲解"
                }}){Text("不会做")}
                TextButton(enabled=!busy,onClick={run{active=repo.reveal(child.id,current.id)}}){Text("直接看答案（不能算独立做对）")}
            } else {
                Text("你的作答：${current.responseText.orEmpty()}")
                Text("参考答案：${current.answer.orEmpty()}",modifier=Modifier.testTag("student_answer"))
                val options=if(current.answerRevealed) listOf(ReviewResult.WRONG to "看过答案，记为做错",ReviewResult.DONT_KNOW to "不会做")
                    else if(current.hintUsed) listOf(ReviewResult.HINT_CORRECT to "提示后做对",ReviewResult.WRONG to "做错了",ReviewResult.DONT_KNOW to "不会做")
                    else listOf(ReviewResult.INDEPENDENT_CORRECT to "独立做对",ReviewResult.WRONG to "做错了",ReviewResult.DONT_KNOW to "不会做")
                options.forEach{(r,label)->
                    Button(enabled=!busy,onClick={run{
                        val outcome=repo.finish(child.id,current.id,r)
                        message=if(outcome.stateChanged) "已记录，下次复习：${outcome.newState.nextReviewDate ?: "已掌握"}"
                            else "已记录本次练习，不推进正式复测"+if(outcome.suggestRestartCycle)"；请家长判断是否重启周期" else ""
                        reviewedNode=repo.completedTextbookNode(child.id,current.id)
                        active=null;refresh++
                    }},modifier=Modifier.fillMaxWidth().testTag("student_result_${r.name}")){Text(label)}
                }
            }
        }
        if(message.isNotBlank()) Text(message,modifier=Modifier.testTag("student_message"))
        if(active==null) reviewedNode?.let { node ->
            Text("本题结果已登记，现在可以回顾教材，不改变本次复测结果。")
            TextbookReview(container,child.id,child.term,node,false)
        }
    }
}
