package cn.adgry.maling

import android.app.Application
import cn.adgry.maling.data.PluginRepo
import cn.adgry.maling.data.SessionRepo
import cn.adgry.maling.data.SettingsRepo
import cn.adgry.maling.data.WorkspaceRepo
import cn.adgry.maling.shell.ShellAccess
import cn.adgry.maling.shell.SshClient
import cn.adgry.maling.tools.BuiltinTools
import cn.adgry.maling.util.CrashHandler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File

class MaLingApp : Application() {

    companion object {
        lateinit var instance: MaLingApp
        val seedReady = CompletableDeferred<Unit>()
        val initialSettingsReady = CompletableDeferred<Unit>()
    }

    lateinit var settingsRepo: SettingsRepo
    lateinit var sessionRepo: SessionRepo
    lateinit var pluginRepo: PluginRepo
    lateinit var workspaceRepo: WorkspaceRepo

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        cn.adgry.maling.util.DebugLog.init(this)
        CrashHandler.install(this)
        instance = this
        settingsRepo = SettingsRepo(this)
        sessionRepo = SessionRepo(this)
        pluginRepo = PluginRepo(this)
        workspaceRepo = WorkspaceRepo(this)
        BuiltinTools.init(this)

        // Wave 20 (#297 P1 #4)：移除主线程 runBlocking 预热，由下方 Dispatchers.IO 协程异步同步工作区/AXS/SSH 配置

        // 后台 IO 线程执行：启动计数（每次冷启动 +1）+ 内置插件/技能预置（不阻塞主线程冷启动）
        appScope.launch {
            try {
                incrementLaunchCount()
                seedPlugins()
                seedSkills()
            } finally {
                seedReady.complete(Unit)
            }
        }

        appScope.launch {
            try {
                settingsRepo.settings.collect { s ->
                    cn.adgry.maling.data.WorkspaceConfig.dir = s.workspaceDir
                    ShellAccess.axsUrl = s.axsUrl
                    SshClient.config = if (s.sshHost.isNotBlank()) SshClient.SshConfig(s.sshHost, s.sshPort, s.sshUser, s.sshPassword, s.sshKeyPath) else null
                    initialSettingsReady.complete(Unit)
                }
            } catch (e: CancellationException) {
                initialSettingsReady.complete(Unit)
                throw e
            } catch (_: Throwable) {
                initialSettingsReady.complete(Unit)
            } finally {
                initialSettingsReady.complete(Unit)
            }
        }
    }

    /** 每次应用冷启动在后台递增一次启动次数（StatsScreen 只读此值） */
    private fun incrementLaunchCount() {
        runCatching {
            val sp = getSharedPreferences("stats", MODE_PRIVATE)
            val next = sp.getInt("launch_count", 0) + 1
            sp.edit().putInt("launch_count", next).apply()
        }
    }

    // 首启导入内置插件（assets/plugins/*.json，已存在则跳过）
    private fun seedPlugins() {
        val marker = File(filesDir, ".builtin_plugins_v1")
        if (marker.exists()) return
        runCatching {
            assets.list("plugins")?.forEach { name ->
                runCatching {
                    val text = assets.open("plugins/$name").bufferedReader().use { it.readText() }
                    pluginRepo.installFromText(text)
                }
            }
            marker.writeText("ok")
        }
    }

    // 按版本 marker 导入内置技能（assets/skills/*.md 与 skills_pack/*.skill，仅版本变更或首次执行）
    private fun seedSkills() {
        val versionStamp = "${BuildConfig.VERSION_CODE}_${BuildConfig.VERSION_NAME}"
        val marker = File(filesDir, ".builtin_skills_seeded")
        if (marker.isFile && runCatching { marker.readText().trim() == versionStamp }.getOrDefault(false)) {
            return
        }
        runCatching {
            val repo = cn.adgry.maling.data.SkillRepo(this)
            val existingNames = repo.list().map { it.name }.toMutableSet()
            assets.list("skills")?.forEach { name ->
                runCatching {
                    val text = assets.open("skills/$name").bufferedReader().use { it.readText() }
                    val skillName = Regex("^name:\\s*(.+)$", RegexOption.MULTILINE).find(text)?.groupValues?.get(1)?.trim() ?: return@runCatching
                    if (existingNames.add(skillName)) repo.install(text)
                }
            }
            assets.list("skills_pack")?.forEach { name ->
                if (!name.endsWith(".skill", ignoreCase = true)) return@forEach
                runCatching {
                    val expected = name.removeSuffix(".skill")
                    if (!existingNames.add(expected)) return@runCatching
                    val tmp = File(cacheDir, "seed_$name")
                    try {
                        assets.open("skills_pack/$name").use { input ->
                            tmp.outputStream().use { output -> input.copyTo(output) }
                        }
                        repo.installFromZipFile(tmp)
                    } finally {
                        tmp.delete()
                    }
                }
            }
            marker.writeText(versionStamp)
        }
    }
}
