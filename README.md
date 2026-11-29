# 码灵助手 (MaLingAgent)

免提权 Android 原生 AI Agent 应用，专为 **华为 Mate 80（HarmonyOS 7.0 + 卓易通 Android 16 容器）** 等无 Root、免额外 ADB 授权的普通设备深度适配与重构。模型通过真实工具在手机端完成任务——读写工作区文件、运行 Linux 沙箱与内置终端、连接 SSH 远程主机、离线检索本地文档、抓取网页、执行无障碍读屏与截屏，而非仅输出对话文本。

> **v1.5.0 全栈阅读与 Agent 进阶版**：在 **Claude 手机版 1:1 视觉与三轨字体**（暖纸 `#FAF9F5` / 暖炭 `#262624` / 纯黑 AMOLED，`Anthropic Serif` + `Google Sans Flex` + 全应用 100% `JetBrains Mono`）基础上，全面升级 **旗舰离线文档与网页预览**（Word 文本框去重 / PPT 16:9 零 JS 锚点目录 / Excel 公式回退与表内筛选 / 沙箱 SVG / HTML 专业工具栏与 JS 报错一键「让 AI 修复」）、**国内网络高速安全更新器**（APK 签名证书 SHA-256 强校验 + 镜像容灾检查 + 450ms 早返回竞速与实时 ETA）、**Agent 运行中排队与实时引导**、**魔棒一键润色提示词**、**会话多选批量操作与选定分享卡**、**全屏 Claude 自由选词阅读器与 AI 长期记忆提取**、**工作区 ReDoS 防护全文检索与跳转高亮行**、**MCP 服务器健康探测与在线工具试跑**，并通过 **517 项单元测试（72 个测试套件）** 全链路加固。

<p align="center">
  <img alt="Version" src="https://img.shields.io/badge/Version-v1.5.0-0EA5E9">
  <img alt="Kotlin" src="https://img.shields.io/badge/Kotlin-2.4-7F52FF">
  <img alt="Compose" src="https://img.shields.io/badge/Jetpack%20Compose-M3-4285F4">
  <img alt="API" src="https://img.shields.io/badge/Android-8.0%2B-3DDC84">
  <img alt="Tests" src="https://img.shields.io/badge/Unit%20Tests-517%20Passed-22C55E">
  <img alt="License" src="https://img.shields.io/badge/License-MIT-yellow">
</p>

## 目录

- [华为 Mate 80 / 卓易通适配亮点](#华为-mate-80--卓易通适配亮点)
- [功能特性](#功能特性)
- [系统要求](#系统要求)
- [安装与更新](#安装与更新)
- [快速上手](#快速上手)
- [内置工具](#内置工具)
- [扩展机制](#扩展机制)
- [从源码构建](#从源码构建)
- [项目结构](#项目结构)
- [致谢](#致谢)
- [许可证](#许可证)

## 华为 Mate 80 / 卓易通适配亮点

- **零 Root / 免提权 / 零冗余权限**：彻底剥离提权通道与录音、相机、悬浮窗等无关权限，全链 100% 离线零外部 CDN 依赖，开箱即用于鸿蒙兼容容器与主流非 Root ARM64 手机。
- **免提权多层执行链**：按优先级自动调度 `可选 AXS 桥接` > `PRoot Ubuntu 24.04` > `内嵌 Termux / musl BusyBox` > `本地工作区沙箱`（应用内本地终端与 `linux_exec` 始终走 `PRoot Ubuntu` > `内嵌 Termux / BusyBox` > `本地工作区沙箱`），默认工作区支持 `/sdcard/MaLing` 与应用私有工作区。
- **无障碍原生截屏与 UI 自动化**：通过 `MlAccessibilityService` 对接 Android 11+ 原生 `takeScreenshot` 与无障碍节点树能力，无需额外 ADB 授权即可完成读屏、点击、滑动与截图。
- **长任务前台保活与大屏分栏**：多步 Agent 运行时支持前台通知保活防系统杀后台，内置宽屏分栏布局与桌面快捷方式入口。
- **高速安全应用内更新闭环**：内置对接 GitHub Releases（`adgry/MaLingAgent`）的直连+HTTPS 镜像容灾检查、450ms 早返回并发探速竞速（实时平滑 ETA 与各源延迟徽章）、4 路 HTTP Range 分片并发断点续传（下载中可热切镜像并保留已完成分片）、低速自动熔断切源、`.sha256` 摘要校验 + **待安装 APK 包名与签名证书 SHA-256 强制校验**与 `FileProvider` 安全安装能力；支持应用内 `http://` / `socks5://` 代理与自定义 HTTPS 镜像前缀（适配华为鸿蒙 7.0 卓易通容器未自动接管系统代理的场景），并提供浏览器兜底入口。

## 功能特性

### 多模型接入、调度与费用掌控

- 内置 OpenAI、Anthropic、Google、DeepSeek、智谱、通义、月之暗面、OpenRouter、Ollama 等提供商预设，支持任意 OpenAI 兼容端点与提供商健康探活、自动故障转移链
- **自定义模型能力与单价覆盖**：按模型独立配置工具调用、视觉、推理/思考开关、上下文窗口（支持 `128k / 256k / 1M` 快捷预设）与参考单价（`$/1M tokens`：输入 / 缓存 / 输出），私有中转或自建模型也能精准统计成本
- **费用预算预警（Cost Budget Guard）**：支持设置每日与每月 USD 预算，统计页展示实时消费水位与多模型延迟/成本排行榜，临近或超额时在聊天页展示可按日关闭的温和提醒横幅
- 会话级模型切换、独立推理力度调节与 Anthropic / OpenAI 扩展思考（thinking）折叠回传展示

### 对话与创作体验

- **Claude 思考过程与多步任务时间线**：连续细竖线串联思考过程（有机呼吸脉冲与流式星芒尾标）与多步工具调用，支持聊天流内联权限审批（含跨会话审批横幅兜底）、`fs_edit` 精准局部补丁与横滚彩色 Diff、以及本轮多文件变更汇总条与面板内一键批量回滚
- **运行中排队引导、魔棒润色与多选批量操作**：Agent 运行中支持「↑ 排队」与「实时插队引导」（中止无损回退队列 + `@文件` 展开）；魔棒「一键润色提示词」提供 3 种模式与撤销还原；会话内「多选消息」支持批量合并复制、排除上下文与选定导出分享卡
- **全屏自由选词阅读与 AI 记忆提取**：内置全屏 Claude「自由选词阅读器」（按段点选 / 自由划词 + 引用回复 + 存为记忆），支持从单轮回复或整段会话一键调用 AI 提取并审核长期记忆
- **项目空间（Claude Projects）与无损提问分支**：按项目聚合系统指令、固定知识文件与默认工具/推理策略；编辑历史提问自动创建无损分支树（`< 1/N >` 自由切换并保留上下文边界），支持智能自动命名、长用户消息自动折叠（搜索自动展开）与 4 标签对话大纲（消息 / 工具 / 成品 / 来源）
- **离线来源引用、交互式排序表格与效率输入**：100% 离线域名首字母来源引用条与详情面板；Markdown 表格支持全屏数值排序、关键词筛选与 UTF-8 BOM CSV 导出；统一 `@` 文件/`/` 命令输入面板、零消耗智能追问建议与长按发送单次高推理入口
- **双模型竞技场（Model Arena）**：同题并行调用两位模型，支持实时并排流式对比、耗时与费用卡片、全屏行级 Diff 审查与一键采纳胜出回复
- **多版本回复回溯与行级 Diff**：重新生成完整保留历史版本，底部版本栏自由切换并支持任意两版本行级差异对比
- **成品画布（Artifact Studio）**：自动聚合对话中的 HTML、SVG、Mermaid 与代码成品，支持 100% 离线沙箱预览、390dp 手机宽度切换、版本历史与整页高清 PNG 截图分享
- **全屏代码阅读器**：支持 TextMate 离线语法高亮、`A-`/`A+` 字号缩放、自动换行/横向滚动切换、代码内搜索定位高亮、自定义文件名保存到工作区与直达成品画布
- **离线图表与代码沙箱运行**：内置零 CDN 离线 Mermaid（流程图/时序图/饼图）与安全净化 SVG 查看器；Python / Shell / JavaScript 代码块一键运行并支持将输出保存到工作区
- **消息收藏夹（Bookmarks Vault）**：跨会话永久收藏关键回复，支持备注、标签筛选、一键跳回原对话及导出 Markdown
- **图片发送前标注**：支持自由画笔与方框圈画重点（自动 EXIF 方向校正与限边解码防 OOM）
- **多格式导出与历史对话导入**：支持独立离线 HTML、原生 A4 PDF 打印、Claude 暖纸/暖炭/纯黑高清长图 PNG 卡片（含实时微缩预览与一键存相册/存工作区）、Markdown / JSON 导出；支持导入 ChatGPT、Claude 与标准 Markdown 对话记录

### 知识库、工作区 Pro 与安全工程

- **离线工作区检索（Local BM25 RAG）**：纯本地中英文分词 BM25 检索引擎，无需外部向量服务即可自动召回工作区相关文档片段
- **交互式上下文占用分析与固定文件**：可视化展示系统提示、长期记忆、工具定义、固定文件、历史摘要与对话历史 Token 占比，支持固定工作区文件、单条消息钉选/排除与上下文分割线
- **Agent 文件修改检查点与一键 Diff 回滚**：每次写入或修改工作区文件前自动留存快照，支持彩色统一 Diff 审查、单文件恢复与单轮多文件一键批量回滚
- **工作区 Pro 与全栈离线阅读**：支持 ReDoS 防护全文检索与一键跳转高亮行、批量发到对话与新建文件模板；全屏 Claude 三色离线预览 Word（`.docx` 文本框去重与 `Title` 样式）、PPT（`.pptx` 16:9 幻灯片 + 零 JS 目录锚点跳转）、Excel（`.xlsx` 公式回退 + 吸顶表头 + 表内筛选 + 稀疏合并 OOM 防护）、沙箱 SVG、HTML（自适应 / 手机 390 / 桌面 1024 + 默认离线/按需联网开关 + 原生页内查找 + JS 控制台报错一键「让 AI 修复」）、Markdown、PDF、代码、图片与 ZIP / TAR 压缩包；支持按项目空间筛选的全局跨源检索（聊天记录 / 长期记忆库 / 工作区文件）
- **长期记忆库、16MB 会话无损收敛与加密备份**：支持 AI 提取/浏览/有界读取/无损重命名跨会话长期记忆，16MB 会话算术分级收敛与上下文边界迁移防重启丢会话；支持 AES-256-GCM 加密本地备份与 WebDAV 同步（覆盖设置、会话、记忆、角色卡、项目空间与收藏夹，恢复前预校验、保留旧版偏好且支持失败原子回滚）
- **多步工作流宏、工具集方案与安全边界**：支持编排一键执行的多步工作流宏与提示词变量表单；支持按工具独立配置 `ALLOW` / `ASK` / `FORBID` 及一键切换工具集方案（纯聊天 / 轻量阅读 / 开发调试 / 全能模式）；内置脱敏调试日志导出

### 界面、语音与内置终端

- **Claude 手机版 1:1 视觉与三轨字体**：暖纸 `#FAF9F5` / 暖炭 `#262624` / 纯黑 AMOLED 旗舰主题（并支持 Material 3 动态取色、多套 WCAG AA 预设主题与自定义字体），全应用统一 `Anthropic Serif` 衬线正文 + `Google Sans Flex` 界面无衬线 + 100% `JetBrains Mono` 代码等宽字体，冷启动零主线程阻塞
- M3L 富文本渲染：Markdown（含 GitHub 风格 Callout 提示卡片与流式安全 `<details>` 折叠块）、LaTeX 公式（容错与像素上限保护）、TextMate 代码高亮、可交互排序表格与任务列表
- 智能系统语音朗读（TTS），支持按段播报与语速调节
- 内嵌 VT100 终端模拟器与实时沙箱通道状态标识

## 系统要求

- Android 8.0（API 26）及以上（推荐 Android 11+ 以启用无障碍原生截屏）
- `arm64-v8a` 架构（适配华为 Mate 80 / 卓易通 Android 16 容器及主流 ARM64 设备）
- 约 200 MB 存储空间（含内置 Linux rootfs、Termux bootstrap 与工具链资产）

## 安装与更新

### 首次安装（华为 Mate 80 / 卓易通容器）

1. 前往 [Releases](https://github.com/adgry/MaLingAgent/releases) 下载最新的 `MaLingAgent-*-arm64-release.apk`（建议同时核对附带的 `.sha256` 校验文件）。
2. 在系统或卓易通容器中打开 APK 完成安装；如首次安装未知来源应用，请按系统提示允许「安装未知应用」。
3. 各正式版本采用同一发布签名证书，后续可直接覆盖升级，无需卸载重装。

### 应用内检查更新

1. 打开「码灵助手」→ **设置** → **关于** → **检查更新**（可在 **更新线路与代理设置** 预先配置线路模式、`http://` / `socks5://` 应用内代理或自定义 HTTPS 镜像；华为鸿蒙 7.0 卓易通容器未自动走系统代理时建议在此填写代理地址）。
2. 若检测到新版本，可查看更新日志与安装包体积，点击 **下载并安装** 自动完成多源竞速测速、4 路 Range 分片断点下载、SHA-256 校验并拉起系统安装器；下载过程中实时显示已下载大小、网速、进度与当前线路并发数，并支持随时 **切换线路**（保留已完成分片断点续传）。
3. 如遇容器限制无法拉起安装器或网络波动，可点击弹窗内的 **浏览器打开 Release** 跳转下载。

## 快速上手

1. 启动应用，进入 **设置 > 提供商**，配置任一模型提供商的 API Key（或添加自定义 OpenAI 兼容端点，并可按需设置自定义推理开关与参考单价）。
2. 进入 **设置 > 工具与权限**，查看内置 Ubuntu 沙箱、Termux/BusyBox、无障碍服务与 SSH 状态，按需授权无障碍服务。
3. 按需要调整工具集预设或单工具权限（建议保持高危工具为 `ASK`）。
4. 回到聊天界面，即可使用单模型对话、双模型竞技场、多步工作流宏、离线工作区检索与全屏文件/成品预览完成真实手机端工程任务。

## 内置工具

| 类别 | 工具 |
|---|---|
| 文件系统 | `fs_read` `fs_write` `fs_edit` `fs_list` `fs_delete` `fs_copy` `fs_move` `fs_mkdir` `fs_rename` `fs_grep` `fs_find` `fs_chmod` `fs_head` `fs_tail` `fs_stat` `fs_wc` |
| 执行与构建 | `shell_exec` `linux_exec` `python_run` `node_run` `sandbox_pkg_install` `apk_build` `jar_build` `native_build` `pipeline_run` `bg_list` `bg_kill` |
| 网络与搜索 | `http_request` `web_search` `browser_render` `open_url` `wifi_state` |
| SSH 远程 | `ssh_exec` `ssh_forward` |
| 应用与设备 | `app_list` `app_open` `ui_snapshot` `ui_tap` `ui_back` `ui_home` `ui_scroll` `screenshot_take` `notify` `notify_post` `clipboard_get` `clipboard_write` `vibrate` `alarm_set` `calendar_list` `calendar_add` `calendar_open` `share_content` `device_info` |
| 媒体处理 | `image_generate` `video_generate` `video_status` `image_info` `image_convert` |
| 记忆与技能 | `memory_save` `memory_read` `workspace_rag_search` `skill_list` `skill_read` |

## 扩展机制

- **MCP 服务器与自定义工具**：支持 Streamable HTTP / SSE 协议、严格同源端点校验、自动发现工具，内置 **MCP 服务器在线健康检测与工具试跑面板**（Schema 预览 + JSON 参数骨架预填 + 实时调用结果），并支持自定义 Shell 工具就地编辑。
- **HTTP 插件**：JSON 描述 API 到模型工具的映射；安装包内置示例位于 `app/src/main/assets/plugins/`（`builtin_exchange.json`、`builtin_ip.json`、`builtin_weather.json`），远程市场索引对接 `adgry/MaLingAgent`。
- **技能包（SKILL.md）**：内置示例位于 `app/src/main/assets/skills/`（`android.md`、`prompt.md`、`writing.md`），应用内 **设置 > 关于 > 插件与技能开发文档** 提供完整编写说明。

## 从源码构建

环境要求：

- JDK 21
- Android SDK（`compileSdk` 37）
- Gradle / AGP 9.4.0 / Kotlin 2.4.10（由 Wrapper 与 Version Catalog 自动解析）

```bash
git clone https://github.com/adgry/MaLingAgent.git
cd MaLingAgent
./gradlew :app:testDebugUnitTest :app:assembleDebug --no-daemon
```

> 当前主干已通过 **517 项单元测试（72 个测试套件）**，覆盖 Agent 引擎、提供商流式协议、离线文档与 HTML 沙箱、工作区检索、加密备份、应用内安全更新与核心 UI 逻辑。

Release 签名构建通过环境变量注入 PKCS12 密钥库：

```bash
export ML_KEYSTORE_PATH=/path/to/release-keystore.p12
export ML_KEYSTORE_PASSWORD=***
export ML_KEY_ALIAS=maling
export ML_KEY_PASSWORD=***
./gradlew :app:assembleRelease --no-daemon
```

推送 `v*` 标签将自动触发 GitHub Actions 工作流 `MaLingAgent Cloud Build`，完成单测、签名构建、`.sha256` 生成并创建 `码灵助手 $TAG` Release。

## 项目结构

```text
app/src/main/
├── assets/                 # 内置 rootfs、Termux bootstrap、proot/busybox、插件与技能
├── java/cn/adgry/maling/latex/
└── kotlin/cn/adgry/maling/
    ├── agent/              # Agent 循环引擎、权限仲裁、上下文预算分析、工具注册表
    ├── data/               # 会话、收藏夹、检查点、BM25 RAG、备份/WebDAV、导入导出、设置与技能仓储
    ├── m3l/                # M3L 富文本渲染（Markdown / LaTeX / TextMate）
    ├── plugin/             # HTTP 插件执行器
    ├── preview/            # 多格式文档/压缩包/图表/成品画布渲染与 HTML 沙箱拦截
    ├── provider/           # 模型提供商适配、故障转移链、模型能力表与 MCP 客户端
    ├── service/            # 无障碍自动化服务与 Agent 前台保活服务
    ├── shell/              # 免提权执行链（PRoot / Termux / SSH / ShellAccess）
    ├── term/               # VT100 终端模拟器内核
    ├── theme/              # Material 3 主题、高对比配色与自定义字体
    ├── tools/              # 内置工具与静态工具链
    ├── ui/                 # Jetpack Compose 界面（聊天 / 竞技场 / 工作区 / 终端 / 统计 / 设置）
    └── util/               # 更新引擎、计费与预算评估、排行榜、行级 Diff、TTS 与更新日志
```

## 致谢

- [LobeHub icons](https://icons.lobehub.com)（MIT）— 模型品牌矢量图标
- [OpenMinis](https://github.com/openminis) — VT 终端模拟器内核参考
- [rikkahub](https://github.com/rikkahub/rikkahub) / [rikkahub-agent-pure](https://github.com/wuyhong715/rikkahub-agent-pure) — Agent 工程设计参考
- [taixu](https://github.com/wkbin/taixu) — Agent 工具设计参考
- [proot](https://proot-me.github.io/) — 用户态 Linux 沙箱

## 许可证

遵循 [MIT License](LICENSE) 开源。仓库根目录 [LICENSE](LICENSE) 完整保留原始 MIT 版权与许可声明。
