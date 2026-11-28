# 码灵助手 v1.2.0 设计文档：全屏多格式文件预览与高速应用内更新引擎

- **日期**：2026-11-28
- **目标版本**：`v1.2.0`（`versionCode = 4`），基于 `main`（`v1.1.1` / `996878c`）
- **目标设备**：华为 Mate 80（鸿蒙 7.0 卓易通 Android 16 ARM64 容器，免 Shizuku / 免 Root）与常规 Android 8.0+ ARM64 设备

---

## 1. 背景与目标

### 1.1 问题现状
1. **文件预览能力不足**：
   - `WorkspaceScreen.kt` 使用限高 `420dp` 的 `ModalBottomSheet` 预览文件；
   - `.html` / `.htm` 被归类为源码高亮，无法渲染真实页面画面；
   - `.docx` / `.pptx` / `.xlsx` / `.pdf` 被视为不可预览的二进制文件，`.csv` 仅显示纯文本；
   - 聊天界面中 AI 生成或引用的工作区文档没有一键预览入口。
2. **应用内更新下载慢（开代理与不开代理均慢）**：
   - 全量离线单 APK 体积约 97.8 MB（含 32.4 MB `termux-bootstrap.zip` + 27.5 MB `ubuntu-rootfs.bin` + 17.3 MB 字体 + 14.8 MB DEX）；
   - `AppUpdate.kt` 永远将 GitHub 直连排在首位，只在彻底失败或 60s 零字节超时才切镜像，慢速连接（30–200 KB/s）会死磕不换源，且内置的 `ghproxy.net` 实测仅 ~40 KB/s 且易超时；
   - 单 TCP 连接 + 16 KB 缓冲 + 无 HTTP Range 分片并发 + 无断点续传（中断即删 `.part` 重下）；
   - 鸿蒙 7.0 卓易通容器下系统代理可能未接管容器流量或未代理 302 跳转后的 `release-assets.githubusercontent.com` / `blob.core.windows.net`；弹窗也不展示网速、当前线路或手动切源控制。

### 1.2 核心目标与约束
- **保留全量离线单 APK 形态**（不拆出 Ubuntu/Termux 底座，不增加第三方重型 Office 依赖以免包体膨胀）。
- **零新增外部 Gradle 依赖**实现 Word (`.docx`)、PPT (`.pptx`)、Excel (`.xlsx`/`.csv`/`.tsv`)、HTML (`.html`/`.htm`/`.svg`)、Markdown (`.md`)、PDF (`.pdf`) 全屏直观预览，并在工作区与聊天消息双入口打通。
- **彻底重构更新下载引擎**：多源并发探速竞速 + 4 路 HTTP Range 分片并发 + 断点续传 + 低速自动熔断切源 + 可选应用内代理/自定义镜像 + 实时网速/线路 UI 与手动切源。
- **隐私与安全底线**：HTML 预览严格限制本地访问边界在 `workspaceRoot` 内；Office 解析严格防 XXE、Zip 炸弹与 XSS；对外打开仅暴露单文件临时缓存目录；仓库零私钥、零本机路径、零隐私泄露。

---

## 2. 模块一：全屏多格式文件预览子系统

### 2.1 模块划分与职责

新增纯业务逻辑包 `cn.adgry.maling.preview` 与 UI 组件 `cn.adgry.maling.ui.components.FilePreviewDialog`：

| 文件 | 职责 | 依赖 |
| :--- | :--- | :--- |
| `preview/FilePreviewType.kt` | 扩展名分类、格式标签/配色元数据、MIME 类型映射 | 纯 Kotlin |
| `preview/OfficeXmlUtils.kt` | 安全 ZIP 读取（防 Zip 炸弹）、防 XXE `DocumentBuilderFactory`、HTML 转义、图片 Base64 编码与容量上限 | JDK `java.util.zip` + `javax.xml.parsers` |
| `preview/DocxToHtmlConverter.kt` | `.docx` → 自包含响应式 HTML（标题、段落对齐、粗体/斜体/下划线/删除线/字色、列表、表格含 `gridSpan`/`vMerge`、内嵌图片） | `OfficeXmlUtils` |
| `preview/SpreadsheetToHtmlConverter.kt` | `.xlsx` 与 `.csv`/`.tsv` → 带顶部多 Sheet 切换、冻结表头、合并单元格、横纵滚动的 HTML 表格 | `OfficeXmlUtils` |
| `preview/PptxToHtmlConverter.kt` | `.pptx` → 按画幅比例（16:9 / 4:3）卡片式逐页幻灯片流（文本框/标题/项目符号/表格/图片/页码/演讲者备注） | `OfficeXmlUtils` |
| `preview/WorkspaceWebInterceptor.kt` | HTML 预览虚拟域 `https://workspace.maling.local/` 路径解析与 `canonicalPath` 沙箱边界校验 | 纯 Kotlin + `File` |
| `preview/WorkspaceFileDetector.kt` | 从聊天工具参数/结果和助手消息文本中提取真实存在于 `workspaceRoot` 内的可预览文件 | 纯 Kotlin + `File` |
| `ui/components/FilePreviewDialog.kt` | 全屏沉浸式预览容器（WebView 渲染、M3L Markdown、PdfRenderer PDF、可缩放图片、源码/Diff 视图、工具栏与外部打开） | Compose + Android WebView + PdfRenderer |

> **关键实现选型**：OOXML 解析统一采用 JDK 标准 `javax.xml.parsers.DocumentBuilderFactory`（关闭全部外部实体与 DTD），而非 Android 专属 `android.util.Xml`，确保所有解析器与安全测试均可直接在 JVM JUnit 4 中跑真实 ZIP/XML 测试，零 Mock、零额外库体积。

### 2.2 文件类型路由规则

| 类型枚举 | 扩展名 | 默认视图 | 支持「渲染/源码」切换 |
| :--- | :--- | :--- | :--- |
| `HTML` | `html`, `htm`, `svg` | WebView 真实画面（默认开启 JS） | 是 |
| `MARKDOWN` | `md`, `markdown` | 完整 M3L 富渲染（含表格/LaTeX/代码高亮） | 是 |
| `DOCX` | `docx` | `DocxToHtmlConverter` → 离线 WebView | 否 |
| `XLSX` | `xlsx` | `SpreadsheetToHtmlConverter` → 离线 WebView（多 Sheet 切换） | 否 |
| `CSV` | `csv`, `tsv` | `SpreadsheetToHtmlConverter` → 离线 WebView 表格 | 是 |
| `PPTX` | `pptx` | `PptxToHtmlConverter` → 离线 WebView 幻灯片流 | 否 |
| `PDF` | `pdf` | Android 原生 `PdfRenderer` 高清分页预览 | 否 |
| `IMAGE` | `png`, `jpg`, `jpeg`, `webp`, `gif`, `bmp` | 支持双指缩放与平移的原生图片浏览 | 否 |
| `DIFF` | `diff`, `patch`（或含 `@@ -` diff 头） | GitHub 配色 Diff 视图 | 否 |
| `CODE` | `kt`, `java`, `py`, `js`, `ts`, `json`, `xml`, `css`, `sh` 等（不含 `html`/`htm`/`svg`） | 带行号高亮代码视图 | 否 |
| `PLAIN_TEXT` | `txt`, `log`, `conf`, `properties` 或短文本 | 等宽可滚动文本 | 否 |
| `LEGACY_OFFICE` | `doc`, `xls`, `ppt` | 友好提示 + 醒目「用其他应用打开」按钮 | 否 |
| `BINARY` | 其他 | 文件信息 + 「用其他应用打开」按钮 | 否 |

### 2.3 安全与性能边界

1. **HTML 预览沙箱**：
   - `WebView` 启用 `javaScriptEnabled = true`、`domStorageEnabled = true`、`builtInZoomControls = true`、`displayZoomControls = false`、`useWideViewPort = true`、`loadWithOverviewMode = true`；
   - 显式关闭 `allowFileAccess = false`、`allowContentAccess = false`、`allowFileAccessFromFileURLs = false`、`allowUniversalAccessFromFileURLs = false`；
   - 目标 HTML 通过虚拟地址 `https://workspace.maling.local/<relativePath>` 加载，`WebViewClient.shouldInterceptRequest` 将同源请求经 `WorkspaceWebInterceptor` 映射到 `workspaceRoot`：
     - URL 解码后规范化 `canonicalFile`，**必须位于 `workspaceRoot.canonicalPath + File.separator` 内**，任何 `..`、编码穿越或符号链接逃逸均返回 `403 Forbidden`；
     - 允许同工作区内的 `.css`/`.js`/图片/字体/JSON 正常加载，允许标准 `https://` 外链资源（如 CDN 图表库），拒绝 `file://` 与 `content://` 导航。
2. **Office 渲染安全与资源上限**：
   - 所有 XML 解析启用安全特性（禁用外部通用实体、参数实体、外部 DTD、实体展开），防 XXE；
   - 资源保护上限：单 XML 入口 ≤ 12 MB、单张内嵌图片 ≤ 4 MB、单文档总内嵌图片 ≤ 24 MB、Excel 单表最多 5,000 行 × 100 列（最多 30 个 Sheet）、PPT 最多 120 页；超出部分在页尾显示友好截断提示；
   - 所有文档文本与属性均经过 `escapeHtml()` 转义；DOCX/PPTX 的 `WebView` 关闭 JS，XLSX 仅运行内置固定 Sheet 切换脚本；三者的 `shouldInterceptRequest` 拦截并拒绝全部非 `about:` / `data:` 网络请求。
3. **PDF 内存安全**：
   - `PdfRenderer` 在 `Dispatchers.IO` 逐页按需渲染，单页位图宽度上限 `1440px`（高宽比保持），滑动时复用/释放页面位图，退出时在 `DisposableEffect` 中关闭 `PdfRenderer` 与 `ParcelFileDescriptor`。
4. **「用其他应用打开」安全分享**：
   - 在 `app/src/main/res/xml/file_paths.xml` 新增 `<cache-path name="preview_share" path="preview_share/" />`；
   - 点击外部打开时，将目标文件复制到 `cacheDir/preview_share/<sanitized-name>`（顺带清理 30 分钟前的旧临时文件），通过 `FileProvider` + `FLAG_GRANT_READ_URI_PERMISSION` 发起 `Intent.ACTION_VIEW`，绝不暴露 `filesDir` 或 DataStore。

### 2.4 双入口接入
1. **工作区 (`WorkspaceScreen.kt`)**：
   - 列表项按 `FilePreviewType` 展示清晰格式徽章/图标（Word 蓝、PPT 橙、Excel 绿、HTML 紫、MD 青、PDF 红等）；
   - 点击任意文件全屏打开 `FilePreviewDialog`（顶部栏含：返回、文件名与大小、渲染/源码切换、外部打开、复制 `@文件名` 引用、删除）。
2. **聊天页面 (`ChatScreen.kt` + `ChatComponents.kt`)**：
   - `WorkspaceFileDetector.detectInToolCall(argsJson, result, workspaceRoot)` 与 `detectInAssistantText(text, workspaceRoot)` 提取候选路径（支持相对路径、`FILE:` 行、`/root/workspace/...`、`/home/user/workspace/...`、反引号文件名），逐一验证 `canonicalFile` 真实存在且位于 `workspaceRoot` 内（去重，每条消息最多展示 6 个芯片）；
   - 在已完成的工具卡片与助手回复下方渲染紧凑的可点击芯片（如 `HTML · chart.html`、`DOCX · report.docx`），点击直接弹出全屏 `FilePreviewDialog`（聊天入口隐藏删除按钮以防误删）。

---

## 3. 模块二：高速应用内更新下载引擎

### 3.1 配置与持久化扩展

1. **`AppConfig.kt`**：
   - 移除实测仅 ~40 KB/s 且易超时的 `ghproxy.net`；
   - 更新内置镜像前缀列表为实测稳定可用的加速源（按默认偏好排序，实际下载前仍以实时竞速结果为准）：
     - `https://gh-proxy.com/`
     - `https://ghfast.top/`
     - `https://gh-proxy.org/`
2. **`Models.kt`（`AppSettings` 新增向后兼容默认值字段）**：
   - `updateProxyUrl: String = ""`：可选应用内代理，支持 `http://host:port` 或 `socks5://host:port`（留空则走系统默认网络）；
   - `updateMirrorUrl: String = ""`：可选自定义镜像前缀（如 `https://my-mirror.example/`，强制校验 `https://`）；
   - `updateSourceMode: String = "auto"`：下载线路模式（`"auto"` = 自动测速竞速、`"direct"` = 仅 GitHub 直连、或指定镜像前缀 URL）。

### 3.2 核心下载架构（`AppUpdate.kt` + `AppUpdateDownloader.kt`）

1. **统一代理工厂 (`buildOkHttpProxy`)**：
   - 解析 `http://` 与 `socks5://`（支持 `host:port` 格式，非法地址返回明确中文错误提示，不静默忽略）；
   - `checkLatest` 与 `downloadApk` 均使用带有该代理配置的 `OkHttpClient`，解决鸿蒙 7.0 卓易通容器下系统侧代理未接管容器流量的问题。
2. **多源并发探速竞速 (`probeAndRankSources`)**：
   - 构建候选源列表（受 `updateSourceMode` 控制）：`auto` 模式下包含 GitHub 直连 + 自定义镜像（如有）+ 内置镜像；
   - 并发向各候选源发送轻量探测请求 `GET` + `Range: bytes=0-65535`（`connectTimeout=5s`、`readTimeout=5s`、`callTimeout=8s`）；
   - 记录每个源的 `supportsRange`（HTTP `206`）、总字节数（解析 `Content-Range: bytes 0-65535/<total>`）、首包延迟与 64 KB 实测吞吐；
   - 按实测吞吐降序（吞吐相近按首包延迟升序）排出 `List<RankedSource>`；若全部探测超时则按默认回退列表尝试。
3. **4 路 HTTP Range 并行分片下载 + 断点续传**：
   - 当首选源 `supportsRange == true` 且 `totalBytes >= 4 MiB` 时启用分片引擎：
     - 分片大小：`4 MiB`（`4 * 1024 * 1024`），并发 worker 数：`4`，I/O 缓冲：`128 KiB`；
     - 持久化断点文件位于 `cacheDir/updates/`：
       - `<safeName>.part`：预分配目标长度的 `RandomAccessFile`；
       - `<safeName>.meta.json`：记录 `tagName`、`apkName`、`totalBytes`、`chunkSize`、`completedChunks`（已完成分片编号集合）；
     - 重试或手动切换线路时，若 `tagName`、`apkName`、`totalBytes`、`chunkSize` 全部一致，直接保留并跳过 `completedChunks`，仅下载剩余分片；若发现版本变更或文件损坏，自动重置干净缓存；
     - 每个分片写入对应偏移量完成后立即持久化更新 `completedChunks`（锁保护），最后全部完成后做一次完整的 SHA-256 校验（`.sha256` 也按竞速后的源顺序拉取），校验通过后原子重命名为 `<safeName>` 并删除 `.meta.json`。
   - 若服务端不支持 `Range`（返回 `200`）或文件 `< 4 MiB`，自动平滑降级为单流下载（`128 KiB` 缓冲 + 同样接入低速切源与取消中断）。
4. **低速自动熔断切源**：
   - 维护 10 秒滑动窗口实时速率统计（每 500ms 采样一次字节增量）；
   - 在仍有其他候选源未降级时：若当前源连续 10 秒平均速率 `< 100 KB/s`，或连续出现 3 次分片 I/O 错误，则将当前源标为降级、立即取消当前源在途慢请求，并自动无缝切换到排名下一位的候选源继续下载**剩余未完成分片**（已下完分片零损失！）。
5. **取消安全与并发隔离**：
   - 延续已验证的 `executeCancellable` 机制，点击「取消」或「切换线路」时立即中止所有在途 OkHttp `Call`；
   - **取消下载保留断点**：主动取消或失败时不删除合法的 `<safeName>.part` 与 `.meta.json`（仅在 SHA-256 校验明确失败、版本变更或超过 24 小时过期时清理），让用户重新点「重试」或「切换线路」可以秒接上次进度！

### 3.3 透明可控的更新弹窗与配置 UI（`SettingsScreen.kt`）

1. **富进度状态模型 (`AppUpdate.DownloadProgress`)**：
   - `percent: Int`（0–100）、`downloadedBytes: Long`、`totalBytes: Long`、`speedBytesPerSec: Long`、`sourceLabel: String`（如 `"gh-proxy.com"` / `"GitHub 直连"`）、`concurrency: Int`（`4` 或 `1`）、`phase: String`（`"测速选源中…"` / `"下载中"` / `"校验 SHA-256…"`）。
2. **`UpdateAvailableDialog` 升级**：
   - 进度条下方展示两行清晰状态：
     - `38.5 MB / 93.2 MB · 2.4 MB/s · 41%`
     - `线路：gh-proxy.com（4 线程并发）`
   - 提供快捷操作区：
     - **「切换线路」**：弹出单选列表（自动竞速 / GitHub 直连 / 各内置镜像 / 自定义镜像），选择后立即切源并断点续传；
     - **「代理 / 镜像设置」**：展开设置面板配置 `updateProxyUrl`（附卓易通提示如 `http://127.0.0.1:7890`）与 `updateMirrorUrl`（HTTPS 镜像前缀），保存即生效，同时应用于「检查更新」与「下载安装包」。
   - 在「关于 → 检查更新」卡片旁也可直接进入代理/镜像设置，方便用户尚未弹出更新框时提前配好代理。

---

## 4. 测试与验证计划

### 4.1 JVM 单元测试（`./gradlew :app:testDebugUnitTest`）
1. **`OfficePreviewConvertersTest`**：
   - 用内存真实构造 `.docx`（标题/样式/列表/合并单元格表格/内嵌 PNG）、`.xlsx`（多 Sheet/共享字符串/数字日期/合并单元格）、`.csv`（含引号逗号换行）、`.pptx`（多页/标题正文/内嵌图片/备注）ZIP 文件，验证输出 HTML 包含对应结构与转义后的安全文本，验证恶意 `<script>` 输入被完全转义、超限条目触发保护且不崩溃。
2. **`WorkspaceWebInterceptorAndDetectorTest`**：
   - 验证 `WorkspaceWebInterceptor` 放行工作区内相对路径、拒绝 `..` / `%2e%2e` / 符号链接逃逸并返回 403；
   - 验证 `WorkspaceFileDetector` 准确识别工具输出与助手文本中的真实工作区文件并忽略不存在或越界路径。
3. **`AppUpdateChunkedDownloadTest`**：
   - 使用本地 `HttpServer` 模拟：
     - 多源竞速（慢源 1 vs 快源 2 → 自动选中快源 2）；
     - 4 路 HTTP `206 Range` 并发分片下载 + SHA-256 校验通过；
     - 低速熔断自动切源（源 1 限速阻塞 → 自动切到源 2 完成剩余分片）；
     - 断点续传（中断后重调，验证已完成的 chunk 不被重复请求，最终文件 SHA-256 完全一致）；
     - 服务端不支持 `Range`（返回 200）时平滑降级单流；
     - `buildOkHttpProxy` 解析合法 `http://`/`socks5://` 与拒绝非法地址。

### 4.2 Android 16 ARM64（Mate 80 规格）模拟器实测
- 推送并导入真实测试文件到工作区：`demo.html`（含 Canvas/JS 交互与同目录 CSS）、`sample.docx`（含标题/表格/图片）、`budget.xlsx`（2 个 Sheet + 合并单元格）、`deck.pptx`（2 页 + 备注）、`notes.md`（含表格与 LaTeX 公式）、`doc.pdf`；
- 在工作区逐一打开截图验证渲染画面、HTML 源码切换、Excel Sheet 切换、PPT 翻页、外部打开分享、聊天消息文件芯片直达预览；
- 在更新弹窗与关于页验证代理/镜像设置保存、实时网速/线路/进度展示、线路切换、以及无崩溃/无旧痕迹全量审计。

---

## 5. 发布与版本计划
- 全部编码、单测、代码审查与模拟器实测通过后，将 `app/build.gradle.kts` 升级为 `versionCode = 4`、`versionName = "1.2.0"`，合并到 `main` 并发布 `v1.2.0` 签名 Release 至 `adgry/MaLingAgent`。
