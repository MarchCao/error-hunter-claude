package top.haice.errorhunter.claude.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import top.haice.errorhunter.claude.data.ProxySettingsStore

@Composable
fun ProxySettingsPanel(store: ProxySettingsStore) {
    var url by remember { mutableStateOf("") }
    var token by remember { mutableStateOf("") }
    var policy by remember { mutableStateOf(false) }
    var configured by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(store) {
        try {
            val s = store.load()
            configured = s != null
            url = s?.baseUrl.orEmpty()
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { message = "代理配置无法解密，请清除后重新设置" }
    }
    SectionCard(title = "AI代理（家长）") {
        Text(if (configured) "已保存代理配置（不代表百炼已连通）" else "AI未配置，手工录入不受影响")
        OutlinedTextField(value = url, onValueChange = { url = it }, enabled = !busy,
            label = { Text("代理HTTPS根地址") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = token, onValueChange = { token = it }, enabled = !busy,
            label = { Text("代理访问令牌（不是百炼Key）") }, singleLine = true,
            visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = policy, onCheckedChange = { policy = it }, enabled = !busy)
            Text("已核对百炼地域、儿童数据处理与留存政策及费用，允许配置此代理")
        }
        Button(enabled = !busy && policy && url.isNotBlank() && token.length >= 16, onClick = {
            busy = true
            scope.launch {
                try {
                    store.save(url, token, policy); token = ""; configured = true
                    message = "已加密保存，未发送图片"
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { message = "保存失败，请核对HTTPS地址、令牌及设备安全存储" }
                finally { busy = false }
            }
        }) { Text("保存代理配置") }
        TextButton(enabled = !busy, onClick = {
            busy = true
            scope.launch {
                try { store.clear(); configured = false; url = ""; token = ""; policy = false; message = "AI配置已清除" }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { message = "清除失败，请重试" }
                finally { busy = false }
            }
        }) { Text("清除代理配置") }
        message?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}
