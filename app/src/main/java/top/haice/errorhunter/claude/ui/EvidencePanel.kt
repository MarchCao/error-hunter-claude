package top.haice.errorhunter.claude.ui

import android.graphics.Bitmap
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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import top.haice.errorhunter.claude.data.EvidenceStore

@Composable
fun EvidencePanel(store: EvidenceStore, paths: List<String>, disabled: Boolean,
    onBusy: (Boolean) -> Unit, onPaths: (List<String>) -> Unit,
    initialCapture:String?=null,onCaptureConsumed:()->Unit={}) {
    val scope = rememberCoroutineScope()
    var cameraPending by rememberSaveable { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    val latestPaths by rememberUpdatedState(paths)
    val latestOnPaths by rememberUpdatedState(onPaths)
    fun add(path: String) {
        val current=latestPaths
        if (path in current) message = "这张原图已经添加"
        else if (current.size < 2) latestOnPaths(current + path)
        else message = "最多两张原始作答图"
    }
    fun receive(uri: Uri) {
        onBusy(true)
        message = null
        scope.launch {
            try { add(store.importFrom(uri)) }
            catch (e: CancellationException) { throw e }
            catch (_: OutOfMemoryError) { message = "图片过大或内存不足，请换图或重试" }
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
                    catch (_: OutOfMemoryError) { message = "图片过大或内存不足，请换图或重试" }
                    catch (e: Exception) { message = e.message ?: "拍照文件读取失败" }
                    finally { onBusy(false) }
                }
            }
        }
    }

    fun openGallery() {
        try { gallery.launch("image/*") } catch (_:Exception) { message="无法打开相册" }
    }
    fun openCamera() {
        try {
            val name=store.newCameraFile()
            cameraPending=name
            camera.launch(store.cameraUri(name))
        } catch (_:Exception) {
            cameraPending?.let{store.discardCamera(it)}
            cameraPending=null
            message="无法启动系统相机，请使用相册或手工录入"
        }
    }
    // Explicit home action, one-time across Activity recreation and form epochs.
    // Never calls AI or changes upload consent.
    LaunchedEffect(initialCapture,disabled) {
        if(initialCapture!=null && !disabled) {
            onCaptureConsumed()
            if(latestPaths.isEmpty() && cameraPending==null) {
                if(initialCapture=="camera") openCamera()
                else if(initialCapture=="gallery") openGallery()
            }
        }
    }

    SectionCard(title = "原始作答证据（仅家长）") {
        Text("保留原始照片，不会自动作为学生题图或上传。最多两张：主图和作答过程图。")
        paths.forEachIndexed { index, path ->
            Text(if (index == 0) "主图" else "作答过程图", style = MaterialTheme.typography.titleSmall)
            EvidencePreview(store, path)
            TextButton(enabled = !disabled, onClick = {
                onPaths(paths.filterNot { it == path })
            }) { Text("移除") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(enabled = !disabled && paths.size < 2, onClick = {
                openGallery()
            }, modifier = Modifier.testTag("evidence_gallery")) { Text("从相册选图") }
            Button(enabled = !disabled && cameraPending == null && paths.size < 2, onClick = {
                openCamera()
            }, modifier = Modifier.testTag("evidence_camera")) { Text("拍照") }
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
        catch (_: OutOfMemoryError) { bitmap = null }
        catch (_: Exception) { bitmap = null }
        done = true
    }
    val b = bitmap
    if (b != null) Image(b.asImageBitmap(), contentDescription = "家长原始作答图",
        modifier = Modifier.fillMaxWidth().heightIn(max = 280.dp), contentScale = ContentScale.Fit)
    else Text(if (done) "原始作答图缺失或损坏" else "正在读取原图…")
}

