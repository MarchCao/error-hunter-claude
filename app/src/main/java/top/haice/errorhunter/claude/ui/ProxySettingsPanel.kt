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
    var advanced by remember { mutableStateOf(false) }
    var deviceId by remember { mutableStateOf<String?>(null) }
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
        Text(if(configured)"家庭AI配置已保存，连接状态可单独检查" else "首次启用家庭AI无需填写地址或密钥")
        if(configured) Button(enabled=!busy,onClick={
            busy=true
            scope.launch{
                try {
                    val settings=store.load()?:error("代理配置不存在")
                    message=top.haice.errorhunter.claude.data.AnalysisClient().checkConnection(settings)
                }catch(e:CancellationException){throw e}
                catch(_:Exception){message="连接检查失败，未发送图片"}
                finally{busy=false}
            }
        },modifier=Modifier.fillMaxWidth()){Text(if(busy)"检查中…" else "测试AI连接（免费）")}
        if(!configured){
            Row(verticalAlignment=Alignment.CenterVertically){
                Checkbox(checked=policy,onCheckedChange={policy=it},enabled=!busy)
                Text("已核对百炼地域、儿童数据处理与留存政策及费用")
            }
            Button(enabled=!busy&&policy,onClick={
                busy=true
                scope.launch{
                    try{
                        val result=store.activateFamily(policy)
                        deviceId=result.deviceId
                        configured=result.status=="active"
                        if(configured)url=store.load()?.baseUrl.orEmpty()
                        message=when(result.status){
                            "active"->"家庭AI已启用，无需其他配置"
                            "pending"->"设备授权申请已提交，管理员批准后点击检查授权"
                            "capacity"->"授权名额暂满，请联系管理员"
                            else->"此设备授权已撤销，请联系管理员"
                        }
                    }catch(e:CancellationException){throw e}
                    catch(e:Exception){message=e.message?:"家庭AI连接失败"}
                    finally{busy=false}
                }
            }){Text(if(deviceId==null)"启用家庭AI" else "检查授权")}
            if(!configured)deviceId?.let{Text("设备编号（非密钥）：$it")}
        }
        TextButton(enabled=!busy,onClick={advanced=!advanced}){Text(if(advanced)"收起高级设置" else "高级设置（可选）")}
        if(advanced){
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
        }
        message?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}
