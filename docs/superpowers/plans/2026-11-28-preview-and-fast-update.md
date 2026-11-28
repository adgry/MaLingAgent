# 码灵助手 v1.2.0 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 为码灵助手新增零重型依赖的全屏多格式文件预览（Word `.docx` / PPT `.pptx` / Excel `.xlsx` & `.csv` / HTML 真实画面 / Markdown / PDF / 图片，覆盖工作区与聊天消息双入口），并重构应用内更新引擎为多源并发竞速 + 4 路 HTTP Range 分片并发 + 断点续传 + 低速自动熔断切源 + 可选应用内代理/自定义镜像。

**Architecture:** 预览层拆分为纯 Kotlin 业务包 `cn.adgry.maling.preview`（基于 JDK `ZipFile` + 防 XXE `DocumentBuilderFactory` 实现 OOXML → 自包含 HTML 转换、HTML 虚拟域路径沙箱拦截、聊天文件引用探测）与 Compose 全屏容器 `FilePreviewDialog`（WebView + M3L + `PdfRenderer` + 安全外部打开）。更新层拆分为 `AppUpdateDownloader`（并发 Range 探速、4 路 4 MiB 分片 `RandomAccessFile` + `.meta.json` 断点续传、10s 低速熔断切源）与 `AppUpdate` 门面（代理构造、版本比对、SHA-256 校验），在 `SettingsScreen` 中呈现实时网速、线路切换与代理/镜像持久化配置。

**Tech Stack:** Kotlin 2.4.10, Jetpack Compose M3, Android WebView / `PdfRenderer`, Markwon / M3L, OkHttp 4.12.0, Kotlinx Serialization / Coroutines, JDK `java.util.zip` & `javax.xml.parsers`, JUnit 4 + `com.sun.net.httpserver.HttpServer`.

**Spec:** `docs/superpowers/specs/2026-11-28-preview-and-fast-update-design.md`

## Global Constraints

- 目标版本：`versionCode = 4`、`versionName = "1.2.0"`，包名 `cn.adgry.maling`，应用名 `码灵助手`，仓库 `adgry/MaLingAgent`。
- 零新增第三方 Gradle 依赖（保留全量离线单 APK 形态，不引入 Apache POI 等重型库）。
- 严格免 Shizuku / 免 Root，适配华为 Mate 80（鸿蒙 7.0 卓易通 Android 16 ARM64 容器）。
- HTML 预览禁用 `allowFileAccess`/`allowContentAccess`/`allowFileAccessFromFileURLs`/`allowUniversalAccessFromFileURLs`，仅通过虚拟源 `https://workspace.maling.local/` 暴露 `workspaceRoot.canonicalFile` 内文件；Office 解析防 XXE、Zip 炸弹与 XSS；外部打开仅使用 `cacheDir/preview_share/`。
- 更新下载公开 API 与自定义镜像强制 `https://`；代理仅支持 `http://host:port` 与 `socks5://host:port`。
- 仓库严禁任何本机路径、私钥、API Key、测试截图或旧上游痕迹入库；Git 提交署名保持 `adgry <adgry@users.noreply.github.com>`。

## Review Focus

1. **损坏/截断/超限/含 XSS 或 XXE 的 Office 文档**：用户可能打开 AI 写坏的 `.docx`/`.xlsx`/`.pptx` 或含恶意 `<script>`/`<!DOCTYPE ...>` 的文件——解析器必须返回友好错误或安全转义文本，绝不崩溃、不触发 XXE/XSS/OOM（由 Task 1 单测覆盖）。
2. **HTML 相对路径包含中文/空格、URL 编码 `..` 穿越或符号链接逃逸**：用户打开带同目录 JS/CSS/图片的 HTML 时，合法中文相对路径必须正常加载，任何 `%2e%2e` 或符号链接逃出 `workspaceRoot` 必须返回 403（由 Task 2 单测覆盖）。
3. **跨分片断点续传遭遇版本切换、文件被篡改或远端不支持 `Range`**：旧版本残留 `.part`/`.meta.json` 不能污染新版本下载；损坏的 `.part` 必须在 SHA-256 校验失败后被清理；返回 `200` 的源必须平滑降级单流而非失败（由 Task 4 单测覆盖）。
4. **低速龟爬源与取消/切换线路并发竞态**：源 1 持续每秒仅吐极少字节（不触发 60s 读超时）时，低速熔断必须在窗口超时后主动中止在途请求并切源续传；用户快速点击「切换线路」或「取消」必须立即中止旧连接且保留已完成分片（由 Task 4 单测覆盖）。
5. **WebView / PdfRenderer 生命周期泄漏与老格式外部打开无承接应用**：退出全屏预览时必须销毁 `WebView` 并关闭 `PdfRenderer`/`ParcelFileDescriptor`；手机未安装 WPS/PDF 查看器时点「用其他应用打开」必须弹出友好 Toast 提示而非 `ActivityNotFoundException` 闪退（由 Task 3 实现与 Task 6 模拟器实测覆盖）。

---

### Task 1: 文件分类与纯 Kotlin Office OOXML 解析器（Word / Excel / CSV / PPT）

**Files:**
- Create: `app/src/main/kotlin/cn/adgry/maling/preview/FilePreviewType.kt`
- Create: `app/src/main/kotlin/cn/adgry/maling/preview/OfficeXmlUtils.kt`
- Create: `app/src/main/kotlin/cn/adgry/maling/preview/DocxToHtmlConverter.kt`
- Create: `app/src/main/kotlin/cn/adgry/maling/preview/SpreadsheetToHtmlConverter.kt`
- Create: `app/src/main/kotlin/cn/adgry/maling/preview/PptxToHtmlConverter.kt`
- Test: `app/src/test/kotlin/cn/adgry/maling/preview/OfficePreviewConvertersTest.kt`

**Interfaces:**
- Consumes: JDK `java.io.File`, `java.util.zip.ZipFile`, `javax.xml.parsers.DocumentBuilderFactory`.
- Produces:
  - `enum class FilePreviewType { HTML, MARKDOWN, DOCX, XLSX, CSV, PPTX, PDF, IMAGE, DIFF, CODE, PLAIN_TEXT, LEGACY_OFFICE, BINARY }`
  - `object FilePreviewClassifier { fun classify(file: File, sampleText: String? = null): FilePreviewType; fun mimeTypeFor(file: File): String; fun badgeLabel(type: FilePreviewType, ext: String): String; fun supportsSourceToggle(type: FilePreviewType): Boolean }`
  - `data class ConvertedHtml(val html: String, val truncated: Boolean = false, val summary: String = "")`
  - `object DocxToHtmlConverter { fun convert(file: File, darkTheme: Boolean = false): Result<ConvertedHtml> }`
  - `object SpreadsheetToHtmlConverter { fun convertXlsx(file: File, darkTheme: Boolean = false): Result<ConvertedHtml>; fun convertCsv(file: File, darkTheme: Boolean = false, delimiter: Char = ','): Result<ConvertedHtml> }`
  - `object PptxToHtmlConverter { fun convert(file: File, darkTheme: Boolean = false): Result<ConvertedHtml> }`

- [ ] **Step 1: 编写失败单测 `OfficePreviewConvertersTest.kt`**
  在测试中用 `ZipOutputStream` 动态构造真实 `.docx`（标题 `Heading1`、粗斜体/颜色文本、无序列表、含 `gridSpan` 合并单元格表格、内嵌 1x1 PNG 图片、以及含 `<script>alert(1)</script>` 文本）、`.xlsx`（2 个 Sheet、共享字符串 `sharedStrings.xml`、数字/Excel 序列日期、合并单元格 `mergeCells`）、`.csv`（带引号/逗号/转义双引号与换行）、`.pptx`（2 页幻灯片、标题/正文/项目符号、内嵌图片、演讲者备注 `notesSlide1.xml`），以及：
  - `classify` 路由断言（确认 `.html`/`.htm`/`.svg` → `HTML` 而非 `CODE`，`.docx` → `DOCX`，`.doc` → `LEGACY_OFFICE`）；
  - XXE `<!DOCTYPE foo [<!ENTITY xxe SYSTEM "file:///etc/passwd">]>` 文档被安全拒绝或忽略；
  - 损坏 ZIP 文件返回 `Result.failure` 含中文提示且不抛出未捕获异常；
  - 超大行数（如 >5000 行 CSV）触发 `truncated = true` 并在输出中包含截断提示。

- [ ] **Step 2: 运行单测确认失败**
  Run: `JAVA_HOME=<JAVA_HOME> ./gradlew :app:testDebugUnitTest --tests "cn.adgry.maling.preview.OfficePreviewConvertersTest" --no-daemon`
  Expected: FAIL（类未定义）。

- [ ] **Step 3: 实现 `FilePreviewType.kt` 与 `OfficeXmlUtils.kt`**
  - `FilePreviewClassifier.classify` 按 Spec §2.2 映射全部扩展名，`mimeTypeFor` 覆盖 Office/HTML/MD/PDF/图片/代码常见 MIME。
  - `OfficeXmlUtils` 实现：
    - `safeReadEntryBytes(zip: ZipFile, entryPath: String, maxBytes: Int): ByteArray?`（按流限额读取，防 Zip 炸弹，拒绝 `..` 路径）；
    - `parseXml(bytes: ByteArray): Document`（配置 `DocumentBuilderFactory` 禁用 `disallow-doctype-decl` 或逐项禁用外部实体/DTD/参数实体与 `isExpandEntityReferences = false`，`isNamespaceAware = true`）；
    - `escapeHtml(text: String): String`；
    - `imageDataUri(entryName: String, bytes: ByteArray): String?`（`png`/`jpg`/`jpeg`/`webp`/`gif`，使用 `java.util.Base64` 编码，单图上限 4 MB）；
    - 共享移动端自适应 CSS 基底（支持 `darkTheme` 亮/暗配色）。

- [ ] **Step 4: 实现 `DocxToHtmlConverter.kt`、`SpreadsheetToHtmlConverter.kt`、`PptxToHtmlConverter.kt`**
  - `DocxToHtmlConverter`：解析 `word/document.xml`、`word/_rels/document.xml.rels`、`word/media/*`，还原段落标题/对齐/列表、`w:rPr`（`b`/`i`/`u`/`strike`/`color`/`sz`）、`w:tbl`（含 `gridSpan`、`vMerge`）与 `a:blip` 内嵌图片（总图片上限 24 MB）；输出静态纯 HTML（无 JS）。
  - `SpreadsheetToHtmlConverter`：
    - `convertXlsx`：解析 `xl/workbook.xml`、`xl/_rels/workbook.xml.rels`、`xl/sharedStrings.xml`、`xl/styles.xml`（识别日期 `numFmtId` 14–22 / 自定义日期格式）、各 `sheet*.xml`（`c`/`v`/`is`/`t`/`s` 与 `mergeCells`），上限 30 个 Sheet、单表 5,000 行 × 100 列；生成带顶部 Sheet 标签栏、冻结表头与轻量纯本地内联切换脚本的 HTML；
    - `convertCsv`：完整 RFC-4180 状态机解析（支持引号内逗号/换行与 `""` 转义、自动处理 UTF-8 BOM、`.tsv` 用 `\t` 分隔），上限 5,000 行 × 100 列。
  - `PptxToHtmlConverter`：解析 `ppt/presentation.xml`（`sldSz` 纵横比与 `sldIdLst` 顺序）、`ppt/_rels/presentation.xml.rels`、每页 `slide*.xml` 与 `_rels/slide*.xml.rels`、`ppt/media/*`、`notesSlides`，上限 120 页；输出卡片式逐页幻灯片流（带页码 `1 / N`、标题/列表/表格/图片与可折叠演讲者备注，无 JS）。

- [ ] **Step 5: 运行单测并提交**
  Run: `JAVA_HOME=<JAVA_HOME> ./gradlew :app:testDebugUnitTest --tests "cn.adgry.maling.preview.OfficePreviewConvertersTest" --no-daemon`
  Expected: 全部 PASS。
  ```bash
  git add app/src/main/kotlin/cn/adgry/maling/preview/ app/src/test/kotlin/cn/adgry/maling/preview/OfficePreviewConvertersTest.kt
  git commit -m "feat: add pure-Kotlin OOXML preview converters for docx, xlsx, csv, and pptx"
  ```

---

### Task 2: HTML 虚拟域沙箱拦截器与聊天工作区文件探测器

**Files:**
- Create: `app/src/main/kotlin/cn/adgry/maling/preview/WorkspaceWebInterceptor.kt`
- Create: `app/src/main/kotlin/cn/adgry/maling/preview/WorkspaceFileDetector.kt`
- Test: `app/src/test/kotlin/cn/adgry/maling/preview/WorkspaceWebInterceptorAndDetectorTest.kt`

**Interfaces:**
- Consumes: `FilePreviewClassifier`, `FilePreviewType`.
- Produces:
  - `object WorkspaceWebInterceptor`:
    - `const val VIRTUAL_HOST = "workspace.maling.local"`
    - `const val VIRTUAL_ORIGIN = "https://workspace.maling.local"`
    - `fun buildVirtualUrl(workspaceRoot: File, targetFile: File): String?`
    - `sealed interface InterceptDecision { data class ServeFile(val file: File, val mimeType: String) : InterceptDecision; data object Forbidden : InterceptDecision; data object NotFound : InterceptDecision; data object PassThrough : InterceptDecision }`
    - `fun decideForHtmlPreview(requestUrl: String, workspaceRoot: File): InterceptDecision`
    - `fun decideForOfflineOfficePreview(requestUrl: String): InterceptDecision`
  - `object WorkspaceFileDetector`:
    - `fun detectInToolCall(toolName: String, argsJson: String, result: String?, workspaceRoot: File, maxCount: Int = 6): List<File>`
    - `fun detectInAssistantText(text: String, workspaceRoot: File, maxCount: Int = 6): List<File>`

- [ ] **Step 1: 编写失败单测 `WorkspaceWebInterceptorAndDetectorTest.kt`**
  - `WorkspaceWebInterceptor` 断言：
    - 同工作区内中文/空格文件名生成 `https://workspace.maling.local/...` 并准确解析回真实文件与正确 MIME（`text/html`、`text/css`、`application/javascript`、`image/png`、`image/svg+xml`）；
    - `../secret.txt`、`%2e%2e/secret.txt`、`%252e%252e/secret.txt`、指向工作区外文件的符号链接均返回 `Forbidden`；
    - `file:///data/...`、`content://...` 返回 `Forbidden`；
    - 合法外部 `https://cdn.example.com/echarts.min.js` 在 HTML 预览返回 `PassThrough`，在 `decideForOfflineOfficePreview` 返回 `Forbidden`（仅放行 `about:` / `data:`）。
  - `WorkspaceFileDetector` 断言：
    - 从 `fs_write` 的 `argsJson`（`{"path":"reports/demo.html"}`）、`FILE: out/plan.docx` 行、`/root/workspace/data.xlsx`、`/home/user/workspace/slides.pptx`、助手回复中的反引号 `` `summary.md` `` 正确探测真实存在的工作区文件；
    - 忽略不存在的文件、越界路径（`/etc/hosts`、`../foo.txt`）与非文件目录，自动去重且最多返回 6 个。

- [ ] **Step 2: 运行单测确认失败**
  Run: `JAVA_HOME=<JAVA_HOME> ./gradlew :app:testDebugUnitTest --tests "cn.adgry.maling.preview.WorkspaceWebInterceptorAndDetectorTest" --no-daemon`
  Expected: FAIL。

- [ ] **Step 3: 实现 `WorkspaceWebInterceptor.kt` 与 `WorkspaceFileDetector.kt`**
  - `WorkspaceWebInterceptor` 对 URI 路径段逐段解码并检验 `canonicalPath.startsWith(rootCanonical + File.separator)`（同时接受 `canonicalPath == rootCanonical` 仅当目录不直接返回文件）；严格封堵 `file://`、`content://`、相对遍历与符号链接逃逸。
  - `WorkspaceFileDetector` 支持解析 JSON `path`/`file`/`out`/`output` 字段、`FILE:` 行、容器挂载路径 `/root/workspace/` 与 `/home/user/workspace/`、以及反引号/空格分隔的带常见扩展名相对路径，统一通过 `resolveSafeInWorkspace` 校验存在性与目录边界。

- [ ] **Step 4: 运行单测并提交**
  Run: `JAVA_HOME=<JAVA_HOME> ./gradlew :app:testDebugUnitTest --tests "cn.adgry.maling.preview.WorkspaceWebInterceptorAndDetectorTest" --no-daemon`
  Expected: 全部 PASS。
  ```bash
  git add app/src/main/kotlin/cn/adgry/maling/preview/WorkspaceWebInterceptor.kt app/src/main/kotlin/cn/adgry/maling/preview/WorkspaceFileDetector.kt app/src/test/kotlin/cn/adgry/maling/preview/WorkspaceWebInterceptorAndDetectorTest.kt
  git commit -m "feat: add HTML workspace sandbox interceptor and chat file preview detector"
  ```

---

### Task 3: 全屏 `FilePreviewDialog`、安全外部打开与双入口（工作区 + 聊天）

**Files:**
- Create: `app/src/main/kotlin/cn/adgry/maling/ui/components/FilePreviewDialog.kt`
- Modify: `app/src/main/res/xml/file_paths.xml`
- Modify: `app/src/main/kotlin/cn/adgry/maling/ui/screens/WorkspaceScreen.kt`
- Modify: `app/src/main/kotlin/cn/adgry/maling/ui/components/ChatComponents.kt`
- Modify: `app/src/main/kotlin/cn/adgry/maling/ui/screens/ChatScreen.kt`

**Interfaces:**
- Consumes: Task 1 (`FilePreviewClassifier`, `FilePreviewType`, `DocxToHtmlConverter`, `SpreadsheetToHtmlConverter`, `PptxToHtmlConverter`), Task 2 (`WorkspaceWebInterceptor`, `WorkspaceFileDetector`), `MixedMarkdownLatex`.
- Produces:
  - `@Composable fun FilePreviewDialog(file: File, workspaceRoot: File, relativePath: String, codeTheme: String = "github", onCopyRef: (() -> Unit)? = null, onDelete: (() -> Unit)? = null, onClose: () -> Unit)`
  - `@Composable fun WorkspaceFileChips(files: List<File>, workspaceRoot: File, onPreview: (File) -> Unit, modifier: Modifier = Modifier)`

- [ ] **Step 1: 扩展 `app/src/main/res/xml/file_paths.xml`**
  添加 `<cache-path name="preview_share" path="preview_share/" />`（保留原有 `updates/` 项），确保外部打开仅暴露显式复制的单文件临时目录。

- [ ] **Step 2: 实现全屏 `FilePreviewDialog.kt`**
  - 使用全屏 `Dialog(properties = DialogProperties(usePlatformDefaultWidth = false))` + `Scaffold` + 紧凑顶部栏（返回、文件名 + 副标题「格式 · 大小」、`supportsSourceToggle` 时显示「源码/渲染」切换按钮、溢出菜单或图标按钮提供「用其他应用打开」「复制引用」「删除」）。
  - 按 `FilePreviewType` 渲染：
    - `HTML`：创建 `WebView`（`javaScriptEnabled = true`、`domStorageEnabled = true`、关闭 `allowFileAccess`/`allowContentAccess`/`allowFileAccessFromFileURLs`/`allowUniversalAccessFromFileURLs`、开启双指缩放），`shouldInterceptRequest` 走 `WorkspaceWebInterceptor.decideForHtmlPreview`（`ServeFile` 返回 `WebResourceResponse`；`Forbidden` 返回 403 空响应；`NotFound` 返回 404；`PassThrough` 返回 `null`），通过 `WorkspaceWebInterceptor.buildVirtualUrl(workspaceRoot, file)` 加载；切换「查看源码」时展示带行号代码视图；退出时在 `DisposableEffect` 中 `stopLoading()`、`loadUrl("about:blank")`、`removeAllViews()`、`destroy()`。
    - `DOCX` / `XLSX` / `CSV` / `PPTX`：在 `LaunchedEffect(file, darkTheme)` 内切 `Dispatchers.IO` 异步转换（展示加载指示器与失败降级提示 +「用其他应用打开」按钮），转换完成后加载到离线 `WebView`（DOCX/PPTX 关闭 JS；XLSX 开启仅限本地 Sheet 切换的 JS；所有离线 Office `WebView` 的 `shouldInterceptRequest` 走 `decideForOfflineOfficePreview` 拦截全部外网请求），若 `truncated` 则在顶部展示温和提示条；`CSV` 切源码展示原始文本。
    - `MARKDOWN`：全屏 `CompositionLocalProvider`（与 `DocViewerDialog` 一致注入 `LocalCodeTheme`、`LocalCodeBlockDark`、`LocalMarkdownRendererTheme`）+ `MixedMarkdownLatex`，支持一键切源码。
    - `PDF`：在 `Dispatchers.IO` 打开 `ParcelFileDescriptor` + `android.graphics.pdf.PdfRenderer`，用 `LazyColumn` 逐页按需渲染高清位图（宽上限 `1440px`，支持双指缩放手势与顶部/底部页码徽标），`DisposableEffect` 释放全部位图并关闭 `PdfRenderer` 与 `ParcelFileDescriptor`。
    - `IMAGE`：全屏支持双指缩放/拖动（`detectTransformGestures` + `graphicsLayer`）查看。
    - `DIFF` / `CODE` / `PLAIN_TEXT`：全屏保留现有行号高亮与 Diff 渲染能力（异步读文本避免大文件阻塞主线程）。
    - `LEGACY_OFFICE` / `BINARY`：友好说明卡片 + 醒目「用其他应用打开」按钮。
  - 实现 `openWithExternalApp(context: Context, file: File)`：清理 `cacheDir/preview_share/` 中超过 30 分钟的旧文件，安全复制当前文件（文件名清洗），用 `FileProvider.getUriForFile` + `Intent.ACTION_VIEW` + `FLAG_GRANT_READ_URI_PERMISSION` 启动；捕获 `ActivityNotFoundException` 并用 Toast 友好提示「未找到可打开此格式的应用（可安装 WPS 等）」。
  - 在同文件实现轻量 `WorkspaceFileChips(...)` 供聊天页复用。

- [ ] **Step 3: 接入 `WorkspaceScreen.kt`、`ChatComponents.kt` 与 `ChatScreen.kt`**
  - `WorkspaceScreen.kt`：列表项按 `FilePreviewClassifier.classify` 显示彩色格式徽章（Word/PPT/Excel/HTML/MD/PDF/IMG/CODE），点击文件弹出全屏 `FilePreviewDialog`（移除旧 420dp `ModalBottomSheet`）。
  - `ChatComponents.kt`：`ToolCallCard` 增加可选参数 `onPreviewFile: ((File) -> Unit)? = null`；当 `status == ToolStatus.DONE` 时，通过 `WorkspaceFileDetector.detectInToolCall` 在 `MediaPreview` 下方展示可点击 `WorkspaceFileChips`。
  - `ChatScreen.kt`：为聊天页维护 `var previewFile by remember { mutableStateOf<File?>(null) }`；给 `ToolCallCard` 传入 `onPreviewFile = { previewFile = it }`；在非流式完成的助手消息下方通过 `WorkspaceFileDetector.detectInAssistantText` 展示可点击 `WorkspaceFileChips`；`previewFile != null` 时弹出全屏 `FilePreviewDialog`（`onDelete = null`）。

- [ ] **Step 4: 编译、跑单测并提交**
  Run: `JAVA_HOME=<JAVA_HOME> ./gradlew :app:compileDebugKotlin :app:testDebugUnitTest --no-daemon`
  Expected: BUILD SUCCESSFUL，全部既有及新增单测通过。
  ```bash
  git add app/src/main/res/xml/file_paths.xml app/src/main/kotlin/cn/adgry/maling/ui/components/FilePreviewDialog.kt app/src/main/kotlin/cn/adgry/maling/ui/screens/WorkspaceScreen.kt app/src/main/kotlin/cn/adgry/maling/ui/components/ChatComponents.kt app/src/main/kotlin/cn/adgry/maling/ui/screens/ChatScreen.kt
  git commit -m "feat: add full-screen multi-format file previewer to workspace and chat"
  ```

---

### Task 4: 高速多源竞速 + 4 路分片断点续传更新引擎（`AppUpdateDownloader` & `AppUpdate`）

**Files:**
- Modify: `app/src/main/kotlin/cn/adgry/maling/util/AppConfig.kt`
- Modify: `app/src/main/kotlin/cn/adgry/maling/data/Models.kt`
- Create: `app/src/main/kotlin/cn/adgry/maling/util/AppUpdateDownloader.kt`
- Modify: `app/src/main/kotlin/cn/adgry/maling/util/AppUpdate.kt`
- Modify: `app/src/test/kotlin/cn/adgry/maling/util/AppUpdateTest.kt`
- Create: `app/src/test/kotlin/cn/adgry/maling/util/AppUpdateChunkedDownloadTest.kt`

**Interfaces:**
- Consumes: `AppConfig`, `OkHttpClient`, Kotlin Coroutines & Serialization.
- Produces:
  - `AppConfig.UPDATE_MIRROR_PREFIXES = listOf("https://gh-proxy.com/", "https://ghfast.top/", "https://gh-proxy.org/")`
  - `AppSettings` 新增：`val updateProxyUrl: String = ""`, `val updateMirrorUrl: String = ""`, `val updateSourceMode: String = "auto"`
  - `AppUpdate.UpdateConfig(val proxyUrl: String = "", val customMirrorUrl: String = "", val sourceMode: String = "auto")`
  - `AppUpdate.DownloadProgress(val percent: Int, val downloadedBytes: Long, val totalBytes: Long, val speedBytesPerSec: Long, val sourceLabel: String, val concurrency: Int, val phase: String)`
  - `AppUpdate.SourceOption(val modeKey: String, val label: String)` + `fun availableSourceOptions(customMirrorUrl: String = ""): List<SourceOption>`
  - `AppUpdate.validateProxyUrl(raw: String): Result<java.net.Proxy?>`
  - `AppUpdate.validateMirrorPrefix(raw: String): Result<String?>`
  - `AppUpdate.checkLatest(currentVersion: String = BuildConfig.VERSION_NAME, config: UpdateConfig = UpdateConfig()): CheckResult`
  - `AppUpdate.downloadApk(context: Context, info: ReleaseInfo, config: UpdateConfig = UpdateConfig(), onProgress: suspend (DownloadProgress) -> Unit): Result<File>`（同时保留旧 `(Int) -> Unit` 重载以兼容已有调用与测试）

- [ ] **Step 1: 编写失败单测 `AppUpdateChunkedDownloadTest.kt`**
  用本地 `com.sun.net.httpserver.HttpServer` 搭建真实 HTTP 端点，覆盖：
  1. `probeAndRankSourcesPrefersFasterSourceOverSlowPrimary`：源 1 延迟 400ms、源 2 延迟 10ms，验证竞速将源 2 排在首位；
  2. `chunkedParallelDownloadDownloadsAllChunksAndVerifiesSha256`：构造 1.2 MB 随机内容（测试注入 `chunkSize = 256 KiB`, `concurrency = 4`），验证服务端收到 4 个并发 `Range` 请求并最终写出字节完全一致且通过 SHA-256 校验的 APK；
  3. `resumeSkipsAlreadyCompletedChunksAfterCancellation`：第一次下载完成部分分片后取消，验证 `.part` 与 `.meta.json` 保留；第二次重调时断言已完成分片的 `Range` 不被重复请求，最终文件完整通过 SHA-256；
  4. `lowSpeedCircuitBreakerSwitchesToFasterSourceWithoutLosingChunks`：源 1 限速慢吐（测试注入短 `lowSpeedWindowMs = 600L`, `minSpeedBytesPerSec = 500_000L`），源 2 高速响应，验证自动熔断切换到源 2 且保留已完成分片成功下完；
  5. `nonRangeServerFallsBackToSingleStreamDownload`：服务端忽略 `Range` 返回 `200`，验证平滑退回单流下载并校验 SHA-256；
  6. `staleResumeCacheResetsWhenTagOrSizeChanges`：旧版本 `.meta.json` 与新 `tagName`/`totalBytes` 不符时自动清零重下；
  7. `validateProxyUrlAndMirrorPrefix`：合法 `http://127.0.0.1:7890`、`socks5://127.0.0.1:1080` 通过；非法协议/缺端口报错；自定义镜像仅允许 `https://`。

- [ ] **Step 2: 运行单测确认失败**
  Run: `JAVA_HOME=<JAVA_HOME> ./gradlew :app:testDebugUnitTest --tests "cn.adgry.maling.util.AppUpdateChunkedDownloadTest" --no-daemon`
  Expected: FAIL。

- [ ] **Step 3: 更新 `AppConfig.kt` 与 `Models.kt`**
  - `AppConfig.UPDATE_MIRROR_PREFIXES` 替换为 `listOf("https://gh-proxy.com/", "https://ghfast.top/", "https://gh-proxy.org/")`。
  - `AppSettings` 添加 `updateProxyUrl: String = ""`, `updateMirrorUrl: String = ""`, `updateSourceMode: String = "auto"`。

- [ ] **Step 4: 实现 `AppUpdateDownloader.kt` 并升级 `AppUpdate.kt`**
  - `AppUpdate.validateProxyUrl` 解析 `http://host:port`（`Proxy.Type.HTTP`）与 `socks5://host:port`（`Proxy.Type.SOCKS`），返回 `Result<Proxy?>`；`buildClientForConfig(baseClient, config)` 按代理构建 `OkHttpClient`。
  - `AppUpdate.checkLatest` 支持 `UpdateConfig`（走代理，并保留原默认参数兼容）。
  - `AppUpdateDownloader` 实现：
    - `probeAndRankSources`：并发对所有启用候选源执行 `GET` + `Range: bytes=0-65535`（`probeTimeoutMs = 5000L`），记录 `supportsRange`、`totalBytes`（解析 `Content-Range`）、实测吞吐与延迟，按最快吞吐排序；
    - `downloadChunked`：默认 `chunkSize = 4 * 1024 * 1024`、`concurrency = 4`、`bufferSize = 128 * 1024`（均作为 `internal` 参数便于单测加速注入）；使用 `<safeName>.part`（`RandomAccessFile` 按偏移写入，每 worker 独立打开 `RandomAccessFile` 写入互不重叠区间，避免锁争用）+ `<safeName>.meta.json`（JSON 持久化 `tagName`, `apkName`, `totalBytes`, `chunkSize`, `completedChunks`）；
    - 低速熔断监控：滑动窗口（默认 10s，单测可注入）采样字节增量，若连续窗口平均速率 `< 100 KB/s`（或连续 3 次分片失败）且有下一备用源，取消当前源所有在途 worker 的 OkHttp `Call`，切换至下一源继续拉取未完成分片；
    - 取消与错误处理：所有 OkHttp `Call` 均经 `executeCancellable` 绑定协程取消；主动取消/网络中断保留有效 `.part` + `.meta.json` 断点；仅当 SHA-256 校验失败、版本/大小变化、或超过 24 小时过期时清理旧缓存；
    - 进度回调每 250ms 或百分比变化上报一次 `DownloadProgress`（含实时 `speedBytesPerSec`、`downloadedBytes`、`totalBytes`、`sourceLabel`、`concurrency`、`phase`）。
  - `AppUpdate.downloadApk` 校验主 URL 与自定义镜像均为 `https://`，执行下载后按竞速排序源拉取 `.sha256` 校验，通过后原子重命名并删 `.meta.json`。

- [ ] **Step 5: 运行全部更新单测并提交**
  Run: `JAVA_HOME=<JAVA_HOME> ./gradlew :app:testDebugUnitTest --tests "cn.adgry.maling.util.AppUpdate*" --no-daemon`
  Expected: `AppUpdateTest` 与 `AppUpdateChunkedDownloadTest` 全部 PASS。
  ```bash
  git add app/src/main/kotlin/cn/adgry/maling/util/AppConfig.kt app/src/main/kotlin/cn/adgry/maling/data/Models.kt app/src/main/kotlin/cn/adgry/maling/util/AppUpdate.kt app/src/main/kotlin/cn/adgry/maling/util/AppUpdateDownloader.kt app/src/test/kotlin/cn/adgry/maling/util/AppUpdateTest.kt app/src/test/kotlin/cn/adgry/maling/util/AppUpdateChunkedDownloadTest.kt
  git commit -m "feat: add multi-source racing, 4-way range chunked download, resume, and proxy support to AppUpdate"
  ```

---

### Task 5: 更新网速/线路切换/代理设置 UI（`SettingsScreen.kt`）与版本升级 `v1.2.0`

**Files:**
- Modify: `app/src/main/kotlin/cn/adgry/maling/ui/screens/SettingsScreen.kt`
- Modify: `app/build.gradle.kts`
- Modify: `README.md`

**Interfaces:**
- Consumes: Task 4 (`AppUpdate.UpdateConfig`, `AppUpdate.DownloadProgress`, `AppUpdate.availableSourceOptions`, `AppUpdate.validateProxyUrl`, `AppUpdate.validateMirrorPrefix`, `AppSettings.updateProxyUrl/updateMirrorUrl/updateSourceMode`).
- Produces: 更新弹窗实时网速/线路/切源 UI、关于页代理/镜像配置入口、`versionCode = 4` / `versionName = "1.2.0"`。

- [ ] **Step 1: 升级 `SettingsScreen.kt` 中的 `AboutPage` 与 `UpdateAvailableDialog`**
  - 在 `AboutPage` 订阅 `vm.settings` 读取 `updateProxyUrl`、`updateMirrorUrl`、`updateSourceMode`，拼装 `AppUpdate.UpdateConfig` 传给 `AppUpdate.checkLatest(config = ...)` 与 `AppUpdate.downloadApk(context, release, config = ...)`。
  - 在「应用信息」卡片的「检查更新」下方新增「更新线路与代理设置」行（展示当前摘要，如 `自动竞速 · 未设代理` 或 `代理已启用`），点击弹出设置对话框：
    - 线路模式单选芯片（`自动竞速` / `GitHub 直连` / 各镜像 / `自定义镜像`）；
    - 应用内代理输入框（提示：`可选，如 http://127.0.0.1:7890 或 socks5://127.0.0.1:7891；卓易通无法自动走系统代理时填写`）；
    - 自定义镜像前缀输入框（提示：`可选 HTTPS 镜像前缀，如 https://gh-proxy.com/`）；
    - 保存前调用 `AppUpdate.validateProxyUrl` 与 `AppUpdate.validateMirrorPrefix` 即时给出中文校验反馈，通过后通过 `vm.saveSettings` 持久化。
  - 升级 `UpdateAvailableDialog`：
    - 下载中实时显示：`LinearProgressIndicator`、`已下载 / 总大小 · 实时网速 · XX%`（如 `38.5 MB / 93.2 MB · 2.4 MB/s · 41%`）、以及当前线路徽章（`线路：gh-proxy.com（4 线程并发）` 或 `正在测速选源…`）；
    - 弹窗内增加 **「切换线路」** 按钮（选择新线路后立即取消旧任务并持久化 `updateSourceMode`，用新线路断点续传，不丢进度！）与 **「代理设置」** 快捷按钮；
    - 严格保留原有 `downloadJob === selfJob` 主线程状态守卫与防双点逻辑。

- [ ] **Step 2: 升级版本号与更新 `README.md`**
  - `app/build.gradle.kts`：`versionCode = 4`、`versionName = "1.2.0"`。
  - `README.md`：简明补充多格式全屏预览（Word/PPT/Excel/HTML/MD/PDF）与高速多源分片断点更新及卓易通代理说明。

- [ ] **Step 3: 跑全套单测与 Release 编译并提交**
  Run:
  ```bash
  set -a && source <external-release-env> && set +a
  JAVA_HOME=<JAVA_HOME> ./gradlew :app:testDebugUnitTest :app:assembleRelease --no-daemon
  ```
  Expected: 全部单测 PASS，签名 Release APK 编译成功。
  ```bash
  git add app/src/main/kotlin/cn/adgry/maling/ui/screens/SettingsScreen.kt app/build.gradle.kts README.md
  git commit -m "feat: add live update speed, source switcher, proxy settings UI and bump v1.2.0"
  ```

---

### Task 6: 全量安全审计、Android 16 ARM64（Mate 80 规格）模拟器端到端实测与发布 `v1.2.0`

**Files:**
- Verify: Signed Release APK `app/build/outputs/apk/release/app-arm64-v8a-release.apk`
- Publish (after Final Whole-Branch Review passes): Merge to `main`, tag `v1.2.0`, GitHub Release `adgry/MaLingAgent` `v1.2.0`

- [ ] **Step 1: 全量静态安全、隐私与签名 APK 审计**
  - 运行 `./gradlew :app:testDebugUnitTest --rerun-tasks --no-daemon`（确认全部单测 0 失败、0 跳过）；
  - 扫描本机路径/隐私泄露：检查所有跟踪文件中零本机绝对路径、零个人用户名/主机名、零私钥证书名与零旧上游文件名；
  - 扫描去痕：`grep -rnIiE "devcodex|moirania|shizuku|wechat-reward|reward_qrcode|qun\.qq\.com" app/src/main app/src/androidTest app/build.gradle.kts app/proguard-rules.pro marketplace.json extensions .github` → 0 命中；
  - 对签名 Release APK 运行 `apksigner verify --verbose --print-certs` 与 `aapt2 dump badging`，核对 `cn.adgry.maling`、`versionCode='4'`、`versionName='1.2.0'`、`CN=MaLingAgent`。

- [ ] **Step 2: Android 16 ARM64（Mate 80 规格 `1260x2800@480`）模拟器全链路实测**
  - 启动 `dshbox-api36`（`-no-snapshot-save`）并设置 `wm size 1260x2800 && wm density 480`，安装签名 `v1.2.0` Release APK；
  - 构造并导入真实测试文件到工作区：`demo.html`（含 Canvas/JS 动画与同目录 `style.css`）、`sample.docx`（含标题/样式/表格/内嵌 PNG）、`budget.xlsx`（2 个 Sheet + 合并单元格）、`deck.pptx`（2 页 + 演讲者备注）、`notes.md`（表格 + LaTeX）、`doc.pdf`；
  - 逐一在工作区打开并截屏肉眼核验：
    - `demo.html` 显示真实页面与 Canvas 渲染画面（非代码），点切换可看源码；
    - `sample.docx`、`budget.xlsx`（含切 Sheet）、`deck.pptx`（含两页与备注）、`notes.md`、`doc.pdf` 均正常渲染无白屏/乱码；
    - 进入「设置 → 关于」验证「更新线路与代理设置」弹窗保存与「检查更新」流畅无报错；
  - 检查 `adb logcat -d` 确认 0 崩溃、0 ANR、0 FATAL 异常，测完重置分辨率并关闭模拟器。

- [ ] **Step 3: 终审通过后合并 `main` 并发布 `v1.2.0` Release**
  - 完成全分支代码审查（`inherit` 最强模型）与必要修复后，合并 `feat/v1.2.0-preview-fast-update` 到 `main`，推送 `main` 与 `v1.2.0` tag；
  - 在仓库外父目录生成 `MaLingAgent-v1.2.0-arm64-release.apk` 与 `.sha256`（`shasum -a 256 -c` 校验通过），通过 `gh release create v1.2.0 ... --repo adgry/MaLingAgent` 发布正式版，并验证 `releases/latest` 返回 `v1.2.0` 与双资产。
