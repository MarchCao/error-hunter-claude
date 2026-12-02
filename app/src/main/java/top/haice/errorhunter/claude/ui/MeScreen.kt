package top.haice.errorhunter.claude.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import top.haice.errorhunter.claude.AppContainer
import top.haice.errorhunter.claude.BuildConfig
import top.haice.errorhunter.claude.data.local.ChildEntity

@Composable
fun MeScreen(container: AppContainer, child: ChildEntity, onTextbooks: () -> Unit, onBackup: () -> Unit) {
    val repo = container.repository
    val confirmed by remember(repo, child.id) { repo.observeConfirmedCount(child.id) }.collectAsState(initial = 0)
    val term = if (child.term == 1) "上册" else "下册"

    Column(
        modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("我的", style = MaterialTheme.typography.titleLarge)
        SectionCard(title = "孩子档案") {
            LabeledValue("昵称", child.nickname, tag = "me_nickname")
            LabeledValue("年级与教材", "五年级 · 苏教版 · $term")
            LabeledValue("已入库错题", "$confirmed 道")
        }
        SectionCard(title = "数据与隐私") {
            Text("作业与错题数据默认保存在设备上。仅家长主动确认后，脱敏副本会发送至配置的百炼代理。")
        }
        androidx.compose.material3.OutlinedButton(onClick = onTextbooks) { Text("我的教材") }
        androidx.compose.material3.OutlinedButton(onClick = onBackup) { Text("加密备份与恢复") }
        ParentPinPanel(container.parentPin)
        ProxySettingsPanel(container.proxySettings)
        SectionCard(title = "版本信息") {
            LabeledValue("版本", "${BuildConfig.VERSION_NAME}（${BuildConfig.VERSION_CODE}）", tag = "me_version")
            LabeledValue("提交", BuildConfig.GIT_SHA.take(12), tag = "me_commit")
            LabeledValue("包名", BuildConfig.APPLICATION_ID, tag = "me_package")
        }
    }
}
