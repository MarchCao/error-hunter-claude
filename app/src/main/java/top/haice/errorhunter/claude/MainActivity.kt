package top.haice.errorhunter.claude

import android.graphics.Color as AndroidColor
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import top.haice.errorhunter.claude.ui.AppRoot
import top.haice.errorhunter.claude.ui.theme.ErrorHunterTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        // 状态栏/导航栏统一浅色（图标深色），不随系统暗色变化。
        val light = SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = light, navigationBarStyle = light)
        super.onCreate(savedInstanceState)
        val container = (application as ErrorHunterApp).container
        setContent {
            ErrorHunterTheme {
                AppRoot(container)
            }
        }
    }
}
