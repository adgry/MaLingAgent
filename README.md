# 码灵助手 (MaLingAgent)

免提权 Android 原生 AI Agent 应用，专为 **华为 Mate 80（HarmonyOS 7.0 + 卓易通 Android 16 容器）** 等无 Root、免额外 ADB 授权的普通设备深度适配与重构。模型通过真实工具在手机端完成任务——读写工作区文件、运行 Linux 沙箱与内置终端、连接 SSH 远程主机、抓取网页、执行无障碍读屏与截屏，而非仅输出对话文本。

> **v1.2.0 全屏预览与高速更新版**：新增全屏多格式文件预览（Word `.docx`、PPT `.pptx`、Excel `.xlsx` / `.csv` / `.tsv`、HTML / SVG、Markdown、PDF 及代码/图片，打通工作区与聊天消息文件芯片双入口），并重构多源竞速 + 4 路 HTTP Range 分片断点续传更新引擎（含实时网速/线路切换及卓易通容器可选应用内代理与自定义 HTTPS 镜像）。延续内置「奸商破甲 V5.1」系统提示词与 6 个技能包。

<p align="center">
  <img alt="Kotlin" src="https://img.shields.io/badge/Kotlin-2.4-7F52FF">
  <img alt="Compose" src="https://img.shields.io/badge/Jetpack%20Compose-M3-4285F4">
  <img alt="API" src="https://img.shields.io/badge/Android-8.0%2B-3DDC84">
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

- **零 Root / 免提权依赖**：彻底剥离提权通道与冗余录音权限，开箱即用于鸿蒙兼容容器与普通非 Root 手机。
- **免提权多层执行链**：按优先级自动调度 `可选 AXS 桥接` > `PRoot Ubuntu 24.04` > `内嵌 Termux / musl BusyBox` > `本地工作区沙箱`（应用内本地终端与 `linux_exec` 始终走 `PRoot Ubuntu` > `内嵌 Termux / BusyBox` > `本地工作区沙箱`），默认工作区支持 `/sdcard/MaLing` 与应用私有工作区。
- **无障碍原生截屏与 UI 自动化**：通过 `MlAccessibilityService` 对接 Android 11+ 原生 `takeScreenshot` 与无障碍节点树能力，无需额外 ADB 授权即可完成读屏、点击、滑动与截图。
- **高速应用内更新闭环**：内置对接 GitHub Releases（`adgry/MaLingAgent`）的多源并发探速竞速、4 路 HTTP Range 分片并发断点续传、低速自动熔断切源、`.sha256` 摘要校验（失败自动清理损坏包）与 `FileProvider` 安全安装能力；支持应用内 `http://` / `socks5://` 代理与自定义 HTTPS 镜像前缀（适配华为鸿蒙 7.0 卓易通容器未自动接管系统代理的场景），并提供浏览器兜底入口。

## 功能特性

### 多提供商接入

- 内置 OpenAI、Anthropic、Google、DeepSeek、智谱、通义、月之暗面、OpenRouter、Ollama 等提供商预设，支持任意 OpenAI 兼容端点
- 会话级模型切换与上下文窗口档位选择
- 多档推理力度调节与 Anthropic 扩展思考（thinking）回传展示

### 系统提示词与安全边界

- 自定义系统提示词：支持设置页直接编辑或导入 `.txt` / `.md` / `.json` 文件
- 优先级：会话角色卡设定 > 全局自定义 > 内置默认
- 工具调用安全边界（默认开启，可开关）：约束破坏性命令、隐私外传与工作区外写入风险

### 权限体系与 Agent 工程

- 每个工具支持独立配置 `ALLOW`（直接执行）/ `ASK`（执行前弹窗确认）/ `FORBID`（禁止执行）
- 流式 SSE 响应、多工具并行调用、失败重试与步数控制
- 上下文自动压缩并保留失败记忆，避免重复试错
- 脱敏调试日志导出（`设置 > 关于 > 导出调试日志` 自动过滤密钥与 Token）

### 界面与终端

- Material 3 动态取色与多套预设主题，支持深色模式与 AMOLED
- M3L 富文本渲染：Markdown、LaTeX 公式、TextMate 代码高亮、表格
- **全屏多格式文件预览**：支持工作区列表与聊天消息工具/回复芯片双入口一键预览 Word（`.docx`）、PPT（`.pptx`）、Excel（`.xlsx` / `.csv` / `.tsv`）、HTML / SVG（沙箱内同目录资源加载 + 渲染/源码切换）、Markdown（M3L 富渲染 + 源码切换）、PDF（原生 `PdfRenderer` 分页与双指缩放）及代码、Diff 与图片，并支持单文件安全临时缓存分享至外部应用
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

1. 打开「码灵助手」→ **设置** → **关于** → **检查更新**（可在下方的 **更新线路与代理设置** 预先配置线路模式、`http://` / `socks5://` 应用内代理或自定义 HTTPS 镜像；华为鸿蒙 7.0 卓易通容器未自动走系统代理时建议在此填写代理地址）。
2. 若检测到新版本，可查看更新日志与安装包体积，点击 **下载并安装** 自动完成多源竞速测速、4 路 Range 分片断点下载、SHA-256 校验并拉起系统安装器；下载过程中实时显示已下载大小、网速、进度与当前线路并发数，并支持在弹窗内随时 **切换线路**（保留已完成分片断点续传）或调整 **代理设置**。
3. 如遇容器限制无法拉起安装器或网络波动，可点击弹窗内的 **浏览器打开 Release** 跳转下载。

## 快速上手

1. 启动应用，进入 **设置 > 提供商**，配置任一模型提供商的 API Key（或添加自定义 OpenAI 兼容端点）。
2. 进入 **设置 > 工具与权限**，查看内置 Ubuntu 沙箱、Termux/BusyBox、无障碍服务与 SSH 状态，按需授权无障碍服务。
3. 按需要调整工具默认策略与单工具权限（建议保持高危工具为 `ASK`）。
4. 回到聊天界面，选择模型即可下达文件整理、代码调试、终端排查或界面自动化任务。

## 内置工具

| 类别 | 工具 |
|---|---|
| 文件系统 | `fs_read` `fs_write` `fs_list` `fs_delete` `fs_copy` `fs_move` `fs_mkdir` `fs_rename` `fs_grep` `fs_find` `fs_chmod` `fs_head` `fs_tail` `fs_stat` `fs_wc` |
| 执行与构建 | `shell_exec` `linux_exec` `python_run` `node_run` `sandbox_pkg_install` `apk_build` `jar_build` `native_build` `pipeline_run` `bg_list` `bg_kill` |
| 网络与搜索 | `http_request` `web_search` `browser_render` `open_url` `wifi_state` |
| SSH 远程 | `ssh_exec` `ssh_forward` |
| 应用与设备 | `app_list` `app_open` `ui_snapshot` `ui_tap` `ui_back` `ui_home` `ui_scroll` `screenshot_take` `notify` `notify_post` `clipboard_get` `clipboard_write` `vibrate` `alarm_set` `calendar_list` `calendar_add` `calendar_open` `share_content` `device_info` |
| 媒体处理 | `image_generate` `video_generate` `video_status` `image_info` `image_convert` |
| 记忆与技能 | `memory_save` `memory_read` `skill_list` `skill_read` |

## 扩展机制

- **MCP 服务器**：支持 Streamable / SSE 协议与工具自动发现。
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
    ├── agent/              # Agent 循环引擎、权限仲裁、工具注册表
    ├── data/               # 会话、角色卡、设置、模型预设、技能与插件仓储
    ├── m3l/                # M3L 富文本渲染（Markdown / LaTeX / TextMate）
    ├── plugin/             # HTTP 插件执行器
    ├── preview/            # 多格式文档转 HTML、HTML 沙箱拦截与聊天文件检测
    ├── provider/           # 模型提供商适配与 MCP 客户端
    ├── service/            # MlAccessibilityService（无障碍自动化与截屏）
    ├── shell/              # 免提权执行链（PRoot / Termux / SSH / ShellAccess）
    ├── term/               # VT100 终端模拟器内核
    ├── theme/              # Material 3 主题与自定义字体
    ├── tools/              # 内置工具与静态工具链
    ├── ui/                 # Jetpack Compose 界面（聊天 / 设置 / 统计 / 终端 / 工作区）
    └── util/               # AppConfig、AppUpdate、DebugLog、CrashHandler 等
```

## 致谢

- 本项目基于采用 MIT 协议开源的 [Moirania/DevCodex](https://github.com/Moirania/DevCodex)（`Copyright (c) 2026 Moirania`）深度重构与独立演进。
- [LobeHub icons](https://icons.lobehub.com)（MIT）— 模型品牌矢量图标
- [OpenMinis](https://github.com/openminis) — VT 终端模拟器内核参考
- [rikkahub](https://github.com/rikkahub/rikkahub) / [rikkahub-agent-pure](https://github.com/wuyhong715/rikkahub-agent-pure) — Agent 工程设计参考
- [taixu](https://github.com/wkbin/taixu) — Agent 工具设计参考
- [proot](https://proot-me.github.io/) — 用户态 Linux 沙箱

## 许可证

遵循 [MIT License](LICENSE) 开源。仓库根目录完整保留原始 MIT 版权声明。
