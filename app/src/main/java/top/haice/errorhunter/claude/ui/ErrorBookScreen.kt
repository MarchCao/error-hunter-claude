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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import top.haice.errorhunter.claude.domain.ErrorType
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import top.haice.errorhunter.claude.AppContainer
import top.haice.errorhunter.claude.data.local.ChildEntity
import top.haice.errorhunter.claude.domain.Labels
import top.haice.errorhunter.claude.domain.ReviewStatus
import java.time.LocalDate

@OptIn(ExperimentalLayoutApi::class)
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
    var query by remember(child.id) { mutableStateOf("") }
    var statusFilter by remember(child.id) { mutableStateOf("ALL") }
    var nodeFilter by remember(child.id) { mutableStateOf<String?>(null) }
    var errorFilter by remember(child.id) { mutableStateOf<String?>(null) }
    var showGroups by remember(child.id) { mutableStateOf(false) }
    fun due(r:top.haice.errorhunter.claude.data.local.ErrorBookRow):Boolean =
        r.reviewStatus!=ReviewStatus.MASTERED.name && r.nextReviewDate?.let { runCatching{LocalDate.parse(it)}.getOrNull() }?.let{!it.isAfter(today)}==true

    Column(
        modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("数学错题本 · 五年级${if (child.term == 1) "上册" else "下册"}", style = MaterialTheme.typography.titleLarge)
        Button(onClick = onAdd, modifier = Modifier.fillMaxWidth().testTag("errorbook_add_next")) { Text("继续录入错题") }
        Button(onClick = onStudentPdf, enabled = !rows.isNullOrEmpty(),
            modifier = Modifier.fillMaxWidth().testTag("errorbook_student_pdf")) { Text("生成学生练习卷") }
        Button(onClick = onBatches, modifier = Modifier.fillMaxWidth().testTag("errorbook_batches")) { Text("双版打印与纸面批改") }
        val all=rows
        if(!all.isNullOrEmpty()) {
            Text("共 ${all.size} 道 · 到期 ${all.count(::due)} 道 · 原题复测通过 ${all.count{it.reviewStatus==ReviewStatus.MASTERED.name}} 道")
            OutlinedTextField(query,{query=it},label={Text("搜索题干、题号或知识点")},singleLine=true,
                modifier=Modifier.fillMaxWidth().testTag("errorbook_search"))
            FlowRow(horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                listOf("ALL" to "全部","DUE" to "到期","PENDING" to "未掌握","MASTERED" to "原题通过").forEach{(key,label)->
                    FilterChip(selected=statusFilter==key,onClick={statusFilter=key},label={Text(label)})
                }
            }
            TextButton(onClick={showGroups=!showGroups}){Text(if(showGroups)"收起知识点与错误类型" else "按知识点／错误类型筛选")}
            if(showGroups) {
                Text("知识点")
                FlowRow(horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                    FilterChip(selected=nodeFilter==null,onClick={nodeFilter=null},label={Text("全部")})
                    all.filter{it.nodeId!=null}.groupBy{it.nodeId!!}.entries.sortedByDescending{it.value.size}.forEach{(id,items)->
                        FilterChip(selected=nodeFilter==id,onClick={nodeFilter=if(nodeFilter==id)null else id},
                            label={Text((items.first().nodeName?:"未命名")+" · "+items.size)})
                    }
                }
                Text("错误类型（仅分类，不代表同一错因）")
                FlowRow(horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                    FilterChip(selected=errorFilter==null,onClick={errorFilter=null},label={Text("全部")})
                    all.groupBy{it.errorType?:ErrorType.UNKNOWN.name}.entries.sortedByDescending{it.value.size}.forEach{(key,items)->
                        FilterChip(selected=errorFilter==key,onClick={errorFilter=if(errorFilter==key)null else key},
                            label={Text((runCatching{ErrorType.valueOf(key).label}.getOrDefault("待确认"))+" · "+items.size)})
                    }
                }
            }
            if(query.isNotBlank()||statusFilter!="ALL"||nodeFilter!=null||errorFilter!=null)
                TextButton(onClick={query="";statusFilter="ALL";nodeFilter=null;errorFilter=null}){Text("清除筛选")}
        }
        val list=all?.filter{r->
            (query.isBlank()||r.stemText.contains(query.trim(),true)||r.nodeName.orEmpty().contains(query.trim(),true)||r.displayNo?.toString()==query.trim()) &&
            (nodeFilter==null||r.nodeId==nodeFilter) &&
            (errorFilter==null||(r.errorType?:ErrorType.UNKNOWN.name)==errorFilter) &&
            when(statusFilter) {
                "DUE"->due(r)
                "PENDING"->r.reviewStatus!=ReviewStatus.MASTERED.name
                "MASTERED"->r.reviewStatus==ReviewStatus.MASTERED.name
                else->true
            }
        }
        if(all!=null && all.isNotEmpty()) Text("当前显示 ${list?.size?:0} 道")
        when {
            list == null -> Text("正在读取…")
            list.isEmpty() && !all.isNullOrEmpty() -> Text("没有符合条件的错题，请调整筛选。")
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
