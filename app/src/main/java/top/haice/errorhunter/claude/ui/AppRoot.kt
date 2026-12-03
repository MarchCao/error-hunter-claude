package top.haice.errorhunter.claude.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.Icon
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.haice.errorhunter.claude.AppContainer
import top.haice.errorhunter.claude.data.local.ChildEntity

private sealed interface Boot {
    data object Loading : Boot
    data class Failed(val message: String) : Boot
    data object Ready : Boot
}

private sealed interface ChildState {
    data object Loading : ChildState
    data class Loaded(val child: ChildEntity?) : ChildState
}

object Routes {
    const val HOME = "home"
    const val ERROR_BOOK = "errorbook"
    const val ME = "me"
    const val STUDENT_PDF = "student-pdf"
    const val BATCHES = "print-batches"
    const val TEXTBOOKS = "textbooks"
    const val BACKUP = "backup"
    const val PAGE_INTAKE = "page-intake"
    const val ENTRY = "entry?draftId={draftId}&capture={capture}"
    const val DETAIL = "detail/{questionId}"

    fun entry(draftId: String? = null) = if (draftId == null) "entry" else "entry?draftId=$draftId"
    fun quickEntry(camera:Boolean) = "entry?capture="+if(camera)"camera" else "gallery"
    fun detail(questionId: String) = "detail/$questionId"
}

@Composable
fun AppRoot(container: AppContainer) {
    // 启动时先把知识树写入数据库；资产无效就明确报错，不用空数据假装可用。
    var boot by remember(container) { mutableStateOf<Boot>(Boot.Loading) }
    LaunchedEffect(container) {
        val result: Boot = try {
            withContext(Dispatchers.IO) {
                container.repository.seedKnowledge(container.knowledgeTree)
                container.recoverPendingAnalysisOnce()
                container.repository.pruneUnreferencedCleanImages()
                container.backup.pruneTemporary()
            }
            Boot.Ready
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Boot.Failed("知识点资料加载失败，暂时不能使用：${e.message}")
        }
        boot = result
    }
    val childFlow = remember(container) {
        container.repository.observeChild().map<ChildEntity?, ChildState> { ChildState.Loaded(it) }
    }
    val childState by childFlow.collectAsState(initial = ChildState.Loading)
    var restoreEpoch by remember(container) { mutableStateOf(0) }

    when (val b = boot) {
        Boot.Loading -> Centered { CircularProgressIndicator() }
        is Boot.Failed -> Centered { Text(b.message, color = MaterialTheme.colorScheme.error) }
        Boot.Ready -> when (val c = childState) {
            ChildState.Loading -> Centered { CircularProgressIndicator() }
            is ChildState.Loaded -> {
                val child = c.child
                if (child == null) {
                    var restoring by remember { mutableStateOf(false) }
                    if (restoring) BackupScreen(container, onRestored = { restoreEpoch++; restoring = false }, onBack = { restoring = false })
                    else OnboardingScreen(container.repository, onRestore = { restoring = true })
                } else androidx.compose.runtime.key(child.id, restoreEpoch) { FamilyRoleRoot(container, child, onRestored = { restoreEpoch++ }) }
            }
        }
    }
}

@Composable
private fun Centered(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) { content() }
}

@Composable
internal fun MainNavForRole(container: AppContainer, child: ChildEntity, onRestored: () -> Unit, onStudent: () -> Unit) {
    val nav = rememberNavController()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val entry by nav.currentBackStackEntryAsState()
    val route = entry?.destination?.route
    val showBar = route == Routes.HOME || route == Routes.ERROR_BOOK || route == Routes.ME

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentColor = MaterialTheme.colorScheme.onBackground,
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            if (showBar) {
                NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                    // 只放本版本真正可用的入口；拍照/复习在后续阶段出现，不放灰色假入口。
                    listOf(
                        Triple(Routes.HOME, "首页", "nav_home"),
                        Triple(Routes.ERROR_BOOK, "错题本", "nav_errorbook"),
                        Triple(Routes.ME, "我的", "nav_me"),
                    ).forEach { (r, label, tag) ->
                        NavigationBarItem(
                            selected = route == r,
                            onClick = {
                                if (route != r) {
                                    nav.navigate(r) {
                                        popUpTo(Routes.HOME)
                                        launchSingleTop = true
                                    }
                                }
                            },
                            icon = { Icon(when(r){Routes.HOME->Icons.Filled.Home;Routes.ERROR_BOOK->Icons.Filled.List;else->Icons.Filled.Person}, contentDescription=null) },
                            label = { Text(label) },
                            alwaysShowLabel = true,
                            modifier = Modifier.testTag(tag),
                        )
                    }
                }
            }
        },
    ) { padding ->
        NavHost(
            navController = nav,
            startDestination = Routes.HOME,
            modifier = Modifier.padding(padding),
        ) {
            composable(Routes.HOME) {
                HomeScreen(
                    container = container,
                    child = child,
                    onAdd = { nav.navigate(Routes.entry()) },
                    onQuickCapture = { camera -> nav.navigate(Routes.quickEntry(camera)) },
                    onPageIntake = { nav.navigate(Routes.PAGE_INTAKE) },
                    onOpenRepeated = { nav.navigate(Routes.detail(it)) },
                    onStudent = onStudent,
                    onTextbooks = { nav.navigate(Routes.TEXTBOOKS) },
                    onOpenDraft = { nav.navigate(Routes.entry(it)) },
                    onOpenErrorBook = { nav.navigate(Routes.ERROR_BOOK) { popUpTo(Routes.HOME); launchSingleTop = true } },
                )
            }
            composable(
                Routes.ENTRY,
                arguments = listOf(
                    navArgument("draftId") { type = NavType.StringType; nullable = true; defaultValue = null },
                    navArgument("capture") { type = NavType.StringType; nullable = true; defaultValue = null },
                ),
            ) { backStack ->
                EntryScreen(
                    container = container,
                    child = child,
                    draftId = backStack.arguments?.getString("draftId"),
                    initialCapture = backStack.arguments?.getString("capture"),
                    onBack = { nav.popBackStack() },
                    onConfirmed = { _, no ->
                        nav.navigate(Routes.ERROR_BOOK) { popUpTo(Routes.HOME); launchSingleTop = true }
                        scope.launch { snackbar.showSnackbar("已入库：第 $no 题") }
                    },
                )
            }
            composable(Routes.ERROR_BOOK) {
                ErrorBookScreen(
                    container = container,
                    child = child,
                    onOpen = { nav.navigate(Routes.detail(it)) },
                    onAdd = { nav.navigate(Routes.entry()) },
                    onStudentPdf = { nav.navigate(Routes.STUDENT_PDF) },
                    onBatches = { nav.navigate(Routes.BATCHES) },
                )
            }
            composable(Routes.PAGE_INTAKE) {
                PageIntakeScreen(container,child,onBack={nav.popBackStack()},onSaved={count,duplicates->
                    nav.popBackStack()
                    scope.launch { snackbar.showSnackbar("新增 $count 份草稿，跳过 $duplicates 份相同图片；请逐题核对") }
                })
            }
            composable(Routes.BACKUP) { BackupScreen(container, onRestored = onRestored) { nav.popBackStack() } }
            composable(Routes.TEXTBOOKS) { TextbookScreen(container,child) { nav.popBackStack() } }
            composable(Routes.BATCHES) { PrintBatchScreen(container, child) { nav.popBackStack() } }
            composable(Routes.STUDENT_PDF) {
                StudentPdfScreen(container, child) { nav.popBackStack() }
            }
            composable(
                Routes.DETAIL,
                arguments = listOf(navArgument("questionId") { type = NavType.StringType }),
            ) { backStack ->
                DetailScreen(
                    container = container,
                    questionId = backStack.arguments?.getString("questionId").orEmpty(),
                    onBack = { nav.popBackStack() },
                )
            }
            composable(Routes.ME) { MeScreen(container = container, child = child, onTextbooks = { nav.navigate(Routes.TEXTBOOKS) }, onBackup = { nav.navigate(Routes.BACKUP) }) }
        }
    }
}
