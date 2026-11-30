package top.haice.errorhunter.claude.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import top.haice.errorhunter.claude.data.ErrorRepository

/** S01 首次建档：昵称 + 五年级固定 + 学期；不需要联网，PIN 默认关闭。 */
@Composable
fun OnboardingScreen(repo: ErrorRepository, onRestore: (() -> Unit)? = null) {
    var nickname by rememberSaveable { mutableStateOf("") }
    var term by rememberSaveable { mutableIntStateOf(1) }
    var busy by rememberSaveable { mutableStateOf(false) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val valid = nickname.trim().isNotEmpty() && nickname.trim().length <= ErrorRepository.MAX_NICKNAME

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .imePadding()
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text("欢迎使用错题猎人", style = MaterialTheme.typography.titleLarge, modifier = Modifier.testTag("onboarding_title"))
        Text(
            "先给孩子建一个档案。这一步不需要联网，信息只保存在这台设备上。",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedTextField(
            value = nickname,
            onValueChange = { nickname = it.take(ErrorRepository.MAX_NICKNAME) },
            label = { Text("孩子的昵称") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().testTag("onboarding_nickname"),
        )
        Text("年级：五年级　教材：苏教版（本版本固定）")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = term == 1, onClick = { term = 1 }, label = { Text("上册") },
                modifier = Modifier.testTag("onboarding_term_1"),
            )
            FilterChip(
                selected = term == 2, onClick = { term = 2 }, label = { Text("下册") },
                modifier = Modifier.testTag("onboarding_term_2"),
            )
        }
        if (term == 2) {
            Text(
                "下册的知识点还没有对照教材核对，录入时可选的知识点会比上册少。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Button(
            onClick = {
                busy = true
                scope.launch {
                    try {
                        repo.createChildIfAbsent(nickname, term)
                    } catch (e: Exception) {
                        error = "建档失败：${e.message}"
                        busy = false
                    }
                }
            },
            enabled = valid && !busy,
            modifier = Modifier.fillMaxWidth().testTag("onboarding_start"),
        ) { Text("开始使用") }
        if (onRestore != null) androidx.compose.material3.TextButton(onClick = onRestore, enabled = !busy, modifier = Modifier.testTag("onboarding_restore")) { Text("已有加密备份？直接恢复") }
    }
}
