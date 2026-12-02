package top.haice.errorhunter.claude.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.haice.errorhunter.claude.data.EvidenceStore
import top.haice.errorhunter.claude.data.UploadCrop

@Composable
fun EvidencePanel(store: EvidenceStore, paths: List<String>, disabled: Boolean,
    onBusy: (Boolean) -> Unit, onPaths: (List<String>) -> Unit,
    preparedPaths: Set<String>, onPrepared: (String, ByteArray?) -> Unit) {
    val scope = rememberCoroutineScope()
    var cameraPending by rememberSaveable { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var editorPath by rememberSaveable { mutableStateOf<String?>(null) }
    fun add(path: String) {
        if (path in paths) message = "这张原图已经添加"
        else if (paths.size < 2) onPaths(paths + path)
        else message = "最多两张原始作答图"
    }
    fun receive(uri: Uri) {
        onBusy(true)
        message = null
        scope.launch {
            try { add(store.importFrom(uri)) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { message = e.message ?: "原图导入失败" }
            finally { onBusy(false) }
        }
    }
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) receive(uri)
    }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val name = cameraPending
        cameraPending = null
        if (name != null) {
            if (!ok) store.discardCamera(name)
            else {
                onBusy(true)
                scope.launch {
                    try { add(store.importCamera(name)) }
                    catch (e: CancellationException) { throw e }
                    catch (e: Exception) { message = e.message ?: "拍照文件读取失败" }
                    finally { onBusy(false) }
                }
            }
        }
    }

    SectionCard(title = "原始作答证据（仅家长）") {
        Text("保留原始照片，不会自动作为学生题图或上传。最多两张：主图和作答过程图。")
        paths.forEachIndexed { index, path ->
            Text(if (index == 0) "主图" else "作答过程图", style = MaterialTheme.typography.titleSmall)
            EvidencePreview(store, path)
            if (path in preparedPaths) Text("已核对上传副本")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(enabled = !disabled, onClick = { editorPath = path }) {
                    Text(if (path in preparedPaths) "裁剪／旋转副本" else "准备上传副本")
                }
                TextButton(enabled = !disabled, onClick = {
                    if (editorPath == path) editorPath = null
                    onPrepared(path, null)
                    onPaths(paths.filterNot { it == path })
                }) { Text("移除") }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(enabled = !disabled && paths.size < 2, onClick = {
                try { gallery.launch("image/*") } catch (e: Exception) { message = "无法打开相册" }
            }, modifier = Modifier.testTag("evidence_gallery")) { Text("从相册选图") }
            Button(enabled = !disabled && cameraPending == null && paths.size < 2, onClick = {
                try {
                    val name = store.newCameraFile()
                    cameraPending = name
                    camera.launch(store.cameraUri(name))
                } catch (e: Exception) {
                    cameraPending?.let { store.discardCamera(it) }
                    cameraPending = null
                    message = "无法启动系统相机，请使用相册或手工录入"
                }
            }, modifier = Modifier.testTag("evidence_camera")) { Text("拍照") }
        }
        val editing = editorPath
        if (editing != null && editing in paths) {
            UploadCopyEditor(store, editing, disabled, onPrepared = { onPrepared(editing, it) }, onClose = { editorPath = null })
        }
        message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
}

@Composable
fun EvidencePreview(store: EvidenceStore, path: String) {
    var bitmap by remember(path) { mutableStateOf<Bitmap?>(null) }
    var done by remember(path) { mutableStateOf(false) }
    LaunchedEffect(store, path) {
        try { bitmap = store.preview(path) }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { bitmap = null }
        done = true
    }
    val b = bitmap
    if (b != null) Image(b.asImageBitmap(), contentDescription = "家长原始作答图",
        modifier = Modifier.fillMaxWidth().heightIn(max = 280.dp), contentScale = ContentScale.Fit)
    else Text(if (done) "原始作答图缺失或损坏" else "正在读取原图…")
}

@Composable
private fun UploadCopyEditor(store: EvidenceStore, path: String, disabled: Boolean, onPrepared: (ByteArray?) -> Unit, onClose: () -> Unit) {
    var left by rememberSaveable(path) { mutableStateOf(0f) }
    var top by rememberSaveable(path) { mutableStateOf(0f) }
    var right by rememberSaveable(path) { mutableStateOf(0f) }
    var bottom by rememberSaveable(path) { mutableStateOf(0f) }
    var rotation by rememberSaveable(path) { mutableStateOf(0) }
    val crop = UploadCrop(left, top, right, bottom, rotation)
    var preparedBytes by remember(path) { mutableStateOf<ByteArray?>(null) }
    var preview by remember(path) { mutableStateOf<Bitmap?>(null) }
    var error by remember(path) { mutableStateOf<String?>(null) }
    var busy by remember(path) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun invalidate() { preview = null; preparedBytes = null; error = null; onPrepared(null) }
    suspend fun prepare(selected: UploadCrop) {
        busy = true
        try {
            val bytes = store.uploadCopy(path, selected)
            preview = withContext(Dispatchers.IO) { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }
            preparedBytes = bytes.takeIf { preview != null }
            error = if (preview == null) "预览无法解码" else null
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = e.message ?: "处理失败" }
        finally { busy = false }
    }
    // No crop required when the photo already contains only the intended question.
    // Preview remains local; explicit confirmation is still required before upload.
    LaunchedEffect(store, path) { prepare(crop) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("上传副本预处理（本地）", style = MaterialTheme.typography.titleMedium)
        Text("自动生成去除照片元数据的副本。若照片仅含目标题目且无姓名、学校等个人信息，直接核对下方预览即可；否则请裁剪或旋转。原图不会发送。")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(enabled = !busy && !disabled, onClick = {
                rotation = (rotation + 90) % 360; left = 0f; top = 0f; right = 0f; bottom = 0f; invalidate()
            }) { Text("顺时针旋转90°") }
            TextButton(enabled = !busy && !disabled, onClick = {
                rotation = 0; left = 0f; top = 0f; right = 0f; bottom = 0f; invalidate()
            }) { Text("重置") }
        }
        listOf("裁左边" to left, "裁上边" to top, "裁右边" to right, "裁下边" to bottom).forEachIndexed { i, (label, value) ->
            Text("$label ${(value * 100).toInt()}%")
            Slider(value = value, enabled = !busy && !disabled, onValueChange = {
                when (i) { 0 -> left = it; 1 -> top = it; 2 -> right = it; 3 -> bottom = it }
                invalidate()
            }, valueRange = 0f..0.45f)
        }
        OutlinedButton(enabled = !busy && !disabled && preparedBytes == null, onClick = {
            busy = true
            scope.launch { prepare(crop) }
        }) { Text(if (busy) "处理中…" else "生成脱敏副本预览") }
        preview?.let { Image(it.asImageBitmap(), contentDescription = "待核对上传副本",
            modifier = Modifier.fillMaxWidth().heightIn(max = 400.dp), contentScale = ContentScale.Fit) }
        Button(enabled = !busy && !disabled && preparedBytes != null, onClick = {
            onPrepared(checkNotNull(preparedBytes)); onClose()
        }) { Text("已核对，使用此副本") }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        TextButton(enabled = !busy && !disabled, onClick = onClose) { Text("关闭副本预览") }
    }
}
