# 码灵助手（MaLingAgent）实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 基于 MIT 许可的 `Moirania/DevCodex` 源码，深度重构并交付适配华为 Mate 80（鸿蒙 7.0 + 卓易通 Android 16 容器、无 Shizuku/Root）的专属 Android 应用「码灵助手」（`cn.adgry.maling`），完成全量去痕换标、免 Shizuku 执行链与无障碍截屏改造、应用内 GitHub Releases 更新闭环、安全加固、Android 16 ARM64 同内核模拟器全流程验证，并发布至公开仓库 `https://github.com/adgry/MaLingAgent`。

**Architecture:** 工程独立建立在 `<workspace>`（与原始 APK 隔离），彻底迁移包名至 `cn.adgry.maling` 并剥离 Shizuku/Root/冗余权限。执行层以 `ShellAccess` 统一调度 PRoot Ubuntu → 内嵌 Termux/musl BusyBox → 可选 AXS → 本地工作区沙箱，截屏改走 Android 11+ `MlAccessibilityService.takeScreenshot()`，更新与扩展市场通过集中配置 `AppConfig` 对接 `adgry/MaLingAgent`。

**Tech Stack:** Kotlin 2.4.10, Jetpack Compose (Material 3), AGP 9.4.0, Gradle 9.6.0, JDK 21, Android SDK 37 (`minSdk=26`, `targetSdk=28`), OkHttp 4.12, kotlinx.serialization, JSch 0.2.18, Markwon, TextMate, JUnit 4, Android Emulator (`android-36/google_apis/arm64-v8a`), GitHub CLI (`gh`).

**Spec:** `docs/superpowers/specs/2026-11-26-maling-agent-design.md`

## Global Constraints

- 应用名：`码灵助手`；`applicationId` 与 `namespace` 与 Kotlin/Java 根包：`cn.adgry.maling`。
- 版本：`versionName = "1.0.0"`，`versionCode = 1`；`minSdk = 26`，`targetSdk = 28`，`compileSdk = 37`，仅打包 `arm64-v8a`。
- 公开 GitHub 仓库：`https://github.com/adgry/MaLingAgent`；根目录必须保留上游 MIT `LICENSE` 声明；严禁任何私钥（`*.p12`/`*.jks`/`*.keystore`）、API Key、日志、本地路径或原始 `<upstream-apk>` 进入 Git 提交。
- 全量去痕：最终源码、资源、APK 清单与 DEX 字节码中不得残留 `DevCodex`、`Moirania`、`Shizuku`、`shizuku.rikka.app`、`wechat-reward`、`reward_qrcode`、`qun.qq.com`、`RECORD_AUDIO`。
- 验收必须包含：JVM 单元测试通过、JDK 21 签名 Release APK 构建与 `apksigner`/`aapt2`/`dexdump` 审计通过、Android 16（API 36, `arm64-v8a`，按 Mate 80 `1260×2800` / `480 dpi` 配置、无 Shizuku/Root）模拟器安装/冷启动/UI 巡检/沙箱命令/无障碍截屏/更新检查全流程验证通过。

## Review Focus

1. **异常 GitHub Release 响应与版本号边界**：`tag_name` 带/不带 `v` 前缀、预发布后缀（如 `v1.0.1-rc.1`）、缺省 APK 资产、GitHub API 403 限流或超时 → `AppUpdate` 必须安全解析且返回可读中文错误，不崩溃（由 Task 6 `AppUpdateTest` 覆盖）。
2. **更新包 SHA-256 校验失败与损坏文件处理**：`.sha256` 文件含 `hash  filename` 格式、下载中断或哈希不匹配 → `AppUpdate` 必须拒绝安装并立即删除残损 APK（由 Task 6 `AppUpdateTest` 覆盖）。
3. **容器禁用 `ptrace` / 禁用 `app-data` 执行时的无感降级**：无 Shizuku、无 Root、PRoot 返回 seccomp 失败、外部系统路径无权限 → `ShellAccess` 绝不调用 `su`/Shizuku，按 `PROOT_UBUNTU → TERMUX_EMBED → AXS → LOCAL_SANDBOX` 平滑降级并返回清晰中文提示（由 Task 4 `ShellAccessModeTest` 覆盖）。
4. **无障碍截屏异常与硬件缓冲区防泄漏**：无障碍服务未开启、API < 30 或系统返回 `ERROR_TAKE_SCREENSHOT_*` 错误码 → `MlAccessibilityService.captureScreenshot` 必须释放 `HardwareBuffer` / `Bitmap` 并返回用户可理解的引导提示（由 Task 5 验证并覆盖）。
5. **去痕与隐私防泄漏回归**：包迁移与 UI 改造后可能残留在资源、内置插件/技能 JSON/MD、系统提示词、工作流或未忽略文件中的旧品牌/私密文件 → Task 7 自动化静态与字节码审计强制清零后方可推送 GitHub。

---

### File Structure Map

- **新建 / 集中配置**：
  - `app/src/main/kotlin/cn/adgry/maling/util/AppConfig.kt` — 统一维护应用品牌、仓库地址、更新/市场/扩展 URL、默认工作区目录名与 User-Agent。
  - `app/src/main/res/xml/file_paths.xml` — `FileProvider` 路径白名单（仅暴露 `cache/updates/`）。
  - `app/src/main/assets/maling-logo.png` + `app/src/main/res/mipmap-*/ic_launcher*.png` + `app/src/main/res/drawable/ic_launcher_foreground.xml` — 专属「码灵助手」图标套件。
  - `app/src/test/kotlin/cn/adgry/maling/util/AppUpdateTest.kt` — 版本对比、Release JSON 与 SHA-256 解析/校验测试。
  - `app/src/test/kotlin/cn/adgry/maling/shell/ShellAccessModeTest.kt` — 免 Shizuku 通道优先级、降级与路径映射测试。
  - `app/src/test/kotlin/cn/adgry/maling/agent/PermissionResolverTest.kt` — 权限判定与越界写确认测试。
- **核心重构**：
  - `gradle/libs.versions.toml`, `app/build.gradle.kts`, `app/src/main/AndroidManifest.xml`, `app/src/main/res/xml/accessibility_service_config.xml`
  - `app/src/main/kotlin/cn/adgry/maling/MaLingApp.kt`
  - `app/src/main/kotlin/cn/adgry/maling/shell/ShellAccess.kt`, `PRootUbuntu.kt`, `TermuxRuntime.kt`
  - `app/src/main/kotlin/cn/adgry/maling/service/MlAccessibilityService.kt`
  - `app/src/main/kotlin/cn/adgry/maling/tools/BuiltinTools.kt`, `ExtraTools.kt`, `AdvancedFsTools.kt`, `StaticToolchain.kt`
  - `app/src/main/kotlin/cn/adgry/maling/agent/AgentEngine.kt`
  - `app/src/main/kotlin/cn/adgry/maling/util/AppUpdate.kt`, `CrashHandler.kt`, `DebugLog.kt`
  - `app/src/main/kotlin/cn/adgry/maling/ui/screens/SettingsScreen.kt`, `PluginsScreen.kt`, `ExtensionsScreen.kt`, `TerminalScreen.kt`, `ChatScreen.kt`
  - `.gitignore`, `.github/workflows/build.yml`, `README.md`, `marketplace.json`, `extensions/`
- **删除**：
  - `app/src/main/aidl/ai/devcodex/agent/shell/IShellService.aidl`
  - `app/src/main/kotlin/.../shell/ShellService.kt`
  - `app/src/main/assets/wechat-reward.png`, `app/src/main/assets/lion.png`, `app/src/main/res/drawable/reward_qrcode.png`
  - `app/devcodex-debug.p12`, `build.log`, `release.log`, `.monkeycode/`, `_theme_gen/`

---

### Task 1: 项目初始化、上游 MIT 源码导入与安全基线

**Files:**
- Create: `<workspace>/.gitignore`
- Modify: `<workspace>/app/build.gradle.kts` (配置 JUnit 4 测试依赖与 `ML_KEYSTORE_*` 环境变量签名)
- Create (outside repo): `<external-release-keystore.p12>` (专属发布签名证书，绝不入库)

**Interfaces:**
- Produces: 可在 JDK 21 + Android SDK 37 下干净编译和跑单测的独立 Git 仓库目录 `<workspace>`（保留上游 MIT `LICENSE` 与 `docs/superpowers/`）。

- [ ] **Step 1: 导入上游源码并初始化干净 Git 仓库**
  将 `https://github.com/Moirania/DevCodex` 的源码（不含上游 `.git` 历史、不含 `build.log`/`release.log`/`app/devcodex-debug.p12`/`.monkeycode`/`_theme_gen`）拉入 `<workspace>`，保留已创建的 `docs/superpowers/` 与上游 `LICENSE` 文件，执行 `git init -b main`。

- [ ] **Step 2: 编写严格的 `.gitignore` 并生成独立发布签名证书**
  在 `.gitignore` 中明确忽略 `*.p12`、`*.jks`、`*.keystore`、`local.properties`、`*.apk`、`*.sha256`、`*.log`、`.gradle/`、`build/`、`app/build/`、`.idea/`、`*.hprof`、`.DS_Store`。
  在仓库外路径 `<external-release-keystore.p12>` 使用 `keytool` 生成 2048 位 RSA 发布证书（`CN=MaLingAgent, OU=Personal, O=adgry, C=CN`，alias `maling`），权限设为 `600`。

- [ ] **Step 3: 添加 JVM 单元测试依赖并验证基线编译**
  在 `app/build.gradle.kts` 添加 `testImplementation("junit:junit:4.13.2")` 与 `testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")`，设置 `JAVA_HOME=<JAVA_HOME>`、`ANDROID_HOME=<ANDROID_HOME>`。
  Run: `./gradlew :app:compileDebugKotlin --no-daemon`
  Expected: `BUILD SUCCESSFUL`

- [ ] **Step 4: 提交基线**
  ```bash
  git add -A && git commit -m "chore: import MIT upstream baseline and configure ignore/test setup"
  ```

---

### Task 2: 全量包名迁移、品牌去痕与集中配置 `AppConfig`

**Files:**
- Create: `app/src/main/kotlin/cn/adgry/maling/util/AppConfig.kt`
- Move & Refactor: `app/src/main/kotlin/ai/devcodex/agent/**` → `app/src/main/kotlin/cn/adgry/maling/**`
- Move & Refactor: `app/src/main/java/ai/devcodex/agent/latex/**` → `app/src/main/java/cn/adgry/maling/latex/**`
- Delete: `app/src/main/assets/wechat-reward.png`, `app/src/main/assets/lion.png`, `app/src/main/res/drawable/reward_qrcode.png`
- Modify: `settings.gradle.kts`, `app/build.gradle.kts`, `app/src/main/AndroidManifest.xml`, `app/src/main/res/values/strings.xml`, `app/src/main/res/values/themes.xml`, `marketplace.json`, `extensions/index.json`, `extensions/**`, `app/src/main/assets/plugins/*.json`, `app/src/main/assets/skills/*.md`

**Interfaces:**
- Produces: `object AppConfig` in `cn.adgry.maling.util`:
  - `const val APP_NAME = "码灵助手"`
  - `const val GITHUB_OWNER = "adgry"`
  - `const val GITHUB_REPO = "MaLingAgent"`
  - `const val REPO_URL = "https://github.com/adgry/MaLingAgent"`
  - `const val DOCS_URL = "https://github.com/adgry/MaLingAgent#readme"`
  - `const val ISSUES_URL = "https://github.com/adgry/MaLingAgent/issues"`
  - `const val RELEASE_API_URL = "https://api.github.com/repos/adgry/MaLingAgent/releases/latest"`
  - `const val MARKETPLACE_URL = "https://raw.githubusercontent.com/adgry/MaLingAgent/main/marketplace.json"`
  - `const val EXTENSIONS_INDEX_URL = "https://raw.githubusercontent.com/adgry/MaLingAgent/main/extensions/index.json"`
  - `const val DEFAULT_EXTERNAL_WORKSPACE = "/sdcard/MaLing"`
  - `const val USER_AGENT_PREFIX = "MaLingAgent"`

- [ ] **Step 1: 迁移源码目录与包名并重命名核心类**
  将全部 Kotlin/Java 源码从 `ai.devcodex.agent` 迁至 `cn.adgry.maling`，重命名 `DevCodexApp` → `MaLingApp`、`DcAccessibilityService` → `MlAccessibilityService`、`Theme.DevCodex` → `Theme.MaLing`、`devcodex_settings` → `maling_settings`、`devcodex_prefs` → `maling_prefs`、`devcodex_stats` → `maling_stats`、`.devcodex_ready` → `.maling_ready`、`/sdcard/DevCodex` → `/sdcard/MaLing`、`/data/devcodex` → `/data/maling`。

- [ ] **Step 2: 创建 `AppConfig.kt` 并替换所有硬编码仓库与品牌常量**
  实现 `AppConfig`；同步更新 `app/build.gradle.kts`（`namespace = "cn.adgry.maling"`、`applicationId = "cn.adgry.maling"`、`versionCode = 1`、`versionName = "1.0.0"`、`rootProject.name = "MaLingAgent"`）、`strings.xml`（`app_name = 码灵助手`、`a11y_service_label = 码灵助手无障碍服务`）、`PluginsScreen.kt`、`ExtensionsScreen.kt`、`marketplace.json`、`extensions/`、内置 `plugins/*.json`（作者改为 `码灵助手内置`）。

- [ ] **Step 3: 删除赞赏二维码与旧头像资源并验证编译**
  删除 `wechat-reward.png`、`reward_qrcode.png`、`lion.png`。更新引用处（如 `Avatar.kt`、`SettingsScreen.kt`）指向 `maling-logo.png` 并删除赞赏码与 QQ 群代码块。
  Run: `./gradlew :app:compileDebugKotlin --no-daemon`
  Expected: `BUILD SUCCESSFUL`（若 `maling-logo.png` 尚未生成，先在 Task 3 紧接生成前放占位或同步执行 Task 3）。

- [ ] **Step 4: 提交包名迁移与去痕**
  ```bash
  git add -A && git commit -m "refactor: rebrand to MaLingAgent (cn.adgry.maling) and remove upstream traces"
  ```

---

### Task 3: 设计并生成「码灵助手」专属图标与品牌视觉资产

**Files:**
- Create: `app/src/main/assets/maling-logo.png`
- Replace: `app/src/main/res/mipmap-{mdpi,hdpi,xhdpi,xxhdpi,xxxhdpi}/ic_launcher.png`
- Replace: `app/src/main/res/mipmap-{mdpi,hdpi,xhdpi,xxhdpi,xxxhdpi}/ic_launcher_round.png`
- Replace: `app/src/main/res/drawable/ic_launcher_foreground.xml`
- Modify: `app/src/main/res/values/colors.xml` (若需要匹配图标背景色)

**Interfaces:**
- Produces: 全分辨率桌面图标（含圆形版本）与 `assets/maling-logo.png`（512×512 PNG）。

- [ ] **Step 1: 使用 `image-generator` 生成「码灵助手」专属高清主图标**
  生成 1024×1024 现代极简科技风 App 图标（深靛蓝渐变底 + 发光青蓝色几何代码括号/灵犀核心徽章，无杂乱小字，在桌面小尺寸清晰辨识），审图确认美观且无文字乱码。

- [ ] **Step 2: 切片生成全部 Android `mipmap-*` 图标与圆形图标及 `assets/maling-logo.png`**
  使用 Python Pillow/ImageMagick 或 `sips` 按 Android 标准尺寸（mdpi 48、hdpi 72、xhdpi 96、xxhdpi 144、xxxhdpi 192）生成 `ic_launcher.png` 与圆角裁切版 `ic_launcher_round.png`，输出 512×512 `app/src/main/assets/maling-logo.png`，同步更新 `ic_launcher_foreground.xml` 矢量前景。

- [ ] **Step 3: 验证资源编译无报错**
  Run: `./gradlew :app:processDebugResources --no-daemon`
  Expected: `BUILD SUCCESSFUL`

- [ ] **Step 4: 提交图标资产**
  ```bash
  git add app/src/main/res app/src/main/assets/maling-logo.png && git commit -m "feat: add custom MaLingAgent launcher icons and brand logo"
  ```

---

### Task 4: 剥离 Shizuku/Root、重构免提权执行链与核心单元测试

**Files:**
- Delete: `app/src/main/aidl/ai/devcodex/agent/shell/IShellService.aidl`, `app/src/main/kotlin/cn/adgry/maling/shell/ShellService.kt`
- Modify: `gradle/libs.versions.toml`, `app/build.gradle.kts`, `app/src/main/AndroidManifest.xml`, `app/src/main/kotlin/cn/adgry/maling/MaLingApp.kt`
- Modify: `app/src/main/kotlin/cn/adgry/maling/shell/ShellAccess.kt`, `PRootUbuntu.kt`, `TermuxRuntime.kt`, `app/src/main/kotlin/cn/adgry/maling/tools/StaticToolchain.kt`
- Test: `app/src/test/kotlin/cn/adgry/maling/shell/ShellAccessModeTest.kt`, `app/src/test/kotlin/cn/adgry/maling/agent/PermissionResolverTest.kt`

**Interfaces:**
- Produces:
  - `ShellAccess.Mode`: `enum class Mode { PROOT_UBUNTU, TERMUX_EMBED, AXS, LOCAL_SANDBOX }`
  - `ShellAccess.resolveMode(prootReady: Boolean, termuxReady: Boolean, axsUrl: String): Mode`（纯函数便于单测）
  - `ShellAccess.mapToVirtualLinuxPath(raw: String, wsPath: String, termuxHome: String, usrPath: String, filesDir: String): String`
  - `ShellAccess.mapFromVirtualLinuxPath(cmd: String, wsPath: String, termuxHome: String): String`
  - `StaticToolchain.verifySha256(file: File, expectedHex: String): Boolean`

- [ ] **Step 1: 编写失败的单元测试 `ShellAccessModeTest` 与 `PermissionResolverTest`**
  - `ShellAccessModeTest` 断言：
    - `resolveMode(prootReady = true, termuxReady = true, axsUrl = "") == Mode.PROOT_UBUNTU`
    - `resolveMode(prootReady = false, termuxReady = true, axsUrl = "") == Mode.TERMUX_EMBED`
    - `resolveMode(prootReady = false, termuxReady = false, axsUrl = "http://127.0.0.1:8912") == Mode.AXS`
    - `resolveMode(prootReady = false, termuxReady = false, axsUrl = "") == Mode.LOCAL_SANDBOX`
    - 虚拟路径双向映射使用 `/data/maling` 与 `/home/user/workspace`，不含 `devcodex`。
    - `StaticToolchain.verifySha256` 对正确哈希返回 `true`，篡改 1 字节返回 `false`。
  - `PermissionResolverTest` 断言：
    - 默认 `ASK` 下 `HIGH`/`MEDIUM` 风险工具返回 `ASK`，`LOW` 风险工具在工作区内返回 `ALLOW`，越界写（`outsideWorkspaceWrite = true`）返回 `ASK`。
    - `FORBID` 覆盖单工具与全局默认均正确拦截。

- [ ] **Step 2: 运行测试确认失败**
  Run: `./gradlew :app:testDebugUnitTest --no-daemon`
  Expected: FAIL（`resolveMode` / `Mode.PROOT_UBUNTU` / `verifySha256` 尚未实现）

- [ ] **Step 3: 彻底移除 Shizuku 与 Root，重构 `ShellAccess`、`PRootUbuntu`、`TermuxRuntime`、`StaticToolchain`**
  - 从 `libs.versions.toml`、`app/build.gradle.kts` 移除 `shizuku-api` / `shizuku-provider` 并设 `aidl = false`。
  - 从 `AndroidManifest.xml` 移除 `ShizukuProvider`、`moe.shizuku.*`、`RECORD_AUDIO` 及重复的 `POST_NOTIFICATIONS`/`FOREGROUND_SERVICE`。
  - 删除 `IShellService.aidl`、`ShellService.kt` 与 `MaLingApp.kt` 中的 Shizuku 监听。
  - 重构 `ShellAccess.kt`：实现 `Mode` 枚举、`resolveMode(...)`、`exec()`（按 `AXS[若已配] → PRoot Ubuntu → 内嵌 Termux/BusyBox → localExec` 自动降级）、`readFile`/`writeFile`/`listDir`/`delete`（纯 app uid + 明确中文无权限提示，移除 `su` 回退与外部 `am startservice` Termux 强依赖）。
  - 修复 `PRootUbuntu.kt` 中 `PROOT_TMP_DIR` 被二次覆盖为 `cacheDir` 的 Bug，统一设为 `cacheDir/proot-tmp`，移除无用的 `chrootExec`/`rootExecViaSu`。
  - 更新 `StaticToolchain.kt`：`User-Agent` 改为 `MaLingAgent`，实测官方 Python 资产 SHA-256（若下载源有效则固化官方 SHA-256 常量），实现 `verifySha256` 并在解压前校验，失败删除缓存文件并报错。

- [ ] **Step 4: 运行单元测试与编译验证通过**
  Run: `./gradlew :app:testDebugUnitTest :app:compileDebugKotlin --no-daemon`
  Expected: 全部单元测试 PASS，`BUILD SUCCESSFUL`

- [ ] **Step 5: 提交执行层重构**
  ```bash
  git add -A && git commit -m "refactor: remove Shizuku/Root and rebuild Mate 80 sandbox execution chain"
  ```

---

### Task 5: 免 Shizuku 无障碍截屏、提示词适配与 UI/UX 体验优化

**Files:**
- Modify: `app/src/main/res/xml/accessibility_service_config.xml`
- Modify: `app/src/main/kotlin/cn/adgry/maling/service/MlAccessibilityService.kt`
- Modify: `app/src/main/kotlin/cn/adgry/maling/tools/ExtraTools.kt`, `BuiltinTools.kt`, `AdvancedFsTools.kt`
- Modify: `app/src/main/kotlin/cn/adgry/maling/agent/AgentEngine.kt`
- Modify: `app/src/main/kotlin/cn/adgry/maling/ui/screens/SettingsScreen.kt`, `TerminalScreen.kt`, `ChatScreen.kt`, `PluginDocs.kt`

**Interfaces:**
- Consumes: `ShellAccess.Mode`, `AppConfig`
- Produces:
  - `MlAccessibilityService.captureScreenshot(destFile: File): Result<File>`（Android 11+ 原生无障碍截屏，带资源安全释放与错误码中文说明）

- [ ] **Step 1: 实现 Android 11+ 原生无障碍截屏**
  - 在 `res/xml/accessibility_service_config.xml` 添加 `android:canTakeScreenshot="true"`。
  - 在 `MlAccessibilityService.kt` 实现 `suspend fun captureScreenshot(destFile: File): Result<File>`：调用 `takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, ...)`，通过 `Bitmap.wrapHardwareBuffer` 拷贝软件位图保存 PNG，在 `finally` 中确保 `hardwareBuffer.close()` 与 `bitmap.recycle()`；将各 `ERROR_TAKE_SCREENSHOT_*` 错误码映射为清晰中文提示。
  - 在 `ExtraTools.kt` 将 `screenshot_take` 改为调用 `MlAccessibilityService.captureScreenshot(outFile)`，工具描述改为“通过无障碍服务截取当前屏幕（免 Shizuku/Root）”。

- [ ] **Step 2: 适配系统提示词与全部工具描述**
  - 重写 `AgentEngine.kt` 的 `DEFAULT_SYSTEM_PROMPT` 与工具描述（`BuiltinTools`、`ExtraTools`、`AdvancedFsTools`）：以「码灵助手」自称，移除全部 Shizuku/Root 提及，明确指导 AI 优先使用工作区文件、内置 Linux/Termux 沙箱、无障碍服务与 SSH 远程主机；检查 `ExtraTools.apkBuild` 里的 `CN=DevCodex` 替换为 `CN=MaLingAgent`、`calendarAdd` 里的 `DevCodex AI` 替换为 `码灵助手 AI`。

- [ ] **Step 3: 重构设置页与终端页 UX（面向华为 Mate 80 / 卓易通用户）**
  - `SettingsScreen.kt`「工具与权限」页：移除 Shizuku 与 Root 卡片；重做本机执行环境状态区（清晰展示「内置 Ubuntu 沙箱」「内置 Termux/BusyBox」「无障碍读屏与截屏」「SSH 远程主机」「可选 AXS 服务」状态与一键操作）；隐私政策弹窗全部改为「码灵助手」。
  - `TerminalScreen.kt`：更新横幅与 `Mode` 徽章文案，匹配新的 `ShellAccess.Mode`（移除 SHIZUKU/ROOT 分支），展示当前实际生效的沙箱通道。
  - `SettingsScreen.kt`「关于」页：使用 `maling-logo.png`、显示「码灵助手 v1.0.0」、只保留指向 `AppConfig.REPO_URL`/`DOCS_URL`/`ISSUES_URL` 的入口与日志导出按钮，彻底清理微信赞赏码与 QQ 群入口。
  - 体验细节排查：修复设置页入口副标题残留（不再显示“Shizuku · Root”）、确保空状态/错误提示均为清晰中文、工具默认开启状态与风险说明准确。

- [ ] **Step 4: 编译并运行单元测试确认无回归**
  Run: `./gradlew :app:testDebugUnitTest :app:compileDebugKotlin --no-daemon`
  Expected: PASS & `BUILD SUCCESSFUL`

- [ ] **Step 5: 提交无障碍截屏与 UX 适配**
  ```bash
  git add -A && git commit -m "feat: add no-Shizuku accessibility screenshot and polish Mate 80 UX"
  ```

---

### Task 6: 应用内 GitHub Releases 更新闭环、FileProvider 安装与 CI 配置

**Files:**
- Create: `app/src/main/res/xml/file_paths.xml`
- Modify: `app/src/main/AndroidManifest.xml` (添加 `REQUEST_INSTALL_PACKAGES` 与 `FileProvider`)
- Modify: `app/src/main/kotlin/cn/adgry/maling/util/AppUpdate.kt`
- Modify: `app/src/main/kotlin/cn/adgry/maling/ui/screens/SettingsScreen.kt` (在「关于」页接入「检查更新」交互与下载弹窗)
- Modify: `.github/workflows/build.yml`, `README.md`
- Test: `app/src/test/kotlin/cn/adgry/maling/util/AppUpdateTest.kt`

**Interfaces:**
- Consumes: `AppConfig.RELEASE_API_URL`, `AppConfig.USER_AGENT_PREFIX`
- Produces:
  - `AppUpdate.ReleaseInfo(tagName: String, apkUrl: String?, apkName: String?, apkSizeBytes: Long, sha256Url: String?, htmlUrl: String, notes: String)`
  - `sealed interface AppUpdate.CheckResult { data object UpToDate : CheckResult; data class Available(val info: ReleaseInfo) : CheckResult; data class Error(val message: String) : CheckResult }`
  - `AppUpdate.isNewerVersion(remoteTag: String, currentVersion: String): Boolean`
  - `AppUpdate.parseReleaseJson(body: String): ReleaseInfo`
  - `AppUpdate.parseSha256Text(text: String): String?`
  - `AppUpdate.checkLatest(currentVersion: String = BuildConfig.VERSION_NAME): CheckResult`
  - `AppUpdate.downloadApk(context: Context, info: ReleaseInfo, onProgress: (Int) -> Unit): Result<File>`
  - `AppUpdate.createInstallIntent(context: Context, apkFile: File): Intent`

- [ ] **Step 1: 编写失败的单元测试 `AppUpdateTest`**
  覆盖：
  - `isNewerVersion`: `"v1.0.1"` vs `"1.0.0"` (`true`)，`"v1.0.0"` vs `"1.0.0"` (`false`)，`"v0.9.9"` vs `"1.0.0"` (`false`)，`"v1.10.0"` vs `"1.2.0"` (`true`)，`"v1.0.1-beta.1"` vs `"1.0.0"` (`true`)，`"v1.0.0-beta.1"` vs `"1.0.0"` (`false`)，非法/空 tag (`false`)。
  - `parseReleaseJson`: 正确提取 arm64 `.apk`、`size`、对应 `.sha256`、`html_url`、`body`；无 `.apk` 资产时 `apkUrl == null` 但不抛异常。
  - `parseSha256Text`: 解析 `"abcdef...  MaLingAgent-v1.0.1-arm64.apk\n"` 提取 64 位小写 hex；对非法内容返回 `null`。
  - 模拟下载文件 SHA-256 校验失败场景：校验函数返回 `false`。

- [ ] **Step 2: 运行测试确认失败**
  Run: `./gradlew :app:testDebugUnitTest --tests "cn.adgry.maling.util.AppUpdateTest" --no-daemon`
  Expected: FAIL

- [ ] **Step 3: 实现完整 `AppUpdate`、`FileProvider` 配置、关于页检查更新 UI 与 CI**
  - 删除原 `AppUpdate.exportDebugZip` 未脱敏死代码。
  - 实现 `AppUpdate.kt`（含网络超时、403/404 友好提示、流式下载进度、`.sha256` 自动校验与损坏自动清理、`FileProvider` 安装 Intent 构建）。
  - 新增 `res/xml/file_paths.xml`（`<cache-path name="updates" path="updates/" />`），在 `AndroidManifest.xml` 注册 `FileProvider`（`authorities="${applicationId}.fileprovider"`）及 `REQUEST_INSTALL_PACKAGES`。
  - 在 `SettingsScreen.kt`「关于」页接入「检查更新」行与升级弹窗：支持点击检查、显示「已是最新版本」/ 更新日志弹窗 / 下载进度条 / 自动唤起安装 /「浏览器打开 Release」兜底按钮。
  - 更新 `.github/workflows/build.yml`（使用 `ML_KEYSTORE_*`、产出 `MaLingAgent` Release）与 `README.md`（写明「码灵助手」说明、Mate 80 卓易通使用说明、MIT 开源协议与致谢说明）。

- [ ] **Step 4: 运行全量单元测试与编译**
  Run: `./gradlew :app:testDebugUnitTest :app:assembleDebug --no-daemon`
  Expected: 全部测试 PASS，`BUILD SUCCESSFUL`

- [ ] **Step 5: 提交应用内更新闭环**
  ```bash
  git add -A && git commit -m "feat: implement in-app GitHub Releases updater with SHA-256 verification"
  ```

---

### Task 7: 反复查 Bug、安全/去痕全量审计与 Mate 80 同内核（Android 16 ARM64）模拟器实测

**Files:**
- Verify & Fix any bugs discovered during build, static audit, and live emulator testing.

**Interfaces:**
- Consumes: Task 1–6 全部代码与 `<external-release-keystore.p12>`
- Produces: 经过签名校验、全量零残留审计、且在 Android 16 ARM64 Mate-80-profile 模拟器上全流程跑通的正式 Release APK 与 `.sha256`。

- [ ] **Step 1: 源码级去痕与隐私防泄漏全量扫描**
  Run:
  ```bash
  grep -rnIiE "devcodex|moirania|shizuku|wechat-reward|reward_qrcode|qun\.qq\.com" app/src marketplace.json extensions .github README.md
  ```
  Expected: 0 条非预期残留（仅 `LICENSE` 与 `README.md` 开源致谢处允许提及原 MIT 版权声明，代码/资源/界面/清单全部为 0）。同时检查 `git status` 确保无 `.p12`/`.keystore`/`.log`/API Key。

- [ ] **Step 2: 编译签名版 Release APK 并执行 `apksigner` / `aapt2` / `dexdump` 审计**
  使用本地 `<external-release-keystore.p12>` 执行 `./gradlew :app:testDebugUnitTest :app:assembleRelease --no-daemon`。
  对生成的 `app-arm64-v8a-release.apk` 执行：
  - `apksigner verify --verbose --print-certs` → 验证 v2 签名通过、证书为 `CN=MaLingAgent`。
  - `aapt2 dump badging` & `aapt2 dump permissions` → 验证包名 `cn.adgry.maling`、名称 `码灵助手`、版本 `1.0.0`、无 `RECORD_AUDIO`、无 `Shizuku`、无重复权限。
  - `dexdump` 检查 DEX 类与字符串 → 确认无 `Lai/devcodex/`、无 `Lrikka/shizuku/`、无 `Moirania`、无 `qun.qq.com`。

- [ ] **Step 3: 启动 Android 16（API 36, ARM64）Mate 80 规格模拟器并完成全流程实测**
  使用本机已安装的 `android-36/google_apis/arm64-v8a`（对应鸿蒙 7.0 卓易通 Android 16 底层），配置/启动无 Shizuku、无 Root 的模拟器并设分辨率 `1260x2800` / `480 dpi`：
  1. `adb install -r` 安装签名 Release APK，冷启动 `cn.adgry.maling/.MainActivity`，监控 `logcat` 确认零崩溃/零 `ANR`/零 Shizuku 报错。
  2. 通过 `adb exec-out screencap -p` 逐页截图人工核查 UI 视觉与体验：桌面图标与中文名「码灵助手」、聊天主页、终端页、设置页（确认工具与权限页无 Shizuku/Root、关于页无打赏码/QQ 群、检查更新按钮可见）。
  3. 实测内置终端执行命令（如 `uname -a && pwd && ls`），验证免 Shizuku 沙箱初始化、路径映射与命令输出正常；排查任何编码/路径/超时/UI 布局 Bug。
  4. 通过 `adb shell settings put secure enabled_accessibility_services cn.adgry.maling/cn.adgry.maling.service.MlAccessibilityService` 启用无障碍服务，验证 `MlAccessibilityService` 成功连接且无崩溃，验证 Android 16 原生 `takeScreenshot` 路径无报错。
  5. 对实测发现的任何 Bug 或 UX 瑕疵当场修复 → 补充测试 → 重编 Release APK → 复测直到全部干净通过。

- [ ] **Step 4: 提交修复后的最终 Release 代码**
  ```bash
  git add -A && git commit -m "fix: resolve emulator test findings and polish UX"
  ```

---

### Task 8: 创建公开仓库 `adgry/MaLingAgent`、发布 `v1.0.0` 并实测应用内更新链路

**Files:**
- Remote: `https://github.com/adgry/MaLingAgent` (Public) + Release `v1.0.0`

- [ ] **Step 1: 发布前最终隐私与密钥体检**
  核查 `git log --stat` 与 `git ls-files`，确认仓库内零私钥、零个人 API Key、零调试日志、零原版 APK，且保留了 MIT `LICENSE`。

- [ ] **Step 2: 创建公开 GitHub 仓库并推送代码**
  Run:
  ```bash
  gh repo create adgry/MaLingAgent --public --description "码灵助手 — Android 原生 AI Agent（免 Shizuku/Root，适配鸿蒙兼容容器）" --source=. --remote=origin --push
  ```
  Expected: 仓库创建成功且 `main` 分支推送成功。

- [ ] **Step 3: 打 `v1.0.0` 标签并发布首个签名 Release（附 APK + `.sha256`）**
  将签名 Release APK 复制命名为 `MaLingAgent-v1.0.0-arm64-release.apk`，生成 `MaLingAgent-v1.0.0-arm64-release.apk.sha256`：
  ```bash
  git tag v1.0.0 && git push origin v1.0.0
  gh release create v1.0.0 MaLingAgent-v1.0.0-arm64-release.apk MaLingAgent-v1.0.0-arm64-release.apk.sha256 \
    --repo adgry/MaLingAgent --title "码灵助手 v1.0.0" --notes "首个适配华为 Mate 80（鸿蒙 7.0 卓易通免 Shizuku）的专属版本。"
  ```
  Expected: Release `v1.0.0` 公开可访问，`curl https://api.github.com/repos/adgry/MaLingAgent/releases/latest` 返回 `tag_name: "v1.0.0"` 且包含 APK 与 `.sha256` 资产。

- [ ] **Step 4: 在 Android 16 模拟器中终验在线更新与插件/扩展市场联通性**
  在已运行的模拟器里点击「设置 → 关于 → 检查更新」，验证应用直连 `adgry/MaLingAgent` Releases 返回「当前已是最新版本 (v1.0.0)」；同时打开插件市场与扩展页，验证从 `raw.githubusercontent.com/adgry/MaLingAgent/main/...` 拉取成功、无任何旧仓库请求。记录截图并汇总最终交付报告（含本地 APK 路径、Release 链接与真机卓易通安装指引）。
