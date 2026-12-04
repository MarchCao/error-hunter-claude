package top.haice.errorhunter.claude.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import top.haice.errorhunter.claude.data.EvidenceStore
import top.haice.errorhunter.claude.data.UploadCrop

private data class UploadSpec(val path: String, val crop: UploadCrop)
private class PreparedUpload(val spec: UploadSpec, val jpeg: ByteArray)

/** Full-screen per-image inspection. No network calls; only exact approved JPEGs leave this dialog. */
@Composable
internal fun UploadReviewDialog(
    store: EvidenceStore,
    paths: List<String>,
    onDismiss: () -> Unit,
    onSend: (List<String>, List<ByteArray>, Boolean) -> Unit,
    recentCheck: suspend (List<ByteArray>) -> Boolean = { false },
    pageMode:Boolean=false,
    initialRotation:Int=0,
    familyAuthorized:Boolean=false,
) {
    require(paths.size in 1..2 && paths.distinct().size == paths.size)
    var crops by remember(paths) { mutableStateOf(paths.associateWith { UploadCrop(rotation=initialRotation) }) }
    var prepared by remember(paths) { mutableStateOf<Map<String, PreparedUpload>>(emptyMap()) }
    var reviewed by remember(paths) { mutableStateOf<Map<String, PreparedUpload>>(emptyMap()) }
    var index by remember(paths) { mutableIntStateOf(0) }
    var expanded by remember(paths) { mutableStateOf(false) }
    var rectangleOpen by remember(paths) { mutableStateOf(false) }
    var dragging by remember(paths) { mutableStateOf(false) }
    var retry by remember(paths) { mutableIntStateOf(0) }
    var agree by remember(paths) { mutableStateOf(false) }
    var submitted by remember(paths) { mutableStateOf(false) }
    val path = paths[index]
    val spec = UploadSpec(path, crops.getValue(path))
    val active = prepared[path]?.takeIf { it.spec == spec && !dragging }
    var failure by remember(spec, retry, dragging) { mutableStateOf(false) }
    var preview by remember(spec, retry, dragging, active) { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(store, spec, retry, dragging) {
        if (dragging) return@LaunchedEffect
        try {
            val item = prepared[path]?.takeIf { it.spec == spec }
                ?: PreparedUpload(spec, store.uploadCopy(path, spec.crop))
            currentCoroutineContext().ensureActive()
            prepared = prepared + (path to item)
        } catch (e: CancellationException) { throw e }
        catch (_: OutOfMemoryError) { failure = true }
        catch (_: Exception) { failure = true }
    }
    LaunchedEffect(active, retry) {
        if (active == null) return@LaunchedEffect
        try {
            // Only the visible image is decoded. Keep the actual JPEG resolution
            // for privacy inspection when zooming (at most 2048 pixels on either side).
            val bitmap = withContext(Dispatchers.IO) {
                BitmapFactory.decodeByteArray(active.jpeg, 0, active.jpeg.size,
                    BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 })
                    ?: error("无法读取上传预览")
            }
            currentCoroutineContext().ensureActive()
            preview = bitmap
        } catch (e: CancellationException) { throw e }
        catch (_: OutOfMemoryError) { failure = true }
        catch (_: Exception) { failure = true }
    }
    // Compose/renderer owns the displayed bitmap lifetime. Never recycle a bitmap
    // while a draw can still reference it. Only one active preview is retained.
    val ready = active != null && preview != null && !failure
    // A saved, explicitly approved family proxy replaces the repeated guardian
    // checkbox. Still preview the exact image(s) and require an explicit send.
    LaunchedEffect(active, ready, familyAuthorized) {
        if (familyAuthorized && ready && active != null) reviewed = reviewed + (path to active)
    }
    val allReviewed = paths.all { p ->
        val item = prepared[p]
        item != null && item.spec.crop == crops.getValue(p) && reviewed[p] === item
    }
    val consentOk = familyAuthorized || agree
    val sizeOk = prepared.values.sumOf { it.jpeg.size.toLong() } <= 5L * 1024 * 1024
    // Bind the duplicate check and second confirmation to the exact reviewed byte instances.
    val approved = paths.mapNotNull { reviewed[it] }
    var recent by remember(approved, allReviewed, sizeOk) { mutableStateOf<Boolean?>(null) }
    var recentError by remember(approved, allReviewed, sizeOk) { mutableStateOf(false) }
    var repeatAgree by remember(approved, allReviewed, sizeOk) { mutableStateOf(false) }
    var checkRetry by remember(approved) { mutableIntStateOf(0) }
    LaunchedEffect(approved, allReviewed, sizeOk, checkRetry) {
        if (!allReviewed || !sizeOk) return@LaunchedEffect
        recent = null
        recentError = false
        repeatAgree = false
        try {
            val result = recentCheck(approved.map { it.jpeg })
            currentCoroutineContext().ensureActive()
            recent = result
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { recentError = true }
    }
    fun invalidate(p: String) {
        agree = false
        repeatAgree = false
        recent = null
        reviewed = reviewed - p
        prepared = prepared - p
    }
    fun edit(crop: UploadCrop) {
        invalidate(path)
        crops = crops + (path to crop)
        // Applying an identical crop still invalidates approval and needs new bytes.
        retry += 1
    }
    fun select(i: Int) {
        if (!dragging && !submitted) { index = i; expanded = false }
    }
    // One platform window for both modes. Crop decoding runs in the
    // dialog composition itself, with no overlapping window lifecycle.
    Dialog(onDismissRequest = { if (rectangleOpen) rectangleOpen=false else if (!submitted) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false)) {
        if(rectangleOpen) {
            RectangleCropContent(store,path,crops.getValue(path),onDismiss={rectangleOpen=false},onApply={crop->
                rectangleOpen=false
                edit(crop)
            })
        } else Surface(Modifier.fillMaxSize().safeDrawingPadding()) {
            Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    TextButton(onClick = onDismiss, enabled = !submitted,
                        modifier = Modifier.testTag("upload_cancel")) { Text("取消") }
                    Text("核对上传图片", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    Text("${index + 1}/${paths.size}")
                }
                Text(if(familyAuthorized) (if(pageMode)"仅上传整页预览；AI只找候选错题，需核对。可能收费。" else "仅上传当前单题预览；请裁掉其他题目和个人信息。AI可能收费。") else if(pageMode)"只发送核对后的整页 JPEG，最多识别6个候选错题。请放大检查并裁掉姓名、学校等个人信息。可能收费，不会自动重试。" else "只发送本页实际 JPEG 副本。请放大检查姓名、学校等画面信息，必要时裁剪。一次分析一道题。")
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    paths.forEachIndexed { i, p ->
                        FilterChip(selected = index == i, enabled = !dragging && !submitted,
                            onClick = { select(i) },
                            label = { Text((if (i == 0) "主图" else "作答图") + if (reviewed[p] != null) " ✓" else "") },
                            modifier = Modifier.testTag("upload_page_$i"))
                    }
                }
                Box(Modifier.weight(1f).fillMaxWidth().clipToBounds(), contentAlignment = Alignment.Center) {
                    val bitmap = preview
                    if (ready && bitmap != null) {
                        key(active) { InspectUploadImage(bitmap, index) }
                    } else if (failure) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("图片准备失败或内存不足，原图与草稿保留。", color = MaterialTheme.colorScheme.error)
                            TextButton(onClick = { invalidate(path); retry += 1 },
                                modifier = Modifier.testTag("upload_retry")) { Text("重新准备") }
                        }
                    } else {
                        CircularProgressIndicator()
                    }
                }
                preview?.let { b ->
                    Text("上传副本 ${b.width}×${b.height}px · ${active?.jpeg?.size?.let{(it+1023)/1024}?:0} KB",
                        style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                    if(maxOf(b.width,b.height)>minOf(b.width,b.height)*8L)
                        Text("图片较细长，请确认方向及题干完整；可旋转或重新框选。",style=MaterialTheme.typography.bodySmall)
                }
                Column(Modifier.fillMaxWidth().heightIn(max = 170.dp).verticalScroll(rememberScrollState())) {
                    TextButton(enabled = !submitted, onClick = { if (!dragging) expanded = !expanded },
                        modifier = Modifier.testTag("upload_edit_$index")) {
                        Text(if (expanded) "收起调整" else "旋转／裁剪（可选）")
                    }
                    if (expanded) {
                        TextButton(enabled=!submitted&&!dragging,onClick={rectangleOpen=true},
                            modifier=Modifier.fillMaxWidth().testTag("upload_rectangle_$index")){Text("在完整原图上拖框选题")}
                        Row {
                            TextButton(enabled = !dragging && !submitted, onClick = {
                                val old = crops.getValue(path)
                                // Rotate crop margins along with the image, rather than silently clearing them.
                                edit(UploadCrop(left = old.bottom, top = old.left, right = old.top,
                                    bottom = old.right, rotation = (old.rotation + 90) % 360))
                            }, modifier = Modifier.testTag("upload_rotate_$index")) { Text("旋转90°") }
                            TextButton(enabled = !dragging && !submitted, onClick = { edit(UploadCrop()) },
                                modifier = Modifier.testTag("upload_reset_$index")) { Text("重置") }
                        }
                        val crop = crops.getValue(path)
                        listOf("左" to crop.left, "上" to crop.top, "右" to crop.right, "下" to crop.bottom)
                            .forEachIndexed { edge, (label, value) ->
                                Text("裁$label ${(value * 100).toInt()}%")
                                val opposite=when(edge){0->crop.right;1->crop.bottom;2->crop.left;else->crop.top}
                                val max=(0.975f-opposite).coerceAtLeast(0.000001f)
                                Slider(value = value.coerceAtMost(max), enabled = !submitted, valueRange = 0f..max,
                                    onValueChange = { v ->
                                        dragging = true
                                        val old = crops.getValue(path)
                                        val oppositeNow=when(edge){0->old.right;1->old.bottom;2->old.left;else->old.top}
                                        val bounded=v.coerceIn(0f,(0.975f-oppositeNow).coerceAtLeast(0f))
                                        edit(when (edge) {
                                            0 -> old.copy(left = bounded)
                                            1 -> old.copy(top = bounded)
                                            2 -> old.copy(right = bounded)
                                            else -> old.copy(bottom = bounded)
                                        })
                                    }, onValueChangeFinished = { dragging = false },
                                    modifier = Modifier.testTag("upload_crop_${index}_$edge"))
                            }
                    }
                }
                if (!familyAuthorized || index + 1 < paths.size) Button(enabled = ready && !submitted && !dragging, onClick = {
                    val item = prepared[path]
                    if (item != null && item.spec.crop == crops.getValue(path) && preview != null && !dragging && !failure) {
                        reviewed = reviewed + (path to item)
                        if (index + 1 < paths.size) select(index + 1)
                    }
                }, modifier = Modifier.fillMaxWidth().testTag("upload_review_$index")) {
                    Text(if(familyAuthorized) "下一张" else if (reviewed[path] === active && ready) "本图已核对，可继续检查" else "本图已核对，无个人信息")
                }
                if (!sizeOk) Text("两张图合计超过5MB，请裁剪后再发送。", color = MaterialTheme.colorScheme.error)
                if (!familyAuthorized) Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = agree, enabled = ready && allReviewed && sizeOk && !submitted && !dragging,
                        onCheckedChange = { agree = it; if (!it) repeatAgree = false }, modifier = Modifier.testTag("upload_consent"))
                    Text("我是监护人，同意本次发送并了解供应商政策与费用。")
                }
                if (allReviewed && sizeOk && recent == null) {
                    if (recentError) {
                        Text("无法检查近期发送记录；暂不发送。", color = MaterialTheme.colorScheme.error)
                        TextButton(onClick = { checkRetry++ }) { Text("重试检查") }
                    } else Text("正在检查近期发送记录…")
                }
                if (allReviewed && recent == true) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = repeatAgree, enabled = consentOk && !submitted && !dragging,
                            onCheckedChange = { repeatAgree = it }, modifier = Modifier.testTag("upload_repeat_consent"))
                        Text("同一图片10分钟内已尝试发送，可能再次计费。我确认重新分析。")
                    }
                }
                Button(enabled = ready && allReviewed && sizeOk && consentOk && !submitted && !dragging &&
                    (recent == false || (recent == true && repeatAgree)), onClick = {
                    val snapshot = paths.mapNotNull { prepared[it] }
                    if (!submitted && consentOk && !dragging && !failure && preview != null && snapshot.size == paths.size &&
                        (recent == false || (recent == true && repeatAgree)) && snapshot == approved &&
                        snapshot.sumOf { it.jpeg.size.toLong() } <= 5L * 1024 * 1024 &&
                        snapshot.all { it.spec.crop == crops.getValue(it.spec.path) && reviewed[it.spec.path] === it }) {
                        submitted = true
                        onSend(paths.toList(), snapshot.map { it.jpeg.copyOf() }, recent == true && repeatAgree)
                    }
                }, modifier = Modifier.fillMaxWidth().testTag("upload_send")) { Text(if(familyAuthorized) "开始AI分析" else "确认发送") }
            }
        }
    }
}

@Composable
private fun InspectUploadImage(bitmap: Bitmap, index: Int) {
    var zoom by remember(bitmap) { mutableFloatStateOf(1f) }
    var pan by remember(bitmap) { mutableStateOf(Offset.Zero) }
    BoxWithConstraints(Modifier.fillMaxSize().clipToBounds()) {
        val w = constraints.maxWidth.toFloat()
        val h = constraints.maxHeight.toFloat()
        val fit = minOf(w / bitmap.width, h / bitmap.height)
        val iw = bitmap.width * fit
        val ih = bitmap.height * fit
        fun change(z: Float, p: Offset) {
            zoom = z.coerceIn(1f, 8f)
            val mx = ((iw * zoom - w) / 2).coerceAtLeast(0f)
            val my = ((ih * zoom - h) / 2).coerceAtLeast(0f)
            pan = Offset(p.x.coerceIn(-mx, mx), p.y.coerceIn(-my, my))
        }
        val gesture = rememberTransformableState { scale, move, _ -> change(zoom * scale, pan + move) }
        Image(bitmap.asImageBitmap(), contentDescription = "实际上传副本 ${index + 1}",
            modifier = Modifier.fillMaxSize().testTag("upload_preview_$index")
                .transformable(gesture)
                .graphicsLayer { scaleX = zoom; scaleY = zoom; translationX = pan.x; translationY = pan.y },
            contentScale = ContentScale.Fit)
        Row(Modifier.align(Alignment.BottomEnd), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            FilledTonalButton(onClick = { change(zoom / 1.5f, pan) }) { Text("−") }
            FilledTonalButton(onClick = { change(zoom * 1.5f, pan) },
                modifier = Modifier.testTag("upload_zoom_$index")) { Text("放大") }
            FilledTonalButton(onClick = { change(1f, Offset.Zero) }) { Text("复位") }
        }
    }
}
