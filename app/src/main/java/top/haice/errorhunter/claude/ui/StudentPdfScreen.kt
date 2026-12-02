package top.haice.errorhunter.claude.ui

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import top.haice.errorhunter.claude.AppContainer
import top.haice.errorhunter.claude.data.StudentPdf
import top.haice.errorhunter.claude.data.StudentPdfWriter
import top.haice.errorhunter.claude.data.local.ChildEntity

@Composable
fun StudentPdfScreen(container: AppContainer, child: ChildEntity, onBack: () -> Unit) {
    val rows by remember(container, child.id) { container.repository.observeConfirmed(child.id) }.collectAsState(initial = emptyList())
    val writer = remember(container) { StudentPdfWriter(container.contextForPdf, container.cleanImages) }
    val scope = rememberCoroutineScope()
    var selected by remember { mutableStateOf(emptySet<String>()) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var pdf by remember { mutableStateOf<StudentPdf?>(null) }
    var index by remember { mutableStateOf(0) }
    var bitmap by remember { mutableStateOf<Bitmap?>(null) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        val snapshot = pdf
        if (uri != null && snapshot != null) {
            busy = true
            scope.launch {
                try {
                    writer.save(snapshot, uri)
                    message = "PDF已保存，可通过系统文件管理器打开或打印。"
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { message = e.message ?: "保存失败" }
                finally { busy = false }
            }
        }
    }
    BackHandler(enabled = busy) { }
    LaunchedEffect(pdf, index) {
        bitmap = null
        pdf?.let {
            try { bitmap = writer.preview(it, index) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { message = e.message ?: "预览失败" }
        }
    }

    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        TextButton(onClick = onBack, enabled = !busy) { Text("‹ 返回错题本") }
        Text("学生练习卷", style = MaterialTheme.typography.titleLarge)
        Text("只包含题号、题干和已核对的干净题图，不包含答案及错点卡。")
        val output = pdf
        if (output != null) {
            Text("A4 · 共 ${output.pages} 页", modifier = Modifier.testTag("student_pdf_page_count"))
            bitmap?.let {
                Image(it.asImageBitmap(), contentDescription = "练习卷第 ${index + 1} 页", modifier = Modifier.fillMaxWidth())
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { index-- }, enabled = index > 0 && !busy) { Text("上一页") }
                Text("${index + 1} / ${output.pages}")
                TextButton(onClick = { index++ }, enabled = index + 1 < output.pages && !busy) { Text("下一页") }
            }
            Button(onClick = { save.launch("数学错题练习.pdf") }, enabled = !busy,
                modifier = Modifier.fillMaxWidth().testTag("student_pdf_save")) { Text("保存PDF") }
            OutlinedButton(onClick = { pdf = null; bitmap = null; output.file.delete(); message = null }, enabled = !busy) { Text("重新选择题目") }
        } else {
            Text("已选择 ${selected.size} 道（最多50道）")
            rows.forEach { q ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = q.id in selected, enabled = !busy && (selected.size < 50 || q.id in selected),
                        onCheckedChange = { checked -> selected = if (checked) selected + q.id else selected - q.id })
                    Text("第 ${q.displayNo ?: "?"} 题　" + q.stemText.ifBlank { "（图形题）" })
                }
            }
            if (rows.isEmpty()) Text("没有已入库的错题。")
            Button(onClick = {
                val ids = selected.toSet()
                busy = true
                message = null
                scope.launch {
                    try {
                        val items = container.repository.studentSheet(child.id, ids)
                        index = 0
                        pdf = writer.generate(items)
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { message = e.message ?: "生成失败" }
                    finally { busy = false }
                }
            }, enabled = selected.isNotEmpty() && !busy,
                modifier = Modifier.fillMaxWidth().testTag("student_pdf_generate")) { Text(if (busy) "处理中…" else "生成练习卷并预览") }
        }
        message?.let { Text(it, modifier = Modifier.testTag("student_pdf_message")) }
    }
}
