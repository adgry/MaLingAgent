package cn.adgry.maling.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Chat
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.ViewSidebar
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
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
import cn.adgry.maling.m3l.LocalMarkdownLinkHandler
import cn.adgry.maling.ui.components.ImageAnnotateUtils
import cn.adgry.maling.ui.screens.ChatScreen
import cn.adgry.maling.ui.screens.ExtensionsScreen
import cn.adgry.maling.ui.screens.PluginsScreen
import cn.adgry.maling.ui.screens.ProvidersScreen
import cn.adgry.maling.ui.screens.SettingsScreen
import cn.adgry.maling.ui.screens.TerminalScreen
import cn.adgry.maling.ui.screens.WorkspaceScreen
import cn.adgry.maling.util.DebugLog
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNotNull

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
    val supportsSplitPane = ImageAnnotateUtils.supportsSplitPane(cfg.screenWidthDp)
    val isExpanded = supportsSplitPane
    val uiScale = theme.uiScale.takeIf { it in 0.7f..1.6f } ?: 1.0f
    var splitWorkspaceEnabled by rememberSaveable { mutableStateOf(false) }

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
        // Filter out the reset `null` emission so clearing `vm.toast.value = null` never
        // self-cancels `collectLatest` and aborts `snackbar.showSnackbar(...)` (#206 P0 #1).
        vm.toast.filterNotNull().collectLatest { msg ->
            vm.toast.value = null
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(message = msg, duration = SnackbarDuration.Short)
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
    val showSplitToggle = supportsSplitPane && currentRoute == "chat"
    val alwaysShowBottomLabels = cfg.screenWidthDp >= 380 && uiScale <= 1.15f
    val backAction: (() -> Unit)? = if (isImmersiveMode && currentRoute != "chat") {
        { navigateBackToChat() }
    } else {
        null
    }

    val context = LocalContext.current
    val markdownLinkHandler: (String) -> Unit = remember(context) {
        { rawLink: String ->
            val trimmed = rawLink.trim()
            val scheme = runCatching { Uri.parse(trimmed).scheme?.lowercase() }.getOrNull()
            if (scheme == "http" || scheme == "https" || scheme == "mailto") {
                runCatching {
                    context.startActivity(
                        Intent(Intent.ACTION_VIEW, Uri.parse(trimmed))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                }.onFailure {
                    vm.toast.value = "未找到可打开此链接的应用"
                }
            } else {
                vm.toast.value = "已拦截不支持的链接协议"
            }
            Unit
        }
    }

    val density = LocalDensity.current
    CompositionLocalProvider(
        LocalDensity provides Density(density.density, density.fontScale * uiScale),
        LocalMarkdownLinkHandler provides markdownLinkHandler,
    ) {
        Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
            // Single hoisted NavHost inside one adaptive layout shell: switching nav mode / theme /
            // orientation NEVER destroys NavHost or resets the user's current screen/subpage.
            Row(Modifier.fillMaxSize()) {
                if (showRail) {
                    NavigationRail(
                        containerColor = MaterialTheme.colorScheme.background,
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .verticalScroll(rememberScrollState()),
                            horizontalAlignment = Alignment.CenterHorizontally,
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
                            if (showSplitToggle) {
                                HorizontalDivider(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                                )
                                NavigationRailItem(
                                    selected = splitWorkspaceEnabled,
                                    onClick = { splitWorkspaceEnabled = !splitWorkspaceEnabled },
                                    icon = { Icon(Icons.Filled.ViewSidebar, contentDescription = "分屏工作区") },
                                    label = {
                                        Text(
                                            "分屏工作区",
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    },
                                )
                            }
                        }
                    }
                    VerticalDivider(
                        thickness = 0.5.dp,
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
                    )
                }
                Box(Modifier.weight(1f).fillMaxHeight()) {
                    Scaffold(
                        modifier = Modifier.fillMaxSize(),
                        contentWindowInsets = WindowInsets(0, 0, 0, 0),
                        snackbarHost = {
                            // P2-E + #72 P2-2: Anchor Snackbar at the bottom on non-chat routes, with extra
                            // clearance on Workspace so it never overlaps the bottom-right upload FAB.
                            if (currentRoute != "chat") {
                                val bottomPad = if (currentRoute == "workspace") 72.dp else 8.dp
                                SnackbarHost(
                                    hostState = snackbar,
                                    modifier = Modifier
                                        .then(if (showBottomBar) Modifier else Modifier.navigationBarsPadding())
                                        .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = bottomPad),
                                )
                            }
                        },
                        bottomBar = {
                            if (showBottomBar) {
                                Column {
                                    HorizontalDivider(
                                        thickness = 0.5.dp,
                                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
                                    )
                                    NavigationBar(
                                        containerColor = MaterialTheme.colorScheme.background,
                                        tonalElevation = 0.dp,
                                    ) {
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
                            composable("chat") {
                                val splitRatios = ImageAnnotateUtils.computeSplitPaneRatios(
                                    screenWidthDp = cfg.screenWidthDp,
                                    splitEnabled = splitWorkspaceEnabled,
                                )
                                // Keep ChatScreen in the same slot across split toggles so scroll & state persist.
                                Row(Modifier.fillMaxSize()) {
                                    Box(Modifier.weight(splitRatios?.first ?: 1f).fillMaxHeight()) {
                                        ChatScreen(vm)
                                    }
                                    if (splitRatios != null) {
                                        VerticalDivider(
                                            thickness = 1.dp,
                                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f),
                                        )
                                        Box(Modifier.weight(splitRatios.second).fillMaxHeight()) {
                                            WorkspaceScreen(vm, onBack = { splitWorkspaceEnabled = false })
                                        }
                                    }
                                }
                            }
                            composable("workspace") { WorkspaceScreen(vm, onBack = backAction) }
                            composable("providers") { ProvidersScreen(vm, onBack = backAction) }
                            composable("plugins") { PluginsScreen(vm, onBack = backAction) }
                            composable("extensions") { ExtensionsScreen(vm, onBack = backAction) }
                            composable("settings") { SettingsScreen(vm, onBack = backAction) }
                            composable("terminal") { TerminalScreen(vm) }
                        }
                    }

                    // W4-6 + #70 P2 #19: In immersive wide/landscape mode (when NavigationRail is hidden),
                    // tuck a subtle split-pane pill at top-right below TopAppBar so it never covers user bubbles.
                    if (showSplitToggle && !showRail) {
                        val pillShape = RoundedCornerShape(50)
                        Surface(
                            shape = pillShape,
                            color = if (splitWorkspaceEnabled) {
                                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.94f)
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.90f)
                            },
                            border = BorderStroke(
                                1.dp,
                                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f),
                            ),
                            tonalElevation = 2.dp,
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .statusBarsPadding()
                                .padding(top = 58.dp, end = 10.dp)
                                .clip(pillShape)
                                .clickable { splitWorkspaceEnabled = !splitWorkspaceEnabled },
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.ViewSidebar,
                                    contentDescription = "分屏工作区",
                                    tint = if (splitWorkspaceEnabled) {
                                        MaterialTheme.colorScheme.onPrimaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    modifier = Modifier.size(15.dp),
                                )
                                Text(
                                    text = if (splitWorkspaceEnabled) "收起分屏" else "分屏工作区",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (splitWorkspaceEnabled) {
                                        MaterialTheme.colorScheme.onPrimaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                        }
                    }

                    // P2-E: Top-anchored Snackbar overlay ONLY on Chat so it never slices the bottom composer.
                    if (currentRoute == "chat") {
                        SnackbarHost(
                            hostState = snackbar,
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .statusBarsPadding()
                                .padding(top = 60.dp, start = 16.dp, end = 16.dp),
                        )
                    }
                }
            }
        }
    }
}
