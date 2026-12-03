package top.haice.errorhunter.claude.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import top.haice.errorhunter.claude.data.EvidenceStore
import top.haice.errorhunter.claude.data.UploadCrop

private data class UploadSpec(val path: String, val crop: UploadCrop)
private class PreparedUpload(val spec: UploadSpec, val jpeg: ByteArray, val preview: Bitmap)

/**
 * One local review per send. Never sends automatically or saves consent.
 * Each preview is decoded from exactly the JPEG that will be sent; crop
 * changes invalidate consent and make the previous preview unsendable.
 */
@Composable
internal fun UploadReviewDialog(
    store: EvidenceStore,
    paths: List<String>,
    onDismiss: () -> Unit,
    onSend: (List<String>, List<ByteArray>) -> Unit,
) {
    require(paths.size in 1..2 && paths.distinct().size == paths.size)
    var crops by remember(paths) { mutableStateOf(paths.associateWith { UploadCrop() }) }
    var expanded by remember(paths) { mutableStateOf<String?>(null) }
    var prepared by remember(paths) { mutableStateOf<List<PreparedUpload>>(emptyList()) }
    var retry by remember(paths) { mutableIntStateOf(0) }
    val specs = paths.map { UploadSpec(it, crops.getValue(it)) }
    var failure by remember(specs, retry) { mutableStateOf(false) }
    var agree by remember(specs, retry, prepared) { mutableStateOf(false) }
    var submitted by remember(paths) { mutableStateOf(false) }
    val ready = !failure && prepared.map { it.spec } == specs
    LaunchedEffect(store, specs, retry) {
        try {
            // Debounce continuous sliders; leave unchanged images in the in-memory cache.
            delay(200)
            val cached = prepared.associateBy { it.spec }
            val next = specs.map { spec ->
                cached[spec] ?: run {
                    val jpeg = store.uploadCopy(spec.path, spec.crop)
                    val bitmap = withContext(Dispatchers.IO) {
                        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
                            ?: error("无法读取上传预览")
                    }
                    currentCoroutineContext().ensureActive()
                    PreparedUpload(spec, jpeg, bitmap)
                }
            }
            currentCoroutineContext().ensureActive()
            prepared = next
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { failure = true }
    }
    fun edit(path: String, crop: UploadCrop) {
        agree = false
        crops = crops + (path to crop)
    }
    AlertDialog(
        onDismissRequest = { if (!submitted) onDismiss() },
        title = { Text("核对图片并进行 AI 分析") },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 520.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("只发送以下 JPEG 副本和知识点候选。照片元数据已移除，但画面中的姓名、学校等信息仍须自行裁去。一次分析一道题；请核对题面和作答完整。")
                specs.forEachIndexed { index, spec ->
                    Text(if (index == 0) "主图" else "作答过程图", style = MaterialTheme.typography.titleSmall)
                    val item = prepared.firstOrNull { it.spec == spec }
                    if (item != null) {
                        Image(item.preview.asImageBitmap(),
                            contentDescription = "实际上传副本 ${index + 1}",
                            modifier = Modifier.fillMaxWidth().heightIn(max = 260.dp).testTag("upload_preview_$index"),
                            contentScale = ContentScale.Fit)
                    } else if (!failure) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            CircularProgressIndicator(Modifier.size(20.dp))
                            Text("正在本地准备图片…")
                        }
                    }
                    TextButton(enabled = !submitted, onClick = {
                        expanded = if (expanded == spec.path) null else spec.path
                    }, modifier = Modifier.testTag("upload_edit_$index")) {
                        Text(if (expanded == spec.path) "收起调整" else "旋转／裁剪（可选）")
                    }
                    if (expanded == spec.path) {
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(enabled = !submitted, onClick = {
                                edit(spec.path, UploadCrop(rotation = (spec.crop.rotation + 90) % 360))
                            }, modifier = Modifier.testTag("upload_rotate_$index")) { Text("旋转90°") }
                            TextButton(enabled = !submitted, onClick = {
                                edit(spec.path, UploadCrop())
                            }, modifier = Modifier.testTag("upload_reset_$index")) { Text("重置") }
                        }
                        listOf("左" to spec.crop.left, "上" to spec.crop.top, "右" to spec.crop.right, "下" to spec.crop.bottom)
                            .forEachIndexed { edge, (label, value) ->
                                Text("裁$label ${(value * 100).toInt()}%")
                                Slider(value = value, enabled = !submitted, valueRange = 0f..0.45f,
                                    onValueChange = { v ->
                                        // Read latest state, not a captured older crop, for rapid slider changes.
                                        val old = crops.getValue(spec.path)
                                        edit(spec.path, when (edge) {
                                            0 -> old.copy(left = v)
                                            1 -> old.copy(top = v)
                                            2 -> old.copy(right = v)
                                            else -> old.copy(bottom = v)
                                        })
                                    }, modifier = Modifier.testTag("upload_crop_${index}_$edge"))
                            }
                    }
                }
                if (failure) {
                    Text("无法准备上传副本。原图与草稿仍在，请重试或取消后换图。", color = MaterialTheme.colorScheme.error)
                    TextButton(onClick = { agree = false; prepared = emptyList(); retry += 1 },
                        modifier = Modifier.testTag("upload_retry")) { Text("重新准备") }
                }
                Text("AI 可能产生费用。识别结果须由家长核对，不会自动确认入库。")
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = agree, enabled = ready && !submitted, onCheckedChange = { agree = it },
                        modifier = Modifier.testTag("upload_consent"))
                    Text("我是监护人，已核对以上实际副本无个人信息，并了解供应商政策和费用，同意本次发送。")
                }
            }
        },
        confirmButton = {
            TextButton(enabled = ready && agree && !submitted, onClick = {
                val currentSpecs = paths.map { UploadSpec(it, crops.getValue(it)) }
                // Recheck against current state at event time, not just the rendered enabled flag.
                val snapshot = prepared
                if (!submitted && agree && !failure && snapshot.map { it.spec } == currentSpecs) {
                    submitted = true
                    onSend(paths.toList(), snapshot.map { it.jpeg.copyOf() })
                }
            }, modifier = Modifier.testTag("upload_send")) { Text("确认发送") }
        },
        dismissButton = { TextButton(enabled = !submitted, onClick = onDismiss,
            modifier = Modifier.testTag("upload_cancel")) { Text("取消") } },
    )
}
