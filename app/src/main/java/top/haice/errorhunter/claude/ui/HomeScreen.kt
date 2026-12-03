package top.haice.errorhunter.claude.ui

import androidx.compose.foundation.clickable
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
        modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("你好，${child.nickname}", style = MaterialTheme.typography.titleLarge, modifier = Modifier.testTag("home_greeting"))

        Text("数学 · 五年级${if (child.term == 1) "上册" else "下册"} · 苏教版知识体系", style = MaterialTheme.typography.titleMedium, modifier = Modifier.testTag("home_subject"))

        // Keep the persisted count visible on compact screens without scrolling.
        Text("已入库 $confirmedCount 道", style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.testTag("home_confirmed_count"))

        SectionCard(title = "录入错题") {
            Text("拍照识别，核对后入库。", color = MaterialTheme.colorScheme.onSurfaceVariant)
            if(onQuickCapture!=null) {
                Button(onClick={onQuickCapture(true)},modifier=Modifier.fillMaxWidth().testTag("home_camera")){Text("拍照录错题")}
                OutlinedButton(onClick={onQuickCapture(false)},modifier=Modifier.fillMaxWidth().testTag("home_gallery")){Text("从相册录错题")}
            }
            if(onPageIntake!=null) OutlinedButton(onClick=onPageIntake,modifier=Modifier.fillMaxWidth().testTag("home_page_intake")){
                Text("整页试卷 · 批量选题")
            }
            androidx.compose.material3.TextButton(onClick = onAdd, modifier = Modifier.fillMaxWidth().testTag("home_add")) { Text("手工录入／编辑") }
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

        SectionCard(title = "错题本") {
            OutlinedButton(onClick = onOpenErrorBook, modifier = Modifier.fillMaxWidth().testTag("home_open_errorbook")) {
                Text("打开错题本")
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

        SectionCard(title = "孩子练习") {
            Text("每天最多3道到期复测。")
            Button(onClick = onStudent, modifier = Modifier.fillMaxWidth().testTag("home_student")) { Text("进入学生模式") }
        }

        OutlinedButton(onClick = onTextbooks, modifier = Modifier.fillMaxWidth().testTag("home_textbooks")) { Text("我的教材") }
    }
}
