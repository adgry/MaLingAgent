package cn.adgry.maling.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Chat
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import cn.adgry.maling.AppViewModel
import cn.adgry.maling.data.AppSettings
import cn.adgry.maling.ui.screens.ChatScreen
import cn.adgry.maling.ui.screens.ExtensionsScreen
import cn.adgry.maling.ui.screens.PluginsScreen
import cn.adgry.maling.ui.screens.ProvidersScreen
import cn.adgry.maling.ui.screens.SettingsScreen
import cn.adgry.maling.ui.screens.TerminalScreen
import cn.adgry.maling.ui.screens.WorkspaceScreen
import cn.adgry.maling.util.DebugLog

private data class Tab(val route: String, val label: String, val icon: ImageVector)

@Composable
fun AppRoot(vm: AppViewModel) {
    val tabs = remember {
        listOf(
            Tab("chat", "对话", Icons.Filled.Chat),
            Tab("workspace", "工作区", Icons.Filled.Folder),
            Tab("providers", "提供商", Icons.Filled.AutoAwesome),
            Tab("plugins", "插件", Icons.Filled.Extension),
            Tab("extensions", "扩展", Icons.Filled.Download),
            Tab("settings", "设置", Icons.Filled.Settings),
        )
    }
    val nav = rememberNavController()
    val backStackEntry by nav.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route ?: "chat"
    val currentTabIdx = tabs.indexOfFirst { it.route == currentRoute }

    val snackbar = remember { SnackbarHostState() }
    val settings by vm.settings.collectAsState(initial = AppSettings())
    val theme = settings.theme
    val latestTheme by rememberUpdatedState(theme)

    val cfg = LocalConfiguration.current
    val isExpanded = cfg.screenWidthDp >= 840
    val uiScale = theme.uiScale.takeIf { it in 0.7f..1.6f } ?: 1.0f

    // B3: FLAG_KEEP_SCREEN_ON is managed exclusively in MainActivity.kt to avoid duplicate window mutations.

    fun navigateToRoute(route: String) {
        val activeRoute = nav.currentDestination?.route
        DebugLog.i("Nav", "navigate route=$route fromRoute=$activeRoute")
        if (activeRoute == route) return
        if (nav.popBackStack(route, inclusive = false)) {
            DebugLog.i("Nav", "popped back to $route")
            return
        }
        nav.navigate(route) { launchSingleTop = true }
    }

    fun navigateBackToChat() {
        if (!nav.popBackStack()) {
            navigateToRoute("chat")
        }
    }

    LaunchedEffect(Unit) {
        vm.toast.collect { msg ->
            if (msg != null) {
                vm.toast.value = null
                snackbar.currentSnackbarData?.dismiss()
                snackbar.showSnackbar(message = msg, duration = SnackbarDuration.Short)
            }
        }
    }

    // 页面跳转请求（使用 rememberUpdatedState，避免捕获过期的 theme 状态）
    LaunchedEffect(Unit) {
        vm.navRequest.collect { req ->
            if (req != null) {
                DebugLog.i("Nav", "navRequest=$req route=${nav.currentDestination?.route} navPos=${latestTheme.navPosition}")
                when (req) {
                    "back" -> runCatching {
                        if (!nav.popBackStack()) navigateToRoute("chat")
                    }
                    "terminal" -> runCatching { nav.navigate("terminal") { launchSingleTop = true } }
                    "stats", "about", "skills", "theme", "tools", "prompt", "proxy", "memory", "backup" -> {
                        vm.settingsPageRequest.value = req
                        navigateToRoute("settings")
                    }
                    else -> runCatching { navigateToRoute(req) }
                }
                vm.navRequest.value = null
            }
        }
    }

    LaunchedEffect(Unit) {
        if (vm.activeSession.value == null) {
            vm.sessions.value.firstOrNull()?.let { vm.openSession(it.id) } ?: vm.openSession(null)
        }
    }

    // 导航栏显示规则：
    // - terminal 始终隐藏导航栏，保持全屏终端输入区
    // - immersive 模式仅在 chat 页隐藏导航栏；其它页面显示导航栏并提供顶栏返回，确保插件/扩展始终可达
    val isImmersiveMode = theme.immersive || theme.navPosition == "immersive"
    val showNav = currentRoute != "terminal" && !(isImmersiveMode && currentRoute == "chat")
    val showRail = showNav && (theme.navPosition == "rail" || isExpanded)
    val showBottomBar = showNav && !showRail
    val alwaysShowBottomLabels = cfg.screenWidthDp >= 380 && uiScale <= 1.15f
    val backAction: (() -> Unit)? = if (isImmersiveMode && currentRoute != "chat") {
        { navigateBackToChat() }
    } else {
        null
    }

    val density = LocalDensity.current
    CompositionLocalProvider(
        LocalDensity provides Density(density.density, density.fontScale * uiScale),
    ) {
        Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
            // Single hoisted NavHost inside one adaptive layout shell: switching nav mode / theme /
            // orientation NEVER destroys NavHost or resets the user's current screen/subpage.
            Row(Modifier.fillMaxSize()) {
                if (showRail) {
                    NavigationRail(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    ) {
                        tabs.forEachIndexed { i, t ->
                            NavigationRailItem(
                                selected = currentTabIdx == i,
                                onClick = { navigateToRoute(t.route) },
                                icon = { Icon(t.icon, contentDescription = t.label) },
                                label = {
                                    Text(
                                        t.label,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                            )
                        }
                    }
                }
                Box(Modifier.weight(1f).fillMaxHeight()) {
                    Scaffold(
                        modifier = Modifier.fillMaxSize(),
                        contentWindowInsets = WindowInsets(0, 0, 0, 0),
                        bottomBar = {
                            if (showBottomBar) {
                                NavigationBar {
                                    tabs.forEachIndexed { i, t ->
                                        NavigationBarItem(
                                            selected = currentTabIdx == i,
                                            onClick = { navigateToRoute(t.route) },
                                            alwaysShowLabel = alwaysShowBottomLabels,
                                            icon = { Icon(t.icon, contentDescription = t.label) },
                                            label = {
                                                Text(
                                                    t.label,
                                                    maxLines = 1,
                                                    softWrap = false,
                                                    overflow = TextOverflow.Ellipsis,
                                                    style = MaterialTheme.typography.labelSmall,
                                                )
                                            },
                                        )
                                    }
                                }
                            }
                        },
                    ) { padding ->
                        NavHost(
                            navController = nav,
                            startDestination = "chat",
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(padding)
                                .consumeWindowInsets(padding),
                        ) {
                            composable("chat") { ChatScreen(vm) }
                            composable("workspace") { WorkspaceScreen(vm, onBack = backAction) }
                            composable("providers") { ProvidersScreen(vm, onBack = backAction) }
                            composable("plugins") { PluginsScreen(vm, onBack = backAction) }
                            composable("extensions") { ExtensionsScreen(vm, onBack = backAction) }
                            composable("settings") { SettingsScreen(vm, onBack = backAction) }
                            composable("terminal") { TerminalScreen(vm) }
                        }
                    }

                    // Top-anchored Snackbar overlay: never covers or slices the bottom Chat Input Bar.
                    SnackbarHost(
                        hostState = snackbar,
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .statusBarsPadding()
                            .padding(top = 64.dp, start = 16.dp, end = 16.dp),
                    )
                }
            }
        }
    }
}
