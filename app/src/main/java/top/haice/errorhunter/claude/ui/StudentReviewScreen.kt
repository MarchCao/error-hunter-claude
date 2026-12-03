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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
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
    var continuous by remember { mutableStateOf(false) }
    var completed by remember { mutableIntStateOf(0) }
    var sessionTotal by remember { mutableIntStateOf(0) }
    var variant by remember { mutableStateOf<CalculationVariant?>(null) }
    var variantOpen by remember { mutableStateOf(false) }
    var variantInput by remember { mutableStateOf("") }
    var variantChecked by remember { mutableStateOf(false) }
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
    suspend fun begin(id:String) {
        active=repo.start(child.id,id,kind);input=active?.responseText.orEmpty();message="";reviewedNode=null
        variant=null;variantOpen=false;variantInput="";variantChecked=false
    }
    suspend fun finishCurrent(current:StudentPractice,result:ReviewResult) {
        val outcome=repo.finish(child.id,current.id,result)
        message=if(outcome.stateChanged) "已记录，下次复习：${outcome.newState.nextReviewDate ?: "本题已掌握"}"
            else "已记录本次练习，不推进正式复测"+if(outcome.suggestRestartCycle)"；请家长判断是否重启周期" else ""
        if(result==ReviewResult.DONT_KNOW) message="已记录不会做，请家长讲解。"+message
        reviewedNode=repo.completedTextbookNode(child.id,current.id)
        variant=if(current.numericInput && result==ReviewResult.WRONG && !current.answerRevealed)
            PracticeFeedback.variant(current.item.stem,current.answer) else null
        variantOpen=false;variantInput="";variantChecked=false
        active=null
        if(continuous) completed++
        queue=null;refresh++
    }
    Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement=Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
            Text("数学练习",style=MaterialTheme.typography.headlineSmall)
            TextButton(onClick=onParent,enabled=!busy,modifier=Modifier.testTag("student_parent")){Text("家长模式")}
        }
        val current=active
        if(current==null) {
            variant?.let { v ->
                SectionCard(title="可选巩固：换一个数字试试") {
                    Text("不影响已经记录的复测结果，可直接跳过。")
                    if(!variantOpen) {
                        TextButton(onClick={variantOpen=true},modifier=Modifier.testTag("student_variant_open")){Text("试一道变式题")}
                    } else {
                        Text(v.stem,style=MaterialTheme.typography.titleLarge)
                        if(!variantChecked) {
                            OutlinedTextField(variantInput,{variantInput=it},label={Text("答案")},singleLine=true,
                                keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Decimal),
                                modifier=Modifier.fillMaxWidth().testTag("student_variant_answer"))
                            Button(enabled=PracticeFeedback.validNumericInput(variantInput),onClick={focus.clearFocus();variantChecked=true},
                                modifier=Modifier.testTag("student_variant_submit")){Text("核对")}
                        } else {
                            val correct=PracticeFeedback.grade(v.stem,v.answer,AnswerType.NUMERIC.name,false,variantInput)==AnswerCheck.CORRECT
                            Text(if(correct)"变式答对了！" else "参考答案：${v.answer}。再检查小数点位置。")
                        }
                        TextButton(onClick={variant=null;variantOpen=false;variantInput="";variantChecked=false}){Text("结束巩固")}
                    }
                }
            }
            if(!continuous) Row(horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                listOf(PracticeKind.SCHEDULED to "今日到期",PracticeKind.IMMEDIATE to "当天订正",PracticeKind.FREE to "自由练习").forEach{(k,label)->
                    FilterChip(selected=kind==k,enabled=!busy,onClick={if(kind!=k){kind=k;queue=null;message="";reviewedNode=null}},label={Text(label)})
                }
            }
            val list=queue
            if(list==null)Text("读取练习…")
            else {
                if(kind==PracticeKind.SCHEDULED) {
                    Text("到期 ${list.due} 道 · 今日还可做 ${list.remaining} 道")
                    if(list.overQuota>0)Text("超出今日配额 ${list.overQuota} 道，留待以后完成")
                    if(list.items.isEmpty())Text(if(list.remaining==0 && list.due>0) "今日复习额度已完成，剩余题稍后安排" else list.nextDate?.let{"下次复习 $it"} ?: "今天没有需要做的题")
                } else Text("此练习只记录结果，不推进延迟复测阶段。")
                if(kind==PracticeKind.SCHEDULED && list.items.isNotEmpty() && (!continuous || completed<sessionTotal)) {
                    Button(enabled=!busy,onClick={run{
                        val first=!continuous
                        begin(list.items.first().id)
                        if(first){sessionTotal=list.items.size;completed=0;continuous=true}
                    }},modifier=Modifier.fillMaxWidth().testTag("student_start_daily")) {
                        Text(if(continuous) "下一题" else "开始今日复习（${list.items.size}道）")
                    }
                }
                if(continuous && (list.items.isEmpty() || completed>=sessionTotal)) {
                    Text("本轮完成 $completed 道，休息一下吧！",style=MaterialTheme.typography.titleMedium)
                    TextButton(onClick={continuous=false;completed=0;sessionTotal=0}){Text("返回复习首页")}
                }
                if(!continuous) list.items.forEach{q->
                    OutlinedButton(enabled=!busy,onClick={run{begin(q.id)}},
                        modifier=Modifier.fillMaxWidth().testTag("student_question")) { Text("第 ${q.number} 题  "+q.stem.take(80)) }
                }
                if(kind!=PracticeKind.SCHEDULED&&list.items.isEmpty())Text("暂无题目")
            }
        } else {
            if(continuous) Text("今日复习 · ${completed+1}/$sessionTotal",style=MaterialTheme.typography.titleMedium)
            TextButton(enabled=!busy,onClick={active=null;continuous=false;refresh++;message=""}){Text("返回列表（保留提示和作答状态）")}
            Text("第 ${current.item.number} 题",style=MaterialTheme.typography.titleLarge)
            Text(current.item.stem,modifier=Modifier.testTag("student_stem"))
            current.item.cleanImagePath?.let{CleanImagePreview(container.cleanImages,it)}
            if(!current.submitted) {
                OutlinedTextField(input,{input=it},label={Text(if(current.numericInput)"输入计算结果" else "写下你的答案或计算过程")},
                    minLines=if(current.numericInput)1 else 3,singleLine=current.numericInput,
                    keyboardOptions=KeyboardOptions(keyboardType=if(current.numericInput) KeyboardType.Decimal else KeyboardType.Text),
                    enabled=!busy,modifier=Modifier.fillMaxWidth().testTag("student_response"))
                if(current.numericInput) Text("可以在纸上计算，只输入最终数字。",style=MaterialTheme.typography.bodySmall)
                current.hintText?.let { Text("提示：$it") }
                TextButton(enabled=!busy&&!current.hintUsed,onClick={run{active=repo.hint(child.id,current.id)}}){Text("看提示")}
                Button(enabled=!busy&&input.isNotBlank()&&(!current.numericInput||PracticeFeedback.validNumericInput(input)),onClick={
                    focus.clearFocus()
                    run{active=repo.submit(child.id,current.id,input)}
                },
                    modifier=Modifier.fillMaxWidth().testTag("student_submit")){Text("提交作答")}
                TextButton(enabled=!busy,onClick={run{
                    finishCurrent(current,ReviewResult.DONT_KNOW)
                }}){Text("不会做")}
                TextButton(enabled=!busy,onClick={run{active=repo.reveal(child.id,current.id)}}){Text("直接看答案（不能算独立做对）")}
            } else {
                Text("你的作答：${current.responseText.orEmpty()}")
                Text("参考答案：${current.answer.orEmpty()}",modifier=Modifier.testTag("student_answer"))
                if(current.answerCheck!=AnswerCheck.MANUAL && !current.answerRevealed) {
                    val correct=current.answerCheck==AnswerCheck.CORRECT
                    Text(if(correct) (if(current.hintUsed)"提示后做对" else "独立做对") else "这次还没有做对",
                        color=if(correct) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
                    Button(enabled=!busy,onClick={run{finishCurrent(current,
                        if(correct) ReviewResult.INDEPENDENT_CORRECT else ReviewResult.WRONG)}},
                        modifier=Modifier.fillMaxWidth().testTag("student_auto_result")){Text("记录结果并继续")}
                } else {
                if(!current.answerRevealed) Text("这道题需要人工核对；请根据参考答案如实记录。",style=MaterialTheme.typography.bodySmall)
                val options=if(current.answerRevealed) listOf(ReviewResult.WRONG to "看过答案，记为做错",ReviewResult.DONT_KNOW to "不会做")
                    else if(current.hintUsed) listOf(ReviewResult.HINT_CORRECT to "提示后做对",ReviewResult.WRONG to "做错了",ReviewResult.DONT_KNOW to "不会做")
                    else listOf(ReviewResult.INDEPENDENT_CORRECT to "独立做对",ReviewResult.WRONG to "做错了",ReviewResult.DONT_KNOW to "不会做")
                options.forEach{(r,label)->
                    Button(enabled=!busy,onClick={run{
                        finishCurrent(current,r)
                    }},modifier=Modifier.fillMaxWidth().testTag("student_result_${r.name}")){Text(label)}
                }
                }
            }
        }
        if(message.isNotBlank()) Text(message,modifier=Modifier.testTag("student_message"))
        if(active==null && !continuous) reviewedNode?.let { node ->
            Text("本题结果已登记，现在可以回顾教材，不改变本次复测结果。")
            TextbookReview(container,child.id,child.term,node,false)
        }
    }
}
