package top.haice.errorhunter.claude.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.Icon
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import top.haice.errorhunter.claude.AppContainer
import top.haice.errorhunter.claude.data.local.ChildEntity
import top.haice.errorhunter.claude.data.statusEnum
import top.haice.errorhunter.claude.domain.Labels

@Composable
fun HomeScreen(
    container: AppContainer,
    child: ChildEntity,
    onAdd: () -> Unit,
    onStudent: () -> Unit,
    onTextbooks: () -> Unit,
    onOpenDraft: (String) -> Unit,
    onOpenErrorBook: () -> Unit,
    onQuickCapture: ((Boolean) -> Unit)? = null,
    onPageIntake: (() -> Unit)? = null,
    onOpenRepeated: ((String) -> Unit)? = null,
) {
    val repo = container.repository
    val drafts by remember(repo, child.id) { repo.observeDrafts(child.id) }.collectAsState(initial = emptyList())
    val confirmedCount by remember(repo, child.id) { repo.observeConfirmedCount(child.id) }.collectAsState(initial = 0)
    val today=container.clock.today()
    val activity by remember(container,child.id,today){container.practice.observeRecentActivity(child.id,today)}.collectAsState(initial=null)

    Column(
        modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("你好，${child.nickname}", style = MaterialTheme.typography.titleLarge, modifier = Modifier.testTag("home_greeting"))

        Text("数学 · 五年级${if (child.term == 1) "上册" else "下册"} · 苏教版知识体系", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("home_subject"))

        // Keep the persisted count visible on compact screens without scrolling.
        Text("已入库 $confirmedCount 道", style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.testTag("home_confirmed_count"))

        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            if(onQuickCapture!=null) HomeTile("拍照录错题","home_camera",{onQuickCapture(true)},Modifier.weight(1f),true,"camera")
            if(onPageIntake!=null) HomeTile("整页试卷 · 批量选题","home_page_intake",onPageIntake,Modifier.weight(1f),true,"page")
        }
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(4.dp)) {
            if(onQuickCapture!=null) HomeTile("从相册录错题","home_gallery",{onQuickCapture(false)},Modifier.weight(1f),false,"gallery")
            HomeTile("手工录入／编辑","home_add",onAdd,Modifier.weight(1f),false,"edit")
            HomeTile("我的教材","home_textbooks",onTextbooks,Modifier.weight(1f),false,"book")
        }
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            HomeTile("打开错题本","home_open_errorbook",onOpenErrorBook,Modifier.weight(1f),false,"book")
            HomeTile("进入学生模式","home_student",onStudent,Modifier.weight(1f),false,"check")
        }

        SectionCard(title = "未完成的草稿（${drafts.size}）") {
            if (drafts.isEmpty()) {
                Text("没有未完成的草稿。", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("home_no_drafts"))
            } else {
                drafts.forEachIndexed { i, d ->
                    if (i > 0) HorizontalDivider()
                    Column(
                        modifier = Modifier.fillMaxWidth().clickable { onOpenDraft(d.id) }.padding(vertical = 6.dp).testTag("home_draft_row"),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(d.stemText.ifBlank { "（还没有写题目）" }, maxLines = 2)
                        Text(
                            "${Labels.questionStatus(d.statusEnum())} · 点击继续编辑",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        activity?.let { a ->
            SectionCard(title="最近7天复习记录") {
                Text(if(a.attempts==0)"尚无复习记录" else "共 ${a.attempts} 次作答 · 纸面 ${a.paper} 次")
                if(a.variants>0) Text("额外变式：${a.variantCorrect}/${a.variants} 道答对（不计入原题晋级）")
                if(a.attempts>0) {
                    Text("独立对 ${a.independent} · 提示后对 ${a.assisted} · 错 ${a.wrong} · 不会 ${a.unknown}")
                    Text("复测阶段推进 ${a.advanced} 次")
                    if(a.repeatedQuestionFailures>0) {
                        Text("${a.repeatedQuestionFailures} 道原题在最近7天至少错／不会2次，建议查看作答记录。",color=MaterialTheme.colorScheme.error)
                        a.repeatedExamples.forEach { item ->
                            Column(Modifier.fillMaxWidth().then(if(onOpenRepeated!=null) Modifier.clickable{onOpenRepeated(item.questionId)} else Modifier)
                                .padding(vertical=6.dp).testTag("home_repeated_${item.number}")) {
                                Text("第 ${item.number} 题 · 错／不会 ${item.failureCount} 次",style=MaterialTheme.typography.bodyMedium)
                                Text(item.stem,maxLines=2,style=MaterialTheme.typography.bodySmall)
                                if(onOpenRepeated!=null)Text("查看错题详情及历史作答",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.primary)
                            }
                        }
                        Text("仅显示仍在错题本中的最多3道代表题；历史出错不代表当前仍不会。",style=MaterialTheme.typography.bodySmall)
                    }
                    Text("以上含人工登记结果，不等同于知识点掌握率。",style=MaterialTheme.typography.bodySmall)
                }
            }
        }

    }
}

@Composable
private fun HomeTile(label:String,tag:String,onClick:()->Unit,modifier:Modifier,primary:Boolean,kind:String) {
    val body:@Composable ()->Unit = {
        Column(horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(4.dp)) {
            if(kind=="camera"||kind=="gallery"){
                val color=androidx.compose.material3.LocalContentColor.current
                Canvas(Modifier.size(24.dp)){
                    val stroke=Stroke(width=2.dp.toPx())
                    if(kind=="camera"){
                        drawRoundRect(color,Offset(size.width*.08f,size.height*.25f),Size(size.width*.84f,size.height*.62f),CornerRadius(3.dp.toPx()),style=stroke)
                        drawCircle(color,size.width*.17f,Offset(size.width*.5f,size.height*.56f),style=stroke)
                        drawLine(color,Offset(size.width*.32f,size.height*.25f),Offset(size.width*.4f,size.height*.12f),strokeWidth=2.dp.toPx())
                        drawLine(color,Offset(size.width*.4f,size.height*.12f),Offset(size.width*.65f,size.height*.12f),strokeWidth=2.dp.toPx())
                    }else{
                        drawRoundRect(color,Offset(size.width*.08f,size.height*.08f),Size(size.width*.84f,size.height*.84f),CornerRadius(2.dp.toPx()),style=stroke)
                        drawCircle(color,size.width*.09f,Offset(size.width*.68f,size.height*.32f))
                        drawLine(color,Offset(size.width*.15f,size.height*.78f),Offset(size.width*.4f,size.height*.46f),strokeWidth=2.dp.toPx())
                        drawLine(color,Offset(size.width*.4f,size.height*.46f),Offset(size.width*.8f,size.height*.78f),strokeWidth=2.dp.toPx())
                    }
                }
            } else Icon(when(kind){"edit"->Icons.Filled.Edit;"check"->Icons.Filled.Check;else->Icons.Filled.List},contentDescription=null,modifier=Modifier.size(24.dp))
            Text(label,style=MaterialTheme.typography.labelMedium,textAlign=androidx.compose.ui.text.style.TextAlign.Center)
        }
    }
    if(primary) Button(onClick=onClick,modifier=modifier.testTag(tag),contentPadding=androidx.compose.foundation.layout.PaddingValues(8.dp)){body()}
    else OutlinedButton(onClick=onClick,modifier=modifier.testTag(tag),contentPadding=androidx.compose.foundation.layout.PaddingValues(5.dp)){body()}
}
