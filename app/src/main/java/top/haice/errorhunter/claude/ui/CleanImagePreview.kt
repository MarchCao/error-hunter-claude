package top.haice.errorhunter.claude.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import top.haice.errorhunter.claude.data.CleanImageStore

@Composable
fun CleanImagePreview(store: CleanImageStore, path: String) {
    var bitmap by remember(path) { mutableStateOf<Bitmap?>(null) }
    var loaded by remember(path) { mutableStateOf(false) }
    var expanded by remember(path) { mutableStateOf(false) }
    LaunchedEffect(store, path) {
        bitmap = store.preview(path)
        loaded = true
    }
    val b = bitmap
    if (b != null) {
        Image(b.asImageBitmap(), contentDescription = "独立题图",
            modifier = Modifier.fillMaxWidth().heightIn(max = if (expanded) 700.dp else 320.dp), contentScale = ContentScale.Fit)
        TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "缩小题图" else "放大核对题图") }
    } else Text(if (loaded) "题图缺失或已损坏，请重新导入" else "正在读取题图…")
}
