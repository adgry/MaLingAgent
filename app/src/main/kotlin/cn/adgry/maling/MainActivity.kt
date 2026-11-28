package cn.adgry.maling

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.lifecycle.ViewModelProvider
import cn.adgry.maling.data.AppSettings
import cn.adgry.maling.theme.ColorMode
import cn.adgry.maling.theme.DcTheme
import cn.adgry.maling.theme.ThemePrefs
import cn.adgry.maling.ui.AppRoot
import cn.adgry.maling.ui.components.ImageAnnotateUtils
import cn.adgry.maling.util.ChatDraftBridge
import cn.adgry.maling.util.ChatDraftPayload

class MainActivity : ComponentActivity() {

    private val vm: AppViewModel by lazy(LazyThreadSafetyMode.NONE) {
        ViewModelProvider(this, AppViewModel.FACTORY)[AppViewModel::class.java]
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // SDK 29+ 关闭导航栏对比度强制（edge-to-edge 规范）
        if (Build.VERSION.SDK_INT >= 29) {
            window.isNavigationBarContrastEnforced = false
        }
        if (savedInstanceState == null) {
            handleIncomingIntent(intent)
        }
        setContent {
            val appVm = vm
            val settings by appVm.settings.collectAsState(initial = AppSettings())
            val isRunning by appVm.isRunning.collectAsState()

            // 运行中保持屏幕常亮（可选设置，防止长时间 Agent 执行被熄屏挂起）
            val keepScreenOn = settings.keepScreenOnWhileRunning && isRunning
            DisposableEffect(keepScreenOn) {
                if (keepScreenOn) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
                onDispose {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            }

            DcTheme(
                prefs = ThemePrefs(
                    presetId2 = settings.theme.presetId2,
                    colorMode = runCatching { ColorMode.valueOf(settings.theme.colorMode) }.getOrDefault(ColorMode.SYSTEM),
                    dynamicColor = settings.theme.dynamicColor,
                    amoled = settings.theme.amoled,
                    appFont = settings.theme.appFont,
                    chatFont = settings.theme.chatFont,
                ),
            ) {
                AppRoot(appVm)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        vm.setAppInForeground(true)
    }

    override fun onStop() {
        vm.setAppInForeground(false)
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    /** 解析桌面快捷方式、系统分享与全局划词意图（绝不在主线程读文件） */
    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        if ((intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) return

        // W4-6：桌面长按快捷方式路由
        when (ImageAnnotateUtils.parseShortcutAction(intent.action)) {
            ImageAnnotateUtils.ROUTE_NEW_CHAT -> {
                vm.openSession(null)
                vm.navRequest.value = "chat"
                return
            }
            ImageAnnotateUtils.ROUTE_CAMERA -> {
                ChatDraftBridge.enqueue(ChatDraftPayload(openCamera = true))
                vm.navRequest.value = "chat"
                return
            }
            ImageAnnotateUtils.ROUTE_WORKSPACE -> {
                vm.navRequest.value = "workspace"
                return
            }
            ImageAnnotateUtils.ROUTE_TERMINAL -> {
                vm.navRequest.value = "terminal"
                return
            }
        }

        when (intent.action) {
            Intent.ACTION_SEND -> {
                val text = extractSharedText(intent)
                val uris = LinkedHashSet<String>()
                extractSingleStreamUri(intent)?.let { uris.add(it.toString()) }
                if (uris.isEmpty()) {
                    extractClipDataUris(intent, uris)
                }
                if (text.isNotBlank() || uris.isNotEmpty()) {
                    ChatDraftBridge.enqueue(
                        ChatDraftPayload(
                            text = text,
                            externalUris = uris.toList(),
                        ),
                    )
                    vm.navRequest.value = "chat"
                }
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val text = extractSharedText(intent)
                val uris = LinkedHashSet<String>()
                extractMultipleStreamUris(intent).forEach { uris.add(it.toString()) }
                if (uris.isEmpty()) {
                    extractClipDataUris(intent, uris)
                }
                if (text.isNotBlank() || uris.isNotEmpty()) {
                    ChatDraftBridge.enqueue(
                        ChatDraftPayload(
                            text = text,
                            externalUris = uris.toList(),
                        ),
                    )
                    vm.navRequest.value = "chat"
                }
            }
            Intent.ACTION_PROCESS_TEXT -> {
                val selected = intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString()?.trim().orEmpty()
                if (selected.isNotBlank()) {
                    ChatDraftBridge.enqueue(ChatDraftPayload(text = selected))
                    vm.navRequest.value = "chat"
                }
            }
        }
    }

    private fun extractSharedText(intent: Intent): String {
        val subject = intent.getCharSequenceExtra(Intent.EXTRA_SUBJECT)?.toString()?.trim().orEmpty()
        val extraText = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        return when {
            subject.isNotBlank() && extraText.isNotBlank() && !extraText.contains(subject) -> "$subject\n$extraText"
            extraText.isNotBlank() -> extraText
            else -> subject
        }
    }

    private fun extractSingleStreamUri(intent: Intent): Uri? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(Intent.EXTRA_STREAM)
        }

    private fun extractMultipleStreamUris(intent: Intent): List<Uri> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
        }

    private fun extractClipDataUris(intent: Intent, out: MutableSet<String>) {
        val clip = intent.clipData ?: return
        for (i in 0 until clip.itemCount) {
            clip.getItemAt(i)?.uri?.let { out.add(it.toString()) }
        }
    }
}
