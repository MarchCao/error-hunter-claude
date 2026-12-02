package top.haice.errorhunter.claude.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.remember
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.viewmodel.compose.viewModel
import top.haice.errorhunter.claude.AppContainer
import top.haice.errorhunter.claude.data.DraftInput
import top.haice.errorhunter.claude.data.local.ChildEntity
import top.haice.errorhunter.claude.domain.ErrorType
import top.haice.errorhunter.claude.domain.Labels
import top.haice.errorhunter.claude.domain.QuestionStatus
import top.haice.errorhunter.claude.domain.QuestionGates

@Composable
fun EntryScreen(
    container: AppContainer,
    child: ChildEntity,
    draftId: String?,
    onBack: () -> Unit,
    onConfirmed: (questionId: String, displayNo: Int) -> Unit,
) {
    val vm: EntryViewModel = viewModel(
        key = "entry-${draftId ?: "new"}",
        factory = EntryViewModel.Factory(container.repository, child.id, draftId),
    )
    val ui by vm.ui.collectAsState()

    BackHandler(enabled = ui.loading) { onBack() }

    // 切到后台前也先落库（比如接电话、切应用后被系统回收）。
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_STOP) vm.flushOnStop() }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }

    LaunchedEffect(ui.confirmedId) {
        val id = ui.confirmedId
        if (id != null) onConfirmed(id, ui.confirmedNo ?: 0)
    }
    LaunchedEffect(ui.discarded) { if (ui.discarded) onBack() }

    if (ui.loading) {
        Column(Modifier.fillMaxWidth().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            CircularProgressIndicator()
        }
        return
    }
    key(ui.formEpoch) { EntryForm(container, ui, vm, onBack) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EntryForm(container: AppContainer, ui: EntryUiState, vm: EntryViewModel, onBack: () -> Unit) {
    val init = ui.loadedForm
    // 输入框自己持有文字（rememberSaveable：旋转屏幕/被系统回收后也能恢复），每次变化同步给 ViewModel 落库。
    var stem by rememberSaveable { mutableStateOf(init.stemText) }
    var answer by rememberSaveable { mutableStateOf(init.correctAnswer) }
    var childAnswer by rememberSaveable { mutableStateOf(init.childAnswer) }
    var note by rememberSaveable { mutableStateOf(init.note) }
    var errorType by rememberSaveable { mutableStateOf(init.errorType.name) }
    var needsFigure by rememberSaveable { mutableStateOf(init.needsFigure) }
    var nodeId by rememberSaveable { mutableStateOf(init.primaryNodeId) }
    var originalPaths by rememberSaveable { mutableStateOf(ArrayList(init.originalImagePaths)) }
    var cleanPath by rememberSaveable { mutableStateOf(init.cleanImagePath) }
    var cleanVerified by rememberSaveable { mutableStateOf(init.cleanImageVerified) }
    var prepared by remember { mutableStateOf<Map<String, ByteArray>>(emptyMap()) }
    var sendDialog by remember { mutableStateOf(false) }
    var configured by remember { mutableStateOf(false) }
    LaunchedEffect(container) { configured = runCatching { container.proxySettings.load() != null }.getOrDefault(false) }
    var imageBusy by remember { mutableStateOf(false) }
    var imageError by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    var pickerOpen by rememberSaveable { mutableStateOf(false) }
    var discardOpen by rememberSaveable { mutableStateOf(false) }
    var leaveOpen by rememberSaveable { mutableStateOf(false) }
    val focus = LocalFocusManager.current

    fun push() = vm.onFormChanged(
        DraftInput(
            stemText = stem, correctAnswer = answer, childAnswer = childAnswer,
            errorType = ErrorType.valueOf(errorType), note = note, needsFigure = needsFigure || QuestionGates.requiresCleanImage(stem), primaryNodeId = nodeId,
            cleanImagePath = cleanPath, cleanImageVerified = cleanVerified, originalImagePaths = originalPaths.toList(),
        ),
    )

    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            imageBusy = true
            imageError = null
            scope.launch {
                try {
                    cleanPath = container.cleanImages.importFrom(uri)
                    cleanVerified = false
                    push()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    imageError = e.message ?: "题图导入失败"
                } finally {
                    imageBusy = false
                }
            }
        }
    }
    val locked = imageBusy || ui.confirming || ui.analyzing || ui.leaving
    fun requestBack() {
        focus.clearFocus()
        if (locked) return
        if (vm.hasDraftOrInput()) leaveOpen = true else vm.flushThen(onBack)
    }
    BackHandler { requestBack() }
    val tree = container.knowledgeTree
    val nodeText = nodeId?.let { id -> tree.path(id).joinToString(" › ") { it.name }.ifEmpty { null } }
    val canConfirm = ui.status == QuestionStatus.NEED_CONFIRM && ui.saveState == SaveState.Saved && !locked

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .imePadding()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { requestBack() }, enabled = !locked, modifier = Modifier.testTag("entry_back")) { Text("‹ 返回") }
            Text("录入数学错题", style = MaterialTheme.typography.titleLarge)
        }
        if (ui.leaving) Text("正在处理草稿，请稍候…", modifier = Modifier.testTag("entry_leaving"))
        Text(
            "支持拍照、相册与手工录入；原始作答与学生干净图分开保存。只有家长核对脱敏副本并主动发送时才调用AI。",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        EvidencePanel(container.originals, originalPaths, locked,
            onBusy = { imageBusy = it }, onPaths = {
                originalPaths = ArrayList(it); prepared = prepared.filterKeys { path -> path in it }; push()
            }, preparedPaths = prepared.keys, onPrepared = { path, bytes ->
                prepared = if (bytes == null) prepared - path else prepared + (path to bytes)
            })
        SectionCard(title = "千问 AI 分析") {
            if (!configured) Text("AI未配置。可继续手工录入；在「我的」设置真实代理后使用。")
            else Text("已准备脱敏副本 ${prepared.keys.count { it in originalPaths }} / ${originalPaths.size}")
            if (ui.analyzing) {
                CircularProgressIndicator()
                var elapsed by remember { mutableStateOf(0) }
                LaunchedEffect(Unit) {
                    while (true) {
                        kotlinx.coroutines.delay(1000)
                        elapsed += 1
                    }
                }
                Text("正在等待真实分析 · ${elapsed} 秒，草稿已保存")
                TextButton(onClick = { vm.cancelAnalysis() }) { Text("停止等待（可能已计费）") }
            } else {
                Button(enabled = configured && !locked && originalPaths.isNotEmpty() &&
                    originalPaths.all { it in prepared }, onClick = { sendDialog = true },
                    modifier = Modifier.fillMaxWidth().testTag("entry_analyze")) { Text("核对并发送脱敏副本") }
            }
            ui.analysis?.let { envelope ->
                Text("上次AI建议（供家长核对，手工修订后以当前表单为准）")
                Text("${envelope.model} · ${envelope.promptVersion} · ${envelope.requestId.take(8)}")
                if (envelope.analysis.lowConfidence) Text("识别置信度较低或未知，请特别核对", color = MaterialTheme.colorScheme.error)
                envelope.analysis.warnings.forEach { Text("注意：$it") }
                LabeledValue("题干（AI建议）", envelope.analysis.stemText)
                LabeledValue("正确答案（AI建议）", envelope.analysis.correctAnswer)
                LabeledValue("孩子答案（AI建议）", envelope.analysis.originalAnswer)
                LabeledValue("知识点编号（AI建议）", envelope.analysis.primaryNodeId)
                LabeledValue("错误描述（AI建议）", envelope.analysis.observedError)
                envelope.analysis.solutionSteps.forEachIndexed { i, step -> Text("${i+1}. $step") }
                LabeledValue("可能原因（AI推测）", envelope.analysis.possibleCause)
                LabeledValue("下次怎么做（AI建议）", envelope.analysis.correctAction)
            }
        }

        OutlinedTextField(
            enabled = !locked, value = stem, onValueChange = { stem = it; push() },
            label = { Text("题目文字") }, minLines = 2,
            modifier = Modifier.fillMaxWidth().testTag("entry_stem"),
        )
        OutlinedTextField(
            enabled = !locked, value = answer, onValueChange = { answer = it; push() },
            label = { Text("正确答案") }, singleLine = true,
            modifier = Modifier.fillMaxWidth().testTag("entry_answer"),
        )
        OutlinedTextField(
            enabled = !locked, value = childAnswer, onValueChange = { childAnswer = it; push() },
            label = { Text("孩子当时的答案（可不填）") }, singleLine = true,
            modifier = Modifier.fillMaxWidth().testTag("entry_child_answer"),
        )

        Text("错误类型", style = MaterialTheme.typography.titleMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ErrorType.values().forEach { t ->
                FilterChip(
                    selected = errorType == t.name,
                    onClick = { errorType = t.name; push() }, enabled = !locked,
                    label = { Text(t.label) },
                    modifier = Modifier.testTag("entry_errortype_${t.name}"),
                )
            }
        }
        OutlinedTextField(
            enabled = !locked, value = note, onValueChange = { note = it; push() },
            label = { Text("错在哪里（可不填）") }, minLines = 2,
            modifier = Modifier.fillMaxWidth().testTag("entry_note"),
        )

        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = needsFigure || QuestionGates.requiresCleanImage(stem), enabled = !locked && !QuestionGates.requiresCleanImage(stem), onCheckedChange = { needsFigure = it; push() }, modifier = Modifier.testTag("entry_needs_figure"))
            Text(if (QuestionGates.requiresCleanImage(stem)) "题干引用图表，必须提供干净题图" else "这道题要看图形或表格才能做")
        }
        SectionCard(title = "学生干净题图") {
            Text("只导入完整题面或必要图形，不得含答案、孩子作答或老师批注。换图后必须重新核对。")
            cleanPath?.let { CleanImagePreview(container.cleanImages, it) }
            OutlinedButton(
                onClick = { imagePicker.launch("image/*") }, enabled = !locked,
                modifier = Modifier.fillMaxWidth().testTag("entry_pick_clean_image"),
            ) { Text(if (imageBusy) "正在导入…" else if (cleanPath == null) "导入干净题图" else "更换干净题图") }
            if (cleanPath != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = cleanVerified, enabled = !locked,
                        onCheckedChange = { cleanVerified = it; push() }, modifier = Modifier.testTag("entry_verify_clean_image"))
                    Text("我已核对：题图完整，不含答案、作答和批注")
                }
                TextButton(enabled = !locked, onClick = {
                    cleanPath = null; cleanVerified = false; push()
                }) { Text("移除题图") }
            }
            imageError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }

        Text("知识点", style = MaterialTheme.typography.titleMedium)
        Text(nodeText ?: "还没有选择", modifier = Modifier.testTag("entry_node_text"))
        OutlinedButton(onClick = { pickerOpen = true }, enabled = !locked, modifier = Modifier.fillMaxWidth().testTag("entry_pick_node")) {
            Text(if (nodeId == null) "选择知识点" else "更换知识点")
        }

        Text(
            when (ui.saveState) {
                SaveState.Idle -> "开始输入后会自动保存草稿"
                SaveState.Saving -> "正在保存草稿…"
                SaveState.Saved -> "草稿已自动保存（${Labels.questionStatus(ui.status ?: QuestionStatus.DRAFT)}）"
                SaveState.Failed -> "草稿保存失败"
            },
            style = MaterialTheme.typography.bodySmall,
            color = if (ui.saveState == SaveState.Failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("entry_save_status"),
        )
        if (ui.draftId != null && ui.status != QuestionStatus.NEED_CONFIRM && ui.blockers.isNotEmpty()) {
            Text(
                "还差：" + ui.blockers.joinToString("；"),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.testTag("entry_blockers"),
            )
        }
        ui.message?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("entry_message")) }
        // Save failures are surfaced in the return dialog, not hidden at the bottom of the form.

        Button(
            onClick = { vm.confirm() }, enabled = canConfirm,
            modifier = Modifier.fillMaxWidth().testTag("entry_confirm"),
        ) { Text("核对无误，确认入库") }
        if (ui.draftId != null) {
            OutlinedButton(onClick = { discardOpen = true }, enabled = !locked, modifier = Modifier.fillMaxWidth().testTag("entry_discard")) {
                Text("放弃这份草稿")
            }
        }
    }

    if (sendDialog) {
        var agree by remember { mutableStateOf(false) }
        AlertDialog(onDismissRequest = { sendDialog = false },
            title = { Text("确认发送给阿里云百炼？") },
            text = {
                Column {
                    Text("仅发送刚才核对的 JPEG 副本和标准知识点候选，不发送孩子档案或原始照片文件。模型分析可能产生费用；结果会作为建议填入空白字段，保留已有手工录入内容，请随后核对。一次只分析一道题。")
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = agree, onCheckedChange = { agree = it })
                        Text("我是监护人，已确认副本无姓名、学校等个人信息，了解供应商政策及费用并同意本次发送")
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = agree && !locked && originalPaths.all { it in prepared }, onClick = {
                    sendDialog = false
                    vm.analyze(container, originalPaths.toList(), originalPaths.map { prepared.getValue(it) })
                }) { Text("确认发送") }
            },
            dismissButton = { TextButton(onClick = { sendDialog = false }) { Text("取消") } })
    }
    if (pickerOpen) {
        KnowledgePickerDialog(
            tree = tree,
            selectedId = nodeId,
            onSelect = { nodeId = it; pickerOpen = false; push() },
            onDismiss = { pickerOpen = false },
        )
    }
    if (leaveOpen || ui.leaveBlocked) {
        AlertDialog(
            onDismissRequest = { if (!ui.leaving) { leaveOpen = false; vm.clearLeaveBlocked() } },
            title = { Text(if (ui.leaveBlocked) "草稿操作未完成" else "退出录入？") },
            text = {
                Column {
                    Text(if (ui.leaveBlocked) (ui.message ?: "草稿保存失败，请重试。") else "可以保留草稿，下次继续录入；也可以放弃这份草稿。")
                    TextButton(enabled = !ui.leaving, onClick = { leaveOpen = false; vm.clearLeaveBlocked(); discardOpen = true },
                        modifier = Modifier.testTag("entry_leave_discard")) { Text("放弃草稿") }
                }
            },
            confirmButton = { TextButton(enabled = !ui.leaving, onClick = { leaveOpen = false; vm.flushThen(onBack) },
                modifier = Modifier.testTag("entry_leave_save")) { Text(if (ui.leaveBlocked) "重试保存并返回" else "保留草稿并返回") } },
            dismissButton = { TextButton(enabled = !ui.leaving, onClick = { leaveOpen = false; vm.clearLeaveBlocked() }) { Text("继续编辑") } },
        )
    }
    if (discardOpen) {
        AlertDialog(
            onDismissRequest = { discardOpen = false },
            title = { Text("放弃这份草稿？") },
            text = { Text("放弃后无法找回。已确认入库的题不受影响。") },
            confirmButton = {
                TextButton(onClick = { discardOpen = false; vm.discard() }, modifier = Modifier.testTag("entry_discard_confirm")) { Text("放弃") }
            },
            dismissButton = { TextButton(onClick = { discardOpen = false }) { Text("取消") } },
        )
    }
}
