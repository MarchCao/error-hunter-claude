package top.haice.errorhunter.claude.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.material3.AlertDialog
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.map
import top.haice.errorhunter.claude.AppContainer
import top.haice.errorhunter.claude.data.QuestionDetail
import top.haice.errorhunter.claude.data.sourceEnum
import top.haice.errorhunter.claude.data.statusEnum
import top.haice.errorhunter.claude.data.toDomain
import top.haice.errorhunter.claude.domain.ErrorType
import top.haice.errorhunter.claude.domain.Labels
import top.haice.errorhunter.claude.domain.PracticeKind
import java.time.Instant
import java.time.format.DateTimeFormatter

private sealed interface DetailState {
    data object Loading : DetailState
    data class Loaded(val detail: QuestionDetail?) : DetailState
}

@Composable
fun DetailScreen(container: AppContainer, questionId: String, onBack: () -> Unit) {
    val flow = remember(container, questionId) {
        container.repository.observeDetail(questionId).map<QuestionDetail?, DetailState> { DetailState.Loaded(it) }
    }
    val state by flow.collectAsState(initial = DetailState.Loading)
    val scope = rememberCoroutineScope()
    var restart by remember { mutableStateOf(false) }
    var restartMessage by remember { mutableStateOf("") }
    val today = container.clock.today()
    val zone = container.clock.zone
    val stamp = remember(zone) { DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(zone) }

    Column(
        modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack, modifier = Modifier.testTag("detail_back")) { Text("‹ 返回") }
        }
        when (val s = state) {
            DetailState.Loading -> CircularProgressIndicator()
            is DetailState.Loaded -> {
                val d = s.detail
                if (d == null) {
                    Text("找不到这道题。", modifier = Modifier.testTag("detail_missing"))
                    return@Column
                }
                val q = d.question
                Text(
                    "第 ${q.displayNo ?: "?"} 题",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.testTag("detail_no"),
                )
                Text(
                    "${Labels.questionStatus(q.statusEnum())} · ${Labels.source(q.sourceEnum())}",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("detail_status"),
                )
                SectionCard(title = "题目") {
                    Text(q.stemText.ifBlank { "（无题面）" }, modifier = Modifier.testTag("detail_stem"))
                    q.cleanImagePath?.let { CleanImagePreview(container.cleanImages, it) }
                    LabeledValue("正确答案", q.correctAnswer, tag = "detail_answer")
                    LabeledValue("孩子当时的答案", d.attempt?.originalAnswer, tag = "detail_child_answer")
                }
                val evidencePaths = d.attempt?.originalImagePathsJson?.let { raw ->
                    runCatching {
                        val a = org.json.JSONArray(raw)
                        (0 until a.length()).map { a.getString(it) }
                    }.getOrDefault(emptyList())
                }.orEmpty()
                if (evidencePaths.isNotEmpty()) SectionCard(title = "原始作答证据（仅家长）") {
                    evidencePaths.forEach { EvidencePreview(container.originals, it) }
                }
                SectionCard(title = "知识点") {
                    Text(
                        d.nodePath.joinToString(" › ").ifEmpty { "未选择" },
                        modifier = Modifier.testTag("detail_node"),
                    )
                }
                SectionCard(title = if (q.sourceEnum() == top.haice.errorhunter.claude.domain.QuestionSource.REAL) "错点卡（AI辅助，家长已确认）" else "错点卡（家长手工填写）") {
                    val type = d.errorCard?.errorType?.let { runCatching { ErrorType.valueOf(it) }.getOrNull() }
                    LabeledValue("错误类型", type?.label, tag = "detail_error_type")
                    LabeledValue("错在哪里", d.errorCard?.observedError, tag = "detail_error_note")
                    top.haice.errorhunter.claude.domain.PracticeFeedback.observedPattern(q.stemText,q.correctAnswer,d.attempt?.originalAnswer,
                        q.answerType,q.needsCleanImage||q.cleanImagePath!=null)?.let {
                        LabeledValue("程序核对的错误现象",it.label)
                        Text("仅由题干和两份答案计算得出，不能证明孩子为什么出错。",style=MaterialTheme.typography.bodySmall)
                    }
                    d.errorCard?.possibleCause?.let { LabeledValue("可能原因（尚待验证）", it) }
                    d.errorCard?.correctAction?.let { LabeledValue("下次怎么做", it) }
                    Text(
                        if (d.errorCard?.model != null) "AI辅助来源：${d.errorCard.model} · ${d.errorCard.promptVersion}；家长已核对当前内容。" else "这张卡片来自家长手工录入。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                val child by remember(container) { container.repository.observeChild() }.collectAsState(initial = null)
                child?.takeIf { it.id == q.childId }?.let { TextbookReview(container,it.id,it.term,q.primaryNodeId,true) }
                SectionCard(title = "复习计划") {
                    val r = d.review?.toDomain()
                    if (r == null) {
                        Text("还没有复习计划。", modifier = Modifier.testTag("detail_no_review"))
                    } else {
                        Text(
                            "下次复习：" + Labels.nextReview(r.nextReviewDate, today, r.status),
                            modifier = Modifier.testTag("detail_next_review"),
                        )
                        Text("进度：${Labels.stage(r.stage)} · ${Labels.reviewStatus(r.status)}", modifier = Modifier.testTag("detail_stage"))
                        Text(
                            "非正式练习的新错误由家长决定是否重新开启复习周期。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                TextButton(onClick = { restart = true }) { Text("重新开启复习周期") }
                if (restartMessage.isNotBlank()) Text(restartMessage)
                if (restart) AlertDialog(onDismissRequest = { restart = false }, title = { Text("重新开启复习周期？") }, text = { Text("保留历史，从阶段0开始，明天到期。") }, confirmButton = {
                    TextButton(onClick = { restart = false; scope.launch { try { container.practice.restart(q.childId,q.id); restartMessage = "已重启复习周期" } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { restartMessage = "重启失败" } } }) { Text("确认") }
                }, dismissButton = { TextButton(onClick = { restart = false }) { Text("取消") } })
                SectionCard(title = "记录") {
                    if (d.history.isEmpty()) {
                        Text("暂无记录。")
                    } else {
                        d.history.forEachIndexed { i, h ->
                            val kind = runCatching { PracticeKind.valueOf(h.practiceKind) }.getOrDefault(PracticeKind.FREE)
                            Text(
                                stamp.format(Instant.ofEpochMilli(h.reviewedAt)) + "　" +
                                    (if(h.eventId.startsWith("variant-v1:")) ("变式巩固 · "+if(h.result=="INDEPENDENT_CORRECT") "答对" else "答错") else Labels.history(kind,h.result)),
                                modifier = Modifier.testTag("detail_history_$i"),
                            )
                        }
                    }
                }
            }
        }
    }
}
