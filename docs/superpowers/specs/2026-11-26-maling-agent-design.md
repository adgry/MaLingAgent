# 码灵助手（MaLingAgent）架构设计规格书

- **日期**：2026-11-26
- **目标设备与运行环境**：华为 Mate 80（HarmonyOS 7.0 + 卓易通 Android 16 ARM64 兼容容器，无 Shizuku / 无 Root）
- **应用显示名**：码灵助手
- **包名（applicationId / Kotlin 根包）**：`cn.adgry.maling`
- **起始版本**：`1.0.0`（`versionCode = 1`）
- **GitHub 仓库**：`https://github.com/adgry/MaLingAgent`（公开仓库）
- **开源合规**：基于 MIT 许可的 `Moirania/DevCodex` 深度重构；代码仓库根目录保留原始 MIT `LICENSE` 声明，应用内所有可见品牌、包名、资源、链接与作者痕迹彻底替换为「码灵助手」专属内容。

---

## 1. 目标与边界

### 1.1 核心目标
1. **免 Shizuku / 免 Root 全功能可用**：完整保留原应用核心能力（多模型对话、深度思考、Markdown/LaTeX/代码高亮、内置 Ubuntu PRoot / Termux 沙箱、Python/Node/编译工具链、SSH 远程执行与端口转发、无障碍自动化与截屏、MCP、HTTP 插件、Skill、角色卡、统计、日历、剪贴板、文件工作区），并针对华为 Mate 80 卓易通容器环境移除不可用的 Shizuku/Root 强依赖，打通免提权替代路径。
2. **彻底专属化去痕**：独立包名 `cn.adgry.maling`、独立专属图标、中文名「码灵助手」、默认工作区 `/sdcard/MaLing`；彻底移除原 `DevCodex`、`Moirania`、微信赞赏码、原作者 QQ 群、原仓库与文档链接。
3. **应用内更新与生态闭环**：应用内「检查更新」对接 `adgry/MaLingAgent` 的 GitHub Releases，支持版本对比、带 SHA-256 校验的 APK 下载与安装唤起（含浏览器下载兜底）；内置插件市场与扩展目录同步托管于 `adgry/MaLingAgent`。
4. **公开仓库零私密泄漏**：任何 API Key、聊天记录、本地调试日志、发布签名密钥库（`.p12`/`.jks`/`.keystore`）严禁进入 Git 历史。
5. **同内核模拟器全流程验证**：在 Android 16（API 36, `arm64-v8a`，与鸿蒙 7.0 卓易通底层一致）、按华为 Mate 80 屏幕参数（`1260×2800` 比例 / 480 dpi）、无 Shizuku/无 Root 的本地 AVD 上跑完安装、UI、沙箱命令、无障碍截屏与更新检查实测，再交付 Release APK 供 Mate 80 真机卓易通验收。

### 1.2 明确非目标
- 不构建纯血鸿蒙原生 `.hap`（ArkTS）工程；纯血鸿蒙本地模拟器不含 Android 运行时且无法运行卓易通，因此模拟器测试锚定 Android 16 ARM64（卓易通同内核）。
- 不保留 Shizuku 或 `su` Root 提权通道代码（避免在华为无 Root/无 Shizuku 设备上产生无效探测与误导提示）。

---

## 2. 品牌重构、目录结构与隐私隔离

### 2.1 包结构与核心标识映射
| 项目 | 上游原值 | 码灵助手新值 |
| :--- | :--- | :--- |
| 应用显示名 | `DevCodex` | `码灵助手` |
| `applicationId` & `namespace` | `ai.devcodex.agent` | `cn.adgry.maling` |
| Kotlin / Java 源码包路径 | `ai/devcodex/agent/...` | `cn/adgry/maling/...` |
| Application 类 | `DevCodexApp` | `MaLingApp` |
| 无障碍服务类 | `DcAccessibilityService` | `MlAccessibilityService` |
| Android 主题名 | `Theme.DevCodex` | `Theme.MaLing` |
| SharedPreferences / DataStore 名 | `devcodex_prefs` / `devcodex_settings` | `maling_prefs` / `maling_settings` |
| 外部默认工作区选项 | `/sdcard/DevCodex` | `/sdcard/MaLing` |
| 沙箱标记与虚拟映射路径 | `.devcodex_ready` / `/data/devcodex` | `.maling_ready` / `/data/maling` |
| HTTP User-Agent | `DevCodex` | `MaLingAgent` |
| 无障碍服务标签 | `DevCodex 智能体无障碍服务` | `码灵助手无障碍服务` |
| 日历事件默认描述/账号标注 | `DevCodex AI` | `码灵助手 AI` |

### 2.2 彻底清理的外部痕迹
- 删除文件：`app/src/main/assets/wechat-reward.png`、`app/src/main/assets/lion.png`、`app/src/main/aidl/.../IShellService.aidl`、`app/src/main/kotlin/.../shell/ShellService.kt`、仓库根目录遗留的 `build.log` / `release.log` / `app/devcodex-debug.p12`。
- 删除 UI 元素与链接：关于页中的微信赞赏二维码弹窗、作者 QQ 群链接（`qun.qq.com`）、所有指向 `Moirania/DevCodex` 的代码库/文档/Issue 链接、所有指向 `shizuku.rikka.app` 的下载链接。
- 替换为你的专属链接：
  - 仓库主页：`https://github.com/adgry/MaLingAgent`
  - 使用文档：`https://github.com/adgry/MaLingAgent#readme`
  - 问题反馈：`https://github.com/adgry/MaLingAgent/issues`
  - Releases 更新接口：`https://api.github.com/repos/adgry/MaLingAgent/releases/latest`
  - 插件市场：`https://raw.githubusercontent.com/adgry/MaLingAgent/main/marketplace.json`
  - 扩展索引：`https://raw.githubusercontent.com/adgry/MaLingAgent/main/extensions/index.json`

### 2.3 专属图标设计
- 使用内置矢量/图像生成工具为「码灵助手」设计一套现代极简风格图标（深蓝紫/青光科技质感 + 灵动代码符号元素），导出并适配：
  - 自适应图标前景/背景及全分辨率 `mipmap-{mdpi,hdpi,xhdpi,xxhdpi,xxxhdpi}/ic_launcher.png` 与 `ic_launcher_round.png`。
  - 关于页与默认 AI 头像资源 `assets/maling-logo.png`（替代原 `lion.png`）。

### 2.4 公开仓库隐私与签名密钥管理
- **发布签名密钥**：在本地工作区外（如 `<external-release-keystore.p12>`，或项目外安全目录）生成全新的专属 RSA 2048 发布证书（`CN=MaLingAgent, O=adgry`），通过环境变量 `ML_KEYSTORE_PATH` / `ML_KEYSTORE_PASSWORD` / `ML_KEY_ALIAS` / `ML_KEY_PASSWORD` 注入 `app/build.gradle.kts`；Debug 构建使用自动生成的临时/本地 debug keystore，不提交私有发布密钥。
- **`.gitignore` 强制隔离**：屏蔽 `*.p12`、`*.jks`、`*.keystore`、`local.properties`、`*.apk`、`*.sha256`、`*.log`、`.idea/`、`build/`、`.gradle/`。
- **提交前红线检查**：在首次 `git push` 到 `adgry/MaLingAgent` 前，执行密钥与隐私信息扫描，确认不含个人 token、API Key、本机路径或私钥文件。

---

## 3. 华为 Mate 80（鸿蒙 7.0 / 卓易通）免 Shizuku 执行架构

### 3.1 移除 Shizuku 与 Root 通道
- `gradle/libs.versions.toml` 与 `app/build.gradle.kts`：移除 `shizuku-api`、`shizuku-provider` 依赖，关闭 `buildFeatures.aidl = false`。
- `AndroidManifest.xml`：移除 `rikka.shizuku.ShizukuProvider`、`moe.shizuku.manager.permission.API_V23` 及 `moe.shizuku.client.V3_SUPPORT` meta-data。
- `MaLingApp.onCreate()`：移除所有 `Shizuku.add*Listener` 与 `ShellAccess.bindShizukuService()`。
- `SettingsScreen`（「工具与权限」页）：移除 Shizuku 与 Root 配置卡片；将顶部状态概览聚焦为本机真正可用的四大通道：**内置 Ubuntu 沙箱（PRoot）**、**内置 Termux/BusyBox 引擎**、**无障碍服务（读屏/点击/截屏）**、**SSH 远程主机 / 可选 AXS Bridge**。

### 3.2 免提权统一执行链（`ShellAccess`）
重构 `ShellAccess.Mode` 枚举为：
```kotlin
enum class Mode { PROOT_UBUNTU, TERMUX_EMBED, AXS, LOCAL_SANDBOX }
```

各入口统一策略与降级链路：
1. **`availableMode(ctx)`**：
   - 若 `PRootUbuntu.status(ctx).first` 为真 → `PROOT_UBUNTU`
   - 否则若 `TermuxRuntime.isReady(ctx)` 为真 → `TERMUX_EMBED`
   - 否则若 `axsUrl.isNotBlank()` → `AXS`
   - 否则 → `LOCAL_SANDBOX`
2. **`exec(command)` / `linuxExec(command, cwd)` / `execSandbox(command, timeoutSec)`**：
   - 优先检查用户是否显式配置了 `axsUrl`（供高级用户连接本机/局域网 HTTP shell bridge）。
   - 主路径：**PRoot Ubuntu**（首次按需解压 `assets/ubuntu-rootfs.bin`，带 `probeProot` 进程级探测；若容器 seccomp 禁用 `ptrace` 返回 159/139，立即缓存并自动无缝降级，不再重复撞墙）。
   - 降级 1：**内置 TermuxRuntime**（自带 `termux-bootstrap.zip` + 零依赖静态 `musl busybox`；若容器禁止直接 exec app-data 下 `bash`，自动缓存 `bashBlockedByRom` 并切到 `ld-musl-aarch64.so.1` 加载 `busybox sh` 执行）。
   - 降级 2：**`localExec`**（系统 `/system/bin/sh` + 工作区目录，严格带超时强杀保护）。
   - 修复上游 `PRootUbuntu.kt` 已知缺陷：删除重复覆盖 `PROOT_TMP_DIR` 的行，统一使用 `cacheDir/proot-tmp`；并在 `TermuxRuntime` 的 `repairBootstrap` 中替换所有 `/sdcard/DevCodex` 与 `/data/devcodex` 残留。
3. **文件操作（`readFile` / `writeFile` / `listDir` / `delete`）**：
   - 直接通过应用自身 UID（Java `File` API）读写工作区及容器授权外部目录；彻底删除失败后执行 `su -c ...` 的逻辑。
   - 遇到系统私有/只读路径返回明确中文提示（例如：`无权访问该系统路径（无 Root 环境请优先使用应用工作区或通过文件导入功能）`），不误导 AI 重试提权命令。

### 3.3 免 Shizuku 屏幕截图（`screenshot_take`）
- **根因**：上游 `ExtraTools.screenshotTake` 执行 `ShellAccess.exec("screencap -p ...")`，无 Shizuku/Root 时必失败。
- **新实现**：
  - 在 `MlAccessibilityService` 中新增 `suspend fun captureScreenshot(destFile: File): Result<File>`：
    - 在 Android 11+（`Build.VERSION.SDK_INT >= Build.VERSION_CODES.R`，卓易通 Android 16 为 API 36）调用 `AccessibilityService.takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, TakeScreenshotCallback)`。
    - 在 `onSuccess(result)` 中通过 `Bitmap.wrapHardwareBuffer(result.hardwareBuffer, result.colorSpace)` 转软件 `Bitmap`（`copy(Bitmap.Config.ARGB_8888, false)`）并压缩写入 `destFile`（PNG），及时关闭 `hardwareBuffer` 与回收 `Bitmap` 避免内存泄漏。
    - `onFailure(errorCode)` 按系统错误码返回清晰原因（如截屏过于频繁、安全页面禁止截屏、无障碍未就绪）。
    - 在 `xml/accessibility_service_config.xml` 确认已启用 `android:canTakeScreenshot="true"`（Android 11+ 必需属性）。
  - `ExtraTools.screenshotTake` 优先调用 `MlAccessibilityService.captureScreenshot(...)`；若无障碍未启用，直接返回友好提示引导用户在设置页开启「码灵助手无障碍服务」。

### 3.4 AI 系统提示词与工具描述适配
- 重写 `AgentEngine.kt` 中的 `DEFAULT_SYSTEM_PROMPT` 以及 `BuiltinTools`、`ExtraTools`、`AdvancedFsTools` 描述：
  - 将身份改为「码灵助手」。
  - 明确说明当前运行于免 Root / 免 Shizuku 环境：本地文件默认在工作区操作，代码与命令行优先走内置 Linux/Termux 沙箱或已配置的 SSH 远程主机，屏幕交互与截屏依赖无障碍服务，不建议用户去安装或授权 Shizuku。

---

## 4. 应用内更新与扩展仓库架构

### 4.1 `AppUpdate` 模块设计
- **配置常量**（集中管理在 `cn.adgry.maling.util.AppConfig`）：
  - `GITHUB_OWNER = "adgry"`
  - `GITHUB_REPO = "MaLingAgent"`
  - `RELEASE_API_URL = "https://api.github.com/repos/adgry/MaLingAgent/releases/latest"`
  - `MARKETPLACE_URL = "https://raw.githubusercontent.com/adgry/MaLingAgent/main/marketplace.json"`
  - `EXTENSIONS_INDEX_URL = "https://raw.githubusercontent.com/adgry/MaLingAgent/main/extensions/index.json"`
- **版本检测流程 (`AppUpdate.checkLatest`)**：
  1. 请求 `RELEASE_API_URL`（带 `Accept: application/vnd.github+json` 与 `User-Agent: MaLingAgent/${BuildConfig.VERSION_NAME}`）。
  2. 解析 `tag_name`、`body`（更新说明）、`html_url` 以及 `assets` 中匹配的 `.apk` 下载地址、文件大小和可选的 `.sha256` 校验文件地址。
  3. 通过纯函数 `AppUpdate.isNewerVersion(remoteTag: String, currentVersion: String): Boolean` 做语义化版本比较（支持 `v1.0.1`、`1.0.1-beta.1` 等格式）。
  4. 返回结构化结果：`UpdateCheckResult.UpToDate` / `UpdateCheckResult.UpdateAvailable(info)` / `UpdateCheckResult.Error(message)`。
- **应用内下载与安装流程 (`AppUpdate.downloadApk` + `installApk`)**：
  1. 新增 `FileProvider`（authority = `${applicationId}.fileprovider`，限定仅共享 `cache/updates/` 目录）并在 `AndroidManifest.xml` 中声明 `android.permission.REQUEST_INSTALL_PACKAGES`。
  2. 点击「立即更新」后流式下载 APK 到 `cacheDir/updates/<filename>.apk`，实时回调进度（0–100%）。
  3. 若 Release 附带 `.sha256` 资产，自动拉取期望哈希并与下载文件本地计算的 SHA-256 比对；不匹配则删除损坏/异常文件并报错中断。
  4. 校验通过后，通过 `FileProvider.getUriForFile(...)` 发起 `ACTION_VIEW`（`application/vnd.android.package-archive` + `FLAG_GRANT_READ_URI_PERMISSION`）调起系统/卓易通安装器。
  5. 弹窗始终提供「浏览器打开 Release」备用按钮，确保即便部分容器拦截内部安装 Intent 也能顺畅更新。
- **UI 集成**：在「设置 → 关于」新增「检查更新」条目（显示当前版本 `v1.0.0`、加载状态、发现新版弹窗、下载进度条及错误提示）。

### 4.2 扩展与插件仓库 + CI 工作流
- 仓库根目录托管 `marketplace.json` 与 `extensions/`（同步清洗其中任何 `DevCodex`/`Moirania` 标识与归属文案）。
- `.github/workflows/build.yml` 更新为 `MaLingAgent` 构建流：
  - `push` 到 `main` 或 PR 自动跑 `:app:testDebugUnitTest` 与 `:app:assembleDebug`。
  - 推送 `v*` 标签自动用 Secrets（若已配置）构建签名 arm64 Release APK、生成 `.sha256` 并创建 GitHub Release。

---

## 5. 安全加固与清理项

1. **权限最小化**：
   - 删除未使用的 `android.permission.RECORD_AUDIO`。
   - 删除清单中重复声明的 `POST_NOTIFICATIONS` 与 `FOREGROUND_SERVICE`。
   - 删除 `ShizukuProvider` 及 `moe.shizuku.manager.permission.API_V23`。
   - 仅按需新增应用内更新所需的 `REQUEST_INSTALL_PACKAGES` 与 `FileProvider`。
2. **移除不安全死代码**：
   - 删除上游 `AppUpdate.exportDebugZip`（未脱敏打包原始 `settings.pb` 和聊天记录的死代码）；仅保留已做密钥正则脱敏的 `DebugLog.exportZip`。
3. **静态 Python 完整性校验**：
   - 在 `StaticToolchain.ensurePython` 中为固定版本的 `cpython-3.13.18+20261110-aarch64-unknown-linux-musl-install_only_stripped.tar.gz` 增加 SHA-256 校验（实测官方资产哈希并固化校验，防止经第三方代理镜像下载被篡改）。

---

## 6. 验证与测试计划

### 6.1 自动化单元测试（JVM）
- `AppUpdateTest`：覆盖语义化版本比较（升级/同版本/降级/带 `v` 前缀/预发布标签）、GitHub Release JSON 解析（APK + `.sha256` 提取与缺省处理）、SHA-256 摘要解析与比对。
- `ShellAccessModeTest`：验证免 Shizuku 模式选择与路径/命令降级规则。
- `PermissionResolverTest`：验证默认 `ASK` / `ALLOW` / `FORBID` 及越界写保护行为。

### 6.2 静态与产物审计
- 运行 `./gradlew :app:testDebugUnitTest :app:assembleRelease`（使用本机 JDK 21 + Android SDK 37）。
- 对最终签名 Release APK 执行 `apksigner verify`、`aapt2 dump badging/permissions`、`dexdump` 全量核查：
  - 确认包名为 `cn.adgry.maling`，应用名为 `码灵助手`，签名验证通过；
  - 确认权限列表无 `RECORD_AUDIO`、无 `Shizuku`、无重复项；
  - 确认源码与 DEX 字节码中无 `DevCodex`、`Moirania`、`shizuku`、`wechat-reward`、`qun.qq.com` 残留。

### 6.3 同内核模拟器实机仿真验证（Android 16 API 36, ARM64, Mate 80 规格）
- 基于本机已安装的 `android-36/google_apis/arm64-v8a`（与鸿蒙 7.0 卓易通 Android 16 容器底层一致），配置/启动 Mate 80 屏幕规格（`1260×2800`、`480 dpi`）、无 Root/无 Shizuku 的模拟器：
  1. `adb install` 安装签名版 `MaLingAgent` Release APK，验证冷启动无崩溃（检查 `logcat` 无异常堆栈）。
  2. 截屏验证桌面图标、应用名称「码灵助手」、主聊天界面、终端页、设置页（确认无 Shizuku/Root/打赏码/QQ 群残留）。
  3. 实测内置 Linux / Termux 沙箱命令执行（在终端页或工具路径验证 `uname -a` / `ls` / 沙箱降级机制无异常）。
  4. 开启「码灵助手无障碍服务」，验证 `MlAccessibilityService` 绑定成功、屏幕快照与免 Shizuku 截屏可用。
  5. 实测「设置 → 关于 → 检查更新」联通 `https://api.github.com/repos/adgry/MaLingAgent/releases/latest` 正常返回状态（当前最新或发现新版本），验证插件市场与扩展列表加载成功。
  6. 最终发布 `v1.0.0` 到 `adgry/MaLingAgent` Releases，并把本地 APK 路径提供给你在 Mate 80 真机卓易通上安装终验。
