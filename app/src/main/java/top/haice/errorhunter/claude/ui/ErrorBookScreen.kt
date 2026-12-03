package top.haice.errorhunter.claude.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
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
import top.haice.errorhunter.claude.domain.Labels
import top.haice.errorhunter.claude.domain.ReviewStatus
import java.time.LocalDate

@Composable
fun ErrorBookScreen(
    container: AppContainer,
    child: ChildEntity,
    onOpen: (String) -> Unit,
    onAdd: () -> Unit,
    onStudentPdf: () -> Unit,
    onBatches: () -> Unit,
) {
    val repo = container.repository
    val rows by remember(repo, child.id) { repo.observeErrorBook(child.id) }.collectAsState(initial = null)
    val today = container.clock.today()

    Column(
        modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("数学错题本 · 五年级${if (child.term == 1) "上册" else "下册"}", style = MaterialTheme.typography.titleLarge)
        Button(onClick = onAdd, modifier = Modifier.fillMaxWidth().testTag("errorbook_add_next")) { Text("继续录入错题") }
        Button(onClick = onStudentPdf, enabled = !rows.isNullOrEmpty(),
            modifier = Modifier.fillMaxWidth().testTag("errorbook_student_pdf")) { Text("生成学生练习卷") }
        Button(onClick = onBatches, modifier = Modifier.fillMaxWidth().testTag("errorbook_batches")) { Text("双版打印与纸面批改") }
        val list = rows
        when {
            list == null -> Text("正在读取…")
            list.isEmpty() -> SectionCard {
                Text("还没有入库的错题。", modifier = Modifier.testTag("errorbook_empty"))
                Button(onClick = onAdd, modifier = Modifier.fillMaxWidth().testTag("errorbook_add")) { Text("录入第一道错题") }
            }
            else -> list.forEach { r ->
                SectionCard(
                    modifier = Modifier.clickable { onOpen(r.questionId) }.testTag("errorbook_row"),
                ) {
                    Text("第 ${r.displayNo ?: "?"} 题", style = MaterialTheme.typography.titleMedium)
                    Text(r.stemText.ifBlank { "（无题面）" }, maxLines = 2)
                    Text(
                        "知识点：${r.nodeName ?: "未选择"}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    val status = r.reviewStatus?.let { runCatching { ReviewStatus.valueOf(it) }.getOrNull() }
                    if (status != null) {
                        Text(
                            "下次复习：" + Labels.nextReview(r.nextReviewDate?.let { LocalDate.parse(it) }, today, status),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}
