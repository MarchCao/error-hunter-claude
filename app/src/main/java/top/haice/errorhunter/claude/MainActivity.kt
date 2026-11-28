package top.haice.errorhunter.claude

import android.graphics.Color as AndroidColor
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.collectAsState
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import kotlinx.coroutines.flow.Flow
import top.haice.errorhunter.claude.data.local.ChildEntity
import top.haice.errorhunter.claude.ui.theme.ErrorHunterTheme
import top.haice.errorhunter.claude.ui.theme.Palette

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        // 状态栏/导航栏统一浅色（图标深色），不随系统暗色变化。
        val light = SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = light, navigationBarStyle = light)
        super.onCreate(savedInstanceState)
        val db = (application as ErrorHunterApp).database
        setContent {
            ErrorHunterTheme {
                C0Screen(childFlow = db.childDao().observeFirst())
            }
        }
    }
}

/** C0 占位页：证明主题、Room、版本信息可用。C1 起替换为首次配置/首页。 */
@Composable
private fun C0Screen(childFlow: Flow<ChildEntity?>) {
    val child by childFlow.collectAsState(initial = null)
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentColor = MaterialTheme.colorScheme.onBackground,
        modifier = Modifier.fillMaxSize(),
    ) { inner ->
        Column(
            modifier = Modifier
                .padding(inner)
                .windowInsetsPadding(WindowInsets.systemBars)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("错题猎人·Claude", style = MaterialTheme.typography.titleLarge)
            Card(colors = CardDefaults.cardColors(containerColor = Color.White)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("C0 技术验证版", style = MaterialTheme.typography.titleMedium)
                    Text("版本 ${BuildConfig.VERSION_NAME} · ${BuildConfig.GIT_SHA}")
                    Text("档案：${child?.nickname ?: "尚未创建"}", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(
                        "品牌色 #%06X".format(Palette.BRAND),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
