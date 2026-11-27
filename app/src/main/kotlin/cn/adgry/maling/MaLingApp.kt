package cn.adgry.maling

import android.app.Application
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import cn.adgry.maling.data.PluginRepo
import cn.adgry.maling.data.SessionRepo
import cn.adgry.maling.data.SettingsRepo
import cn.adgry.maling.data.WorkspaceRepo
import cn.adgry.maling.shell.ShellAccess
import cn.adgry.maling.shell.SshClient
import cn.adgry.maling.tools.BuiltinTools
import cn.adgry.maling.util.CrashHandler

class MaLingApp : Application() {

    companion object { lateinit var instance: MaLingApp }

    lateinit var settingsRepo: SettingsRepo
    lateinit var sessionRepo: SessionRepo
    lateinit var pluginRepo: PluginRepo
    lateinit var workspaceRepo: WorkspaceRepo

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
        seedPlugins()
        seedSkills()
        // 工作区目录 + AXS 服务同步
        // v0.4.7 修"文件消失"：collect 是异步的，冷启动窗口期 WorkspaceConfig.dir 为空 →
        // 工作区漂移到私有目录。先 runBlocking 同步预热（DataStore 首读 ~10ms），再挂异步 collect
        runCatching {
            val first = kotlinx.coroutines.runBlocking {
                kotlinx.coroutines.withTimeoutOrNull(1500) { settingsRepo.settings.first() }
            }
            first?.let {
                cn.adgry.maling.data.WorkspaceConfig.dir = it.workspaceDir
                ShellAccess.axsUrl = it.axsUrl
            }
        }
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            settingsRepo.settings.collect { s ->
                cn.adgry.maling.data.WorkspaceConfig.dir = s.workspaceDir
                ShellAccess.axsUrl = s.axsUrl
                SshClient.config = if (s.sshHost.isNotBlank()) SshClient.SshConfig(s.sshHost, s.sshPort, s.sshUser, s.sshPassword, s.sshKeyPath) else null
            }
        }
    }

    // 首启导入内置插件（assets/plugins/*.json，已存在则跳过）
    private fun seedPlugins() {
        val marker = java.io.File(filesDir, ".builtin_plugins_v1")
        if (marker.exists()) return
        runCatching {
            assets.list("plugins")?.forEach { name ->
                runCatching {
                    val text = assets.open("plugins/" + name).bufferedReader().readText()
                    pluginRepo.installFromText(text)
                }
            }
            marker.writeText("ok")
        }
    }

    // 首启导入内置技能（assets/skills/*.md，独立 marker 可重复导入新技能）
    private fun seedSkills() {
        runCatching {
            val repo = cn.adgry.maling.data.SkillRepo(this)
            assets.list("skills")?.forEach { name ->
                runCatching {
                    val text = assets.open("skills/" + name).bufferedReader().readText()
                    // 同名已装则跳过（用户可能改过）
                    val skillName = Regex("^name:\\s*(.+)$", RegexOption.MULTILINE).find(text)?.groupValues?.get(1)?.trim() ?: return@runCatching
                    if (repo.list().none { it.name == skillName }) repo.install(text)
                }
            }
            // 破甲技能包（assets/skills_pack/*.skill，zip 内含 SKILL.md + references/scripts + .disabled）
            assets.list("skills_pack")?.forEach { name ->
                if (!name.endsWith(".skill", ignoreCase = true)) return@forEach
                runCatching {
                    val expected = name.removeSuffix(".skill")
                    if (repo.list().any { it.name == expected }) return@runCatching
                    val tmp = java.io.File(cacheDir, "seed_" + name)
                    assets.open("skills_pack/$name").use { input ->
                        tmp.outputStream().use { output -> input.copyTo(output) }
                    }
                    repo.installFromZipFile(tmp)
                    tmp.delete()
                }
            }
        }
    }
}
