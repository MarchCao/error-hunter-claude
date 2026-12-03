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
) {
    val repo = container.repository
    val drafts by remember(repo, child.id) { repo.observeDrafts(child.id) }.collectAsState(initial = emptyList())
    val confirmedCount by remember(repo, child.id) { repo.observeConfirmedCount(child.id) }.collectAsState(initial = 0)

    Column(
        modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("你好，${child.nickname}", style = MaterialTheme.typography.titleLarge, modifier = Modifier.testTag("home_greeting"))

        Text("数学 · 五年级${if (child.term == 1) "上册" else "下册"} · 苏教版知识体系", style = MaterialTheme.typography.titleMedium, modifier = Modifier.testTag("home_subject"))

        SectionCard(title = "录入错题") {
            Text("拍照识别，核对后入库。", color = MaterialTheme.colorScheme.onSurfaceVariant)
            if(onQuickCapture!=null) {
                Button(onClick={onQuickCapture(true)},modifier=Modifier.fillMaxWidth().testTag("home_camera")){Text("拍照录错题")}
                OutlinedButton(onClick={onQuickCapture(false)},modifier=Modifier.fillMaxWidth().testTag("home_gallery")){Text("从相册录错题")}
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
            Text("已入库 $confirmedCount 道", modifier = Modifier.testTag("home_confirmed_count"))
            OutlinedButton(onClick = onOpenErrorBook, modifier = Modifier.fillMaxWidth().testTag("home_open_errorbook")) {
                Text("打开错题本")
            }
        }

        SectionCard(title = "孩子练习") {
            Text("每天最多3道到期复测。")
            Button(onClick = onStudent, modifier = Modifier.fillMaxWidth().testTag("home_student")) { Text("进入学生模式") }
        }

        OutlinedButton(onClick = onTextbooks, modifier = Modifier.fillMaxWidth().testTag("home_textbooks")) { Text("我的教材") }
    }
}
