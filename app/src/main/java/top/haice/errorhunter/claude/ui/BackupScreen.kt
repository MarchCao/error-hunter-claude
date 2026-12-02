package top.haice.errorhunter.claude.ui

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import top.haice.errorhunter.claude.AppContainer
import top.haice.errorhunter.claude.data.RestorePreview

@Composable
fun BackupScreen(container:AppContainer,onRestored:()->Unit,onBack:()->Unit){
    val scope=rememberCoroutineScope()
    var password by remember{mutableStateOf("")}
    var again by remember{mutableStateOf("")}
    var includeBooks by remember{mutableStateOf(false)}
    var busy by remember{mutableStateOf(false)}
    var msg by remember{mutableStateOf("")}
    var restoreUri by remember{mutableStateOf<Uri?>(null)}
    var plan by remember{mutableStateOf<RestorePreview?>(null)}
    var confirm by remember{mutableStateOf(false)}
    var safetyPassword by remember{mutableStateOf("")}
    var safetyAgain by remember{mutableStateOf("")}
    fun closeConfirm(){confirm=false;safetyPassword="";safetyAgain=""}
    val manager=container.backup
    fun run(action:suspend ()->Unit){
        if(busy)return
        busy=true
        scope.launch{
            try{action()}
            catch(e:CancellationException){throw e}
            catch(_:Exception){msg="操作失败：请核对密码、文件完整性、版本、可用空间或文件权限。原数据库不会因校验失败被清空。"}
            finally{busy=false;password="";again=""}
        }
    }
    val saver=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")){uri->
        if(uri!=null){val secret=password.toCharArray();run{manager.export(uri,secret,includeBooks);msg="加密备份已写入并通过文件回读校验。请保管密码。"}}
    }
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        plan?.discard();plan=null;restoreUri=uri;msg=""
    }
    BackHandler(enabled=busy){ }
    // Staged files are private. Clean promptly on leaving unless an atomic restore is in flight.
    val latestPlan by rememberUpdatedState(plan)
    val latestBusy by rememberUpdatedState(busy)
    DisposableEffect(Unit){onDispose{if(!latestBusy)latestPlan?.discard()}}
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
        TextButton(onClick={plan?.discard();onBack()},enabled=!busy){Text("‹ 返回")}
        Text("加密备份与恢复",style=MaterialTheme.typography.titleLarge)
        Text("包含档案、知识树、错题及原始/干净图、AI记录、复习记录、打印批次快照、教材目录和映射。PDF练习卷可由快照重新生成。不会备份家长PIN、API密钥或代理令牌。")
        SectionCard(title="备份到文件"){
            Row{Checkbox(includeBooks,{includeBooks=it},enabled=!busy);Text("同时备份教材PDF（可选）")}
            OutlinedTextField(password,{password=it},enabled=!busy,label={Text("备份密码（至少8字符）")},singleLine=true,
                visualTransformation=PasswordVisualTransformation(),modifier=Modifier.fillMaxWidth().testTag("backup_password"))
            OutlinedTextField(again,{again=it},enabled=!busy,label={Text("再次输入密码（导出时）")},singleLine=true,
                visualTransformation=PasswordVisualTransformation(),modifier=Modifier.fillMaxWidth())
            Button(enabled=!busy&&password.length in 8..128&&password==again,onClick={
                saver.launch("错题猎人-${java.time.LocalDate.now()}.ehbak")
            },modifier=Modifier.testTag("backup_export")){Text("生成加密备份")}
            Text("忘记密码无法解密；单个备份最多256MB。建议定期保存至可信位置。")
        }
        SectionCard(title="从备份恢复"){
            Text("完整替换，不合并。恢复前自动生成并验证本机加密保底备份；失败则不替换。保底仅保留最近一次，卸载应用会丢失，请仍定期导出外部备份。")
            OutlinedButton(enabled=!busy,onClick={picker.launch(arrayOf("*/*"))}){Text("选择备份文件")}
            manager.safetyBackupUri()?.let{uri->
                OutlinedButton(enabled=!busy,onClick={plan?.discard();plan=null;restoreUri=uri;msg="已选上次恢复前的保底备份"}){Text("找回上次恢复前的数据")}
            }
            if(restoreUri!=null)Text("已选文件，请在上方输入该备份密码。")
            Button(enabled=!busy&&restoreUri!=null&&password.length in 8..128,onClick={
                val uri=checkNotNull(restoreUri);val secret=password.toCharArray()
                plan?.discard();plan=null
                run{plan=manager.inspect(uri,secret);msg="密码及归档校验通过，请核对预览。"}
            },modifier=Modifier.testTag("backup_inspect")){Text("校验并预览")}
            plan?.let{p->
                Text("备份时间：" + (p.backupTime?.let{java.text.DateFormat.getDateTimeInstance().format(java.util.Date(it))} ?: "旧版备份未记录"))
                Text("当前错题（含草稿）：${p.currentQuestions} · 备份错题：${p.questions}")
                if(p.questions<p.currentQuestions)Text("注意：此备份题数少于当前数据，完整替换会移除当前未包含的记录。",color=MaterialTheme.colorScheme.error)
                Text("档案：${p.children} · 教材：${p.books} · 未包含教材PDF：${p.missingBooks}")
                Button(enabled=!busy,onClick={confirm=true},modifier=Modifier.testTag("backup_restore")){Text("确认完整替换")}
                TextButton(enabled=!busy,onClick={p.discard();plan=null;msg="已取消恢复"}){Text("取消预览")}
            }
        }
        if(busy)CircularProgressIndicator()
        if(msg.isNotBlank())Text(msg,modifier=Modifier.testTag("backup_message"))
    }
    if(confirm)AlertDialog(onDismissRequest={closeConfirm()},title={Text("最终确认：替换当前本地数据？")},text={
        Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
            Text("当前档案、错题、复习及批次将被替换。先设置本机保底备份密码（可与原备份相同），请记住密码。已有保底备份将被新快照替换；设备PIN与代理配置保留。")
            OutlinedTextField(safetyPassword,{safetyPassword=it},singleLine=true,label={Text("保底密码（至少8字符）")},
                visualTransformation=PasswordVisualTransformation(),modifier=Modifier.fillMaxWidth().testTag("safety_password"))
            OutlinedTextField(safetyAgain,{safetyAgain=it},singleLine=true,label={Text("再次输入保底密码")},
                visualTransformation=PasswordVisualTransformation(),modifier=Modifier.fillMaxWidth().testTag("safety_password_again"))
        }
    },confirmButton={TextButton(enabled=!busy&&safetyPassword.length in 8..128&&safetyPassword==safetyAgain,onClick={
        val p=plan?:return@TextButton
        val secret=safetyPassword.toCharArray()
        closeConfirm()
        run{manager.restore(p,secret);plan=null;restoreUri=null;msg="恢复完成";onRestored()}
    }){Text("生成保底并替换")}},dismissButton={TextButton(onClick={closeConfirm()}){Text("保留本机数据")}})
}
