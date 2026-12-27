package dev.iwut.fortress.ui

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import dev.iwut.fortress.data.CourseEntity
import dev.iwut.fortress.data.EncryptedDatabase
import dev.iwut.fortress.security.StrongBoxVault
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class MainActivity : FragmentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE,
        )

        setContent {
            MaterialTheme {
                FortressRoot()
            }
        }
    }
}

@Composable
private fun FortressRoot() {
    val context = LocalContext.current.applicationContext
    var selectedTab by remember { mutableIntStateOf(0) }
    var courses by remember { mutableStateOf<List<CourseEntity>>(emptyList()) }
    var strongBoxActive by remember { mutableStateOf(false) }
    var initError by remember { mutableStateOf<String?>(null) }

    // Initialize StrongBox keystore & SQLCipher off the main thread to avoid UI jank/ANR
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            runCatching {
                val vault = StrongBoxVault(context, requireBiometricAuth = false)
                strongBoxActive = vault.isStrongBoxActive()
                val db = EncryptedDatabase.getInstance(context, vault)
                db.campusDao().getAllCourses()
            }.onSuccess { loaded ->
                courses = loaded
            }.onFailure { err ->
                initError = err.message ?: "安全存储初始化失败"
            }
        }
    }

    val tabs = listOf("课表", "成绩", "考试", "安全")

    Scaffold(
        bottomBar = {
            NavigationBar {
                tabs.forEachIndexed { index, title ->
                    NavigationBarItem(
                        selected = selectedTab == index,
                        onClick = { selectedTab = index },
                        icon = { Text(title.take(1)) },
                        label = { Text(title) },
                    )
                }
            }
        },
    ) { innerPadding ->
        when (selectedTab) {
            0 -> ScheduleGrid(
                courses = courses,
                currentWeek = 1,
                modifier = Modifier.padding(innerPadding),
            )
            3 -> SecurityStatusScreen(
                strongBoxActive = strongBoxActive,
                initError = initError,
                modifier = Modifier.padding(innerPadding),
            )
            else -> Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(tabs[selectedTab], style = MaterialTheme.typography.headlineSmall)
                Text(initError ?: "本地 SQLCipher 加密存储已就绪；请先绑定智慧理工大账号以通过 Rust 核心直连同步。")
            }
        }
    }
}

@Composable
private fun SecurityStatusScreen(
    strongBoxActive: Boolean,
    initError: String?,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("安全与隐私状态", style = MaterialTheme.typography.headlineSmall)
        if (initError != null) {
            Text("• 存储告警：$initError", color = MaterialTheme.colorScheme.error)
        }
        Text("• 硬件密钥库：${if (strongBoxActive) "StrongBox 独立安全芯片" else "TEE 可信执行环境"}")
        Text("• 本地数据库：SQLCipher AES-256 全库加密（禁止云备份与设备迁移）")
        Text("• 协议核心：Rust + rustls + Zeroizing 内存清零（无 WebView）")
        Text("• 遥测与热更新：已彻底移除（零第三方服务器通信）")
        Text("• 界面防窥：FLAG_SECURE 已启用")
    }
}
