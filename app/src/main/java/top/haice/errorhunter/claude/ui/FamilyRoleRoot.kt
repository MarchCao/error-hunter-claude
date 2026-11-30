package top.haice.errorhunter.claude.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import top.haice.errorhunter.claude.AppContainer
import top.haice.errorhunter.claude.data.ParentPinStore
import top.haice.errorhunter.claude.data.local.ChildEntity

@Composable
fun FamilyRoleRoot(container:AppContainer,child:ChildEntity,onRestored:()->Unit) {
    // Do not save a parent authorization to the Activity state bundle. A protected process/Activity
    // restart goes to student mode, with no parent NavHost/back stack composed at all.
    var parent by remember(child.id) { mutableStateOf(!container.parentPin.enabled()) }
    var unlock by remember { mutableStateOf(false) }
    if(parent) MainNavForRole(container,child,onRestored) { parent=false }
    else {
        StudentReviewScreen(container,child) {
            if(container.parentPin.enabled()) unlock=true else parent=true
        }
        BackHandler { /* Back cannot re-enter a disposed parent navigation graph. */ }
    }
    if(unlock&&!parent) {
        var pin by remember { mutableStateOf("") }
        var busy by remember { mutableStateOf(false) }
        var message by remember { mutableStateOf("") }
        val scope=rememberCoroutineScope()
        AlertDialog(onDismissRequest={if(!busy) unlock=false},title={Text("返回家长模式")},text={
            Column {
                OutlinedTextField(pin,{pin=it},label={Text("家长PIN")},singleLine=true,
                    visualTransformation=PasswordVisualTransformation(),enabled=!busy,modifier=Modifier.testTag("parent_unlock_pin"))
                if(message.isNotBlank()) Text(message,color=MaterialTheme.colorScheme.error)
                Text("忘记PIN请保留原设备与数据，不要清除应用数据。")
            }
        },confirmButton={
            TextButton(enabled=!busy&&pin.isNotBlank(),onClick={
                busy=true
                scope.launch {
                    try { if(container.parentPin.verify(pin)) {unlock=false;parent=true} else {pin="";message="PIN错误或已锁定30秒"} }
                    catch(e:CancellationException){throw e}
                    catch(_:Exception){message="无法验证PIN，请保留数据"}
                    finally{busy=false}
                }
            },modifier=Modifier.testTag("parent_unlock_confirm")){Text("解锁")}
        },dismissButton={TextButton(enabled=!busy,onClick={unlock=false}){Text("取消")}})
    }
}

@Composable
fun ParentPinPanel(store:ParentPinStore) {
    var enabled by remember { mutableStateOf(store.enabled()) }
    var old by remember { mutableStateOf("") }
    var new by remember { mutableStateOf("") }
    var again by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    val scope=rememberCoroutineScope()
    SectionCard(title="家长PIN保护") {
        Text(if(enabled) "已开启。进入学生模式或重启后，需要PIN才能访问家长功能。" else "默认关闭。建议开启后再把设备交给孩子。")
        if(enabled) OutlinedTextField(old,{old=it},label={Text("当前PIN")},visualTransformation=PasswordVisualTransformation(),singleLine=true,enabled=!busy)
        OutlinedTextField(new,{new=it},label={Text("新PIN（4～8位数字）")},visualTransformation=PasswordVisualTransformation(),singleLine=true,enabled=!busy)
        OutlinedTextField(again,{again=it},label={Text("再次输入新PIN")},visualTransformation=PasswordVisualTransformation(),singleLine=true,enabled=!busy)
        Button(enabled=!busy&&new==again&&new.length in 4..8,onClick={
            busy=true
            scope.launch {
                try {store.change(old,new);enabled=true;old="";new="";again="";message="PIN已保存"}
                catch(e:CancellationException){throw e}
                catch(_:Exception){message="设置失败：请核对当前PIN或稍后重试"}
                finally{busy=false}
            }
        }){Text(if(enabled)"修改PIN" else "启用PIN")}
        if(enabled) TextButton(enabled=!busy&&old.isNotBlank(),onClick={
            busy=true
            scope.launch {
                try{store.disable(old);enabled=false;old="";new="";again="";message="PIN已关闭"}
                catch(e:CancellationException){throw e}
                catch(_:Exception){message="关闭失败：PIN错误或暂时锁定"}
                finally{busy=false}
            }
        }){Text("关闭PIN")}
        if(message.isNotBlank())Text(message)
    }
}
