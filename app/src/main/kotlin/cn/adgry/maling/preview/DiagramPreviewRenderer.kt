package cn.adgry.maling.preview

import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.Base64
import java.util.Locale

/**
 * A3 零 CDN 完全离线 SVG / Mermaid 图表渲染器与安全沙箱代码运行命令构造器。
 *
 * - 100% 离线自包含 HTML（绝不包含任何外部 `http://` / `https://` CDN 脚本或样式链接），并注入严格 CSP；
 * - Raw SVG 经过深度 XSS 清洗（清除 `<script>`、`on*` 事件属性、`javascript:`/`vbscript:`/`data:text/html` URI、
 *   `<foreignObject>` 与危险嵌入式标签），并包装为支持缩放/拖拽/主题切换/源码切换/复制导出的离线查看器；
 * - Mermaid 内置纯 JS + SVG 离线渲染引擎，支持 `flowchart`/`graph`（含方向、节点形状、箭头/标签、subgraph）、
 *   `sequenceDiagram`（participant/actor、消息箭头、自调用、Note、loop/alt/opt 区块）与 `pie`（标题、饼图与图例），
 *   遇到暂不支持的方言自动呈现带语法高亮的源码降级卡片；
 * - 沙箱代码运行命令使用纯 Base64 单引号载荷，杜绝引号/换行/命令替换等任何 Shell 注入风险。
 */
object DiagramPreviewRenderer {

    private const val MAX_RUNNABLE_CODE_BYTES = 64 * 1024

    private val PYTHON_LANGS = setOf("python", "py", "python3")
    private val SHELL_LANGS = setOf("sh", "bash", "zsh", "shell", "shellscript", "ash")
    private val JS_LANGS = setOf("js", "javascript", "node", "mjs", "cjs")

    private val SCRIPT_BLOCK_REGEX = Regex("(?is)<script\\b[^>]*>.*?</script\\s*>")
    private val SCRIPT_SELF_REGEX = Regex("(?is)<script\\b[^>]*/>|<script\\b[^>]*>")
    private val FOREIGN_OBJ_BLOCK_REGEX = Regex("(?is)<foreignObject\\b[^>]*>.*?</foreignObject\\s*>")
    private val FOREIGN_OBJ_SELF_REGEX = Regex("(?is)<foreignObject\\b[^>]*/>|<foreignObject\\b[^>]*>")
    private val SECURE_RANDOM = SecureRandom()
    private val DANGEROUS_PAIR_TAGS_REGEX = Regex(
        "(?is)<(img|iframe|object|embed|applet|audio|video|form|input|button|textarea|select)\\b[^>]*>.*?</\\1\\s*>",
    )
    private val DANGEROUS_SINGLE_TAGS_REGEX = Regex(
        "(?is)</?(img|iframe|object|embed|applet|meta|base|link|form|input|button|textarea|select)\\b[^>]*>",
    )
    private val DOCTYPE_ENTITY_REGEX = Regex("(?is)<!(?:DOCTYPE|ENTITY)\\b[^>]*>")
    private val ANIMATE_HREF_REGEX = Regex(
        "(?is)<(?:animate|animateTransform|animateMotion|set)\\b[^>]*attributeName\\s*=\\s*['\"]?\\s*(?:(?:xlink:)?href|on[a-zA-Z0-9_-]*)\\b[^>]*>(?:.*?</(?:animate|animateTransform|animateMotion|set)\\s*>)?",
    )
    private val EVENT_ATTR_REGEX = Regex(
        "(?is)(?<=[\\s/\"'])on[a-zA-Z0-9_-]+\\s*=\\s*(?:\"[^\"]*\"|'[^']*'|[^\\s>]+?(?=/?>|\\s|$))",
    )
    private val URI_ATTR_REGEX = Regex(
        "(?is)((?:xlink:)?href|src|action|formaction)\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s>]+))",
    )
    private val STYLE_ATTR_REGEX = Regex(
        "(?is)(style)\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)')",
    )
    private val STYLE_TAG_REGEX = Regex("(?is)(<style\\b[^>]*>)(.*?)(</style\\s*>)")
    private val HTML_ENTITY_DEC_REGEX = Regex("&#(\\d+);?")
    private val HTML_ENTITY_HEX_REGEX = Regex("&#[xX]([0-9a-fA-F]+);?")
    private val DANGEROUS_SCHEME_REGEX = Regex(
        "(?i)^\\s*(?:javascript|vbscript|livescript|mocha|data\\s*:\\s*text/html|data\\s*:\\s*image/svg\\+xml|file)\\s*:",
    )
    private val CSS_DANGEROUS_REGEX = Regex(
        "(?is)@import\\b[^;]*;?|expression\\s*\\([^)]*\\)|behavior\\s*:[^;\"']+|url\\s*\\(\\s*['\"]?\\s*(?:javascript|vbscript|data\\s*:\\s*text/html|https?:)[^)]*\\)",
    )

    /** 判定代码块语言是否支持在内置沙箱中运行（python/sh/bash/zsh/js/node）。 */
    fun isRunnableLanguage(lang: String): Boolean {
        val norm = normalizeLangToken(lang)
        return norm in PYTHON_LANGS || norm in SHELL_LANGS || norm in JS_LANGS
    }

    /** 判定代码块是否为支持离线可视化预览的图表语言（`svg` 或 `mermaid`）。 */
    fun isPreviewableDiagram(lang: String, source: String = ""): Boolean =
        normalizeDiagramKind(lang, source) != null

    /** 规范化图表种类：返回 `"svg"`、`"mermaid"` 或 `null`。 */
    fun normalizeDiagramKind(lang: String, source: String = ""): String? {
        val norm = normalizeLangToken(lang)
        return when {
            norm == "svg" -> "svg"
            norm == "mermaid" || norm == "mmd" -> "mermaid"
            (norm == "xml" || norm == "html" || norm.isEmpty()) && looksLikeRawSvg(source) -> "svg"
            else -> null
        }
    }

    private fun looksLikeRawSvg(source: String): Boolean {
        val trimmed = source.trimStart()
        return trimmed.startsWith("<svg", ignoreCase = true) ||
            (trimmed.startsWith("<?xml", ignoreCase = true) && trimmed.contains("<svg", ignoreCase = true))
    }

    private fun normalizeLangToken(lang: String): String =
        lang.trim().lowercase(Locale.ROOT).substringBefore(' ')

    /**
     * 为代码片段构造零注入风险的沙箱执行命令（单引号 Base64 载荷，不依赖 `/tmp`）。
     *
     * 不支持的语言、空代码或超过 64KB 时返回 `null`。
     */
    fun buildSandboxRunCommand(lang: String, code: String): String? {
        if (code.isBlank()) return null
        val norm = normalizeLangToken(lang)
        if (!isRunnableLanguage(norm)) return null

        val rawBytes = code.toByteArray(StandardCharsets.UTF_8)
        if (rawBytes.size > MAX_RUNNABLE_CODE_BYTES) return null
        val b64 = Base64.getEncoder().encodeToString(rawBytes)

        return when (norm) {
            in PYTHON_LANGS ->
                "_PY=\$(command -v python3 || command -v python) || { echo 'ERROR: 沙箱未安装 python3/python'; exit 127; }; " +
                    "\"\$_PY\" -c 'import base64,sys; exec(compile(base64.b64decode(sys.argv[1]).decode(\"utf-8\"),\"<snippet>\",\"exec\"),{\"__name__\":\"__main__\"})' '$b64'"

            in JS_LANGS ->
                "_NODE=\$(command -v node || command -v nodejs) || { echo 'ERROR: 沙箱未安装 node'; exit 127; }; " +
                    "\"\$_NODE\" -e 'const c=Buffer.from(process.argv[1],\"base64\").toString(\"utf8\"); new Function(\"require\",\"module\",\"exports\",c)(require,module,exports);' '$b64'"

            "zsh" ->
                "_SH=\$(command -v zsh || command -v bash || command -v sh) || { echo 'ERROR: 未找到可用 shell'; exit 127; }; " +
                    "printf '%s' '$b64' | base64 -d | \"\$_SH\" -s"

            "bash" ->
                "_SH=\$(command -v bash || command -v sh) || { echo 'ERROR: 未找到可用 shell'; exit 127; }; " +
                    "printf '%s' '$b64' | base64 -d | \"\$_SH\" -s"

            in SHELL_LANGS ->
                "_SH=\$(command -v sh || command -v bash) || { echo 'ERROR: 未找到可用 shell'; exit 127; }; " +
                    "printf '%s' '$b64' | base64 -d | \"\$_SH\" -s"

            else -> null
        }
    }

    /** 建议保存代码输出到工作区时的默认文件名。 */
    fun suggestedOutputFileName(lang: String, timestampMs: Long = System.currentTimeMillis()): String {
        val tag = when (normalizeLangToken(lang)) {
            in PYTHON_LANGS -> "py"
            in JS_LANGS -> "js"
            in SHELL_LANGS -> "sh"
            else -> "run"
        }
        return "run_${tag}_${timestampMs % 100000}.txt"
    }

    /**
     * 深度清洗原始 SVG，消除 XSS 与脚本执行面：
     * - 移除 `<script>`、`<foreignObject>`、`<iframe>`/`<object>`/`<embed>`、`<!DOCTYPE>`/`<!ENTITY>`；
     * - 移除所有 `on*` 事件属性（循环消除直到收敛）；
     * - 阻断 `javascript:` / `vbscript:` / `data:text/html` / `file:` 及外部 `http(s)://` 资源引用（含 HTML 实体绕过解码）；
     * - 清洗内联 `style` 与 `<style>` 中的 `@import` / `expression(...)` / 危险 `url(...)`。
     */
    fun sanitizeSvg(rawSvg: String): String {
        var s = rawSvg.replace('\u0000', ' ')
        s = DOCTYPE_ENTITY_REGEX.replace(s, "")

        // 循环移除危险标签与事件属性，防止嵌套构造绕过
        repeat(3) {
            val prev = s
            s = SCRIPT_BLOCK_REGEX.replace(s, "")
            s = SCRIPT_SELF_REGEX.replace(s, "")
            s = FOREIGN_OBJ_BLOCK_REGEX.replace(s, "")
            s = FOREIGN_OBJ_SELF_REGEX.replace(s, "")
            s = ANIMATE_HREF_REGEX.replace(s, "")
            s = DANGEROUS_PAIR_TAGS_REGEX.replace(s, "")
            s = DANGEROUS_SINGLE_TAGS_REGEX.replace(s, "")
            s = EVENT_ATTR_REGEX.replace(s, " ")
            if (s == prev) return@repeat
        }

        // 清洗 href / xlink:href / src 等 URI 属性
        s = URI_ATTR_REGEX.replace(s) { m ->
            val attrName = m.groupValues[1]
            val rawVal = m.groupValues[2].ifEmpty { m.groupValues[3].ifEmpty { m.groupValues[4] } }
            if (isDangerousUri(rawVal)) {
                "$attrName=\"\""
            } else {
                m.value
            }
        }

        // 清洗 style 属性与 <style> 标签内容
        s = STYLE_ATTR_REGEX.replace(s) { m ->
            val attrName = m.groupValues[1]
            val rawVal = m.groupValues[2].ifEmpty { m.groupValues[3] }
            val cleaned = CSS_DANGEROUS_REGEX.replace(rawVal, "")
            "$attrName=\"${cleaned.replace("\"", "&quot;")}\""
        }
        s = STYLE_TAG_REGEX.replace(s) { m ->
            val open = m.groupValues[1]
            val body = CSS_DANGEROUS_REGEX.replace(m.groupValues[2], "")
            val close = m.groupValues[3]
            "$open$body$close"
        }

        return s.trim()
    }

    private fun isDangerousUri(raw: String): Boolean {
        val decoded = decodeHtmlEntities(raw)
            .filter { it.code >= 0x20 && it != '\u007F' }
            .replace(" ", "")
            .replace("\t", "")
            .trim()
        if (decoded.isEmpty()) return false
        if (DANGEROUS_SCHEME_REGEX.containsMatchIn(decoded)) return true
        // 离线预览同时拦截外部 http(s):// 资源加载，但允许内部片段 #id 与安全位图 data:image/png|jpeg|webp|gif
        val lower = decoded.lowercase(Locale.ROOT)
        if (lower.startsWith("http://") || lower.startsWith("https://") || lower.startsWith("//")) return true
        if (lower.startsWith("data:") &&
            !lower.startsWith("data:image/png") &&
            !lower.startsWith("data:image/jpeg") &&
            !lower.startsWith("data:image/webp") &&
            !lower.startsWith("data:image/gif")
        ) {
            return true
        }
        return false
    }

    private fun decodeHtmlEntities(input: String): String {
        var out = input
        out = HTML_ENTITY_HEX_REGEX.replace(out) { m ->
            val cp = m.groupValues[1].toIntOrNull(16) ?: return@replace ""
            if (cp in 1..0x10FFFF) String(Character.toChars(cp)) else ""
        }
        out = HTML_ENTITY_DEC_REGEX.replace(out) { m ->
            val cp = m.groupValues[1].toIntOrNull(10) ?: return@replace ""
            if (cp in 1..0x10FFFF) String(Character.toChars(cp)) else ""
        }
        return out
            .replace("&colon;", ":", ignoreCase = true)
            .replace("&tab;", "\t", ignoreCase = true)
            .replace("&newline;", "\n", ignoreCase = true)
    }

    /** 按 kind (`"svg"` / `"mermaid"`) 分发生成完全离线的自包含 HTML 页面。 */
    fun renderHtml(kind: String, source: String, darkTheme: Boolean, amoled: Boolean = false): String =
        when (normalizeDiagramKind(kind, source)) {
            "svg" -> renderSvgHtml(source, darkTheme, amoled = amoled)
            else -> renderMermaidHtml(source, darkTheme, amoled = amoled)
        }

    /** 将清洗后的 Raw SVG 包装为完全离线 HTML 查看器（`showToolbar = false` 时输出零脚本纯净居中矢量画布）。 */
    fun renderSvgHtml(
        rawSvg: String,
        darkTheme: Boolean,
        title: String = "SVG 预览",
        amoled: Boolean = false,
        showToolbar: Boolean = true,
    ): String {
        val safeSvg = sanitizeSvg(rawSvg)
        val hasSvgTag = safeSvg.contains("<svg", ignoreCase = true)
        val bodySvg = if (hasSvgTag) {
            safeSvg
        } else {
            "<div class='fallback-card'><h3>无法识别有效的 SVG 标签</h3><pre class='src-pre'>${escapeHtml(safeSvg)}</pre></div>"
        }
        val b64 = Base64.getEncoder().encodeToString(safeSvg.toByteArray(StandardCharsets.UTF_8))
        return buildViewerShell(
            title = title,
            badge = "SVG",
            darkTheme = darkTheme,
            amoled = amoled,
            showToolbar = showToolbar,
            sourceB64 = b64,
            initialStageHtml = bodySvg,
            bootstrapJs = SVG_BOOTSTRAP_JS,
        )
    }

    /**
     * 将 Mermaid 源码包装为完全离线自包含 HTML（内嵌零依赖纯 JS + SVG 渲染引擎）。
     *
     * 保证生成的 HTML 中绝不包含任何外部 `http://` / `https://` 链接，并通过 Base64 载荷彻底阻断 `</script>` 注入。
     */
    fun renderMermaidHtml(
        mermaidSource: String,
        darkTheme: Boolean,
        title: String = "Mermaid 图表",
        amoled: Boolean = false,
    ): String {
        val b64 = Base64.getEncoder().encodeToString(mermaidSource.toByteArray(StandardCharsets.UTF_8))
        return buildViewerShell(
            title = title,
            badge = "Mermaid",
            darkTheme = darkTheme,
            amoled = amoled,
            showToolbar = true,
            sourceB64 = b64,
            initialStageHtml = "",
            bootstrapJs = MERMAID_ENGINE_JS,
        )
    }

    private fun escapeHtml(text: String): String = text
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&#39;")

    private fun generateCspNonce(): String {
        val bytes = ByteArray(16)
        SECURE_RANDOM.nextBytes(bytes)
        val sb = StringBuilder(32)
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            sb.append(HEX_CHARS[v ushr 4]).append(HEX_CHARS[v and 0x0F])
        }
        return sb.toString()
    }

    private val HEX_CHARS = charArrayOf('0', '1', '2', '3', '4', '5', '6', '7', '8', '9', 'a', 'b', 'c', 'd', 'e', 'f')

    private fun buildViewerShell(
        title: String,
        badge: String,
        darkTheme: Boolean,
        amoled: Boolean = false,
        showToolbar: Boolean = true,
        sourceB64: String,
        initialStageHtml: String,
        bootstrapJs: String,
    ): String {
        val nonce = generateCspNonce()
        val useAmoled = darkTheme && amoled
        val bg = when {
            useAmoled -> "#000000"
            darkTheme -> "#262624"
            else -> "#FAF9F5"
        }
        val surface = when {
            useAmoled -> "#121210"
            darkTheme -> "#2F2E2B"
            else -> "#FFFFFF"
        }
        val border = when {
            useAmoled -> "#292826"
            darkTheme -> "#3E3D3A"
            else -> "#E5E1D6"
        }
        val text = if (darkTheme) "#ECEBE6" else "#141413"
        val muted = when {
            useAmoled -> "#96948E"
            darkTheme -> "#9E9C96"
            else -> "#6E6A63"
        }
        val accent = if (darkTheme) "#D97757" else "#B85635"
        val badgeBg = if (darkTheme) "rgba(217, 119, 87, 0.16)" else "rgba(184, 86, 53, 0.12)"
        val nodeFill = when {
            useAmoled -> "#1A1A18"
            darkTheme -> "#33312D"
            else -> "#F6EFE8"
        }
        val nodeStroke = accent
        val subFill = when {
            useAmoled -> "#121210"
            darkTheme -> "#1F1E1D"
            else -> "#F2EFE7"
        }
        val subStroke = when {
            useAmoled -> "#3A3936"
            darkTheme -> "#52504B"
            else -> "#CFC9BC"
        }
        val edgeStroke = if (darkTheme) "#A8A59E" else "#6E6A63"
        val gridDot = when {
            useAmoled -> "#1F1E1C"
            darkTheme -> "#34332F"
            else -> "#E5E1D6"
        }

        val template = if (showToolbar) VIEWER_HTML_TEMPLATE else STATIC_SVG_HTML_TEMPLATE
        return template
            .replace("__CSP_NONCE__", nonce)
            .replace("__TITLE__", escapeHtml(title))
            .replace("__BADGE__", escapeHtml(badge))
            .replace("__DARK__", if (darkTheme) "true" else "false")
            .replace("__BG__", bg)
            .replace("__SURFACE__", surface)
            .replace("__BORDER__", border)
            .replace("__TEXT__", text)
            .replace("__MUTED__", muted)
            .replace("__ACCENT__", accent)
            .replace("__BADGE_BG__", badgeBg)
            .replace("__NODE_FILL__", nodeFill)
            .replace("__NODE_STROKE__", nodeStroke)
            .replace("__SUB_FILL__", subFill)
            .replace("__SUB_STROKE__", subStroke)
            .replace("__EDGE_STROKE__", edgeStroke)
            .replace("__GRID_DOT__", gridDot)
            .replace("__SOURCE_B64__", sourceB64)
            .replace("__INITIAL_STAGE__", initialStageHtml)
            .replace("__BOOTSTRAP_JS__", bootstrapJs)
    }

    private val STATIC_SVG_HTML_TEMPLATE = """
<!doctype html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=5,user-scalable=yes">
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'nonce-__CSP_NONCE__'; img-src data:;">
<title>__TITLE__</title>
<style nonce="__CSP_NONCE__">
  :root {
    --bg: __BG__;
    --surface: __SURFACE__;
    --border: __BORDER__;
    --text: __TEXT__;
    --muted: __MUTED__;
    --accent: __ACCENT__;
    --grid-dot: __GRID_DOT__;
  }
  * { box-sizing: border-box; }
  html, body {
    margin: 0; padding: 0; width: 100%; min-height: 100%;
    background: var(--bg); color: var(--text);
    font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, "PingFang SC", "HarmonyOS Sans SC", sans-serif;
  }
  .viewport {
    min-height: 100vh; width: 100%;
    display: flex; align-items: center; justify-content: center;
    padding: 20px; overflow: auto; -webkit-overflow-scrolling: touch;
    background-image: radial-gradient(var(--grid-dot) 1px, transparent 1px);
    background-size: 18px 18px;
  }
  .stage {
    margin: auto; max-width: 100%;
    display: flex; align-items: center; justify-content: center;
  }
  .stage svg {
    display: block; max-width: 100%; height: auto;
  }
  .src-pre {
    margin: 0; padding: 14px; border-radius: 10px;
    background: var(--surface); border: 1px solid var(--border);
    font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
    font-size: 12.5px; line-height: 1.55; white-space: pre-wrap; word-break: break-word;
    color: var(--text);
  }
  .fallback-card {
    max-width: 680px; width: 100%; padding: 16px; border-radius: 12px;
    background: var(--surface); border: 1px solid var(--border);
  }
  .fallback-card h3 { margin: 0 0 6px; font-size: 14px; color: var(--accent); }
</style>
</head>
<body>
<div class="viewport">
  <div class="stage">__INITIAL_STAGE__</div>
</div>
</body>
</html>
""".trimIndent()

    private val VIEWER_HTML_TEMPLATE = """
<!doctype html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=4,user-scalable=yes">
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'nonce-__CSP_NONCE__'; script-src 'nonce-__CSP_NONCE__'; img-src data:;">
<title>__TITLE__</title>
<style nonce="__CSP_NONCE__">
  :root {
    --bg: __BG__;
    --surface: __SURFACE__;
    --border: __BORDER__;
    --text: __TEXT__;
    --muted: __MUTED__;
    --accent: __ACCENT__;
    --node-fill: __NODE_FILL__;
    --node-stroke: __NODE_STROKE__;
    --sub-fill: __SUB_FILL__;
    --sub-stroke: __SUB_STROKE__;
    --edge-stroke: __EDGE_STROKE__;
    --grid-dot: __GRID_DOT__;
  }
  * { box-sizing: border-box; }
  html, body {
    margin: 0; padding: 0; width: 100%; height: 100%;
    background: var(--bg); color: var(--text);
    font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, "PingFang SC", "HarmonyOS Sans SC", sans-serif;
    overflow: hidden;
  }
  .toolbar {
    position: fixed; top: 0; left: 0; right: 0; z-index: 20;
    height: 44px; padding: 0 10px;
    display: flex; align-items: center; gap: 6px;
    background: var(--surface); border-bottom: 1px solid var(--border);
  }
  .badge {
    font-size: 11px; font-weight: 700; letter-spacing: 0.3px;
    padding: 2px 7px; border-radius: 6px;
    color: var(--accent); background: __BADGE_BG__;
    white-space: nowrap;
  }
  .diag-kind {
    font-size: 12px; color: var(--muted); overflow: hidden; text-overflow: ellipsis; white-space: nowrap;
    flex: 1;
  }
  .btn {
    border: 1px solid var(--border); background: var(--bg); color: var(--text);
    border-radius: 7px; padding: 4px 9px; font-size: 12px; line-height: 1.2;
    cursor: pointer; white-space: nowrap; user-select: none;
  }
  .btn:active { opacity: 0.72; }
  .viewport {
    position: fixed; top: 44px; left: 0; right: 0; bottom: 0;
    overflow: auto; -webkit-overflow-scrolling: touch;
    background-image: radial-gradient(var(--grid-dot) 1px, transparent 1px);
    background-size: 18px 18px;
  }
  .stage-wrap {
    display: flex;
    min-width: 100%;
    min-height: 100%;
    padding: 24px;
  }
  .stage-sizer {
    margin: auto;
    position: relative;
    flex-shrink: 0;
  }
  .stage {
    transform-origin: left top;
    transition: transform 0.12s ease-out;
    display: inline-block;
  }
  .stage svg {
    display: block; max-width: none; height: auto;
  }
  .src-pre {
    margin: 0; padding: 14px; border-radius: 10px;
    background: var(--surface); border: 1px solid var(--border);
    font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
    font-size: 12.5px; line-height: 1.55; white-space: pre; overflow-x: auto;
    color: var(--text);
  }
  .fallback-card {
    max-width: 680px; width: 100%; padding: 16px; border-radius: 12px;
    background: var(--surface); border: 1px solid var(--border);
  }
  .fallback-card h3 { margin: 0 0 6px; font-size: 14px; color: var(--accent); }
  .fallback-card p { margin: 0 0 10px; font-size: 12px; color: var(--muted); }
  .kw { color: var(--accent); font-weight: 600; }
  .cm { color: var(--muted); font-style: italic; }
  .str { color: #22C55E; }
</style>
</head>
<body>
<div class="toolbar">
  <span class="badge">__BADGE__</span>
  <span class="diag-kind" id="ml-subtitle">离线渲染</span>
  <button class="btn" id="btn-zout" type="button">-</button>
  <button class="btn" id="btn-zreset" type="button">100%</button>
  <button class="btn" id="btn-zin" type="button">+</button>
</div>
<div class="viewport" id="ml-viewport">
  <div class="stage-wrap">
    <div class="stage-sizer" id="ml-sizer">
      <div class="stage" id="ml-stage">__INITIAL_STAGE__</div>
    </div>
  </div>
</div>
<script id="ml-source-b64" type="application/octet-stream">__SOURCE_B64__</script>
<script nonce="__CSP_NONCE__">
(function() {
  var DARK = __DARK__;
  var b64El = document.getElementById('ml-source-b64');
  var rawB64 = (b64El ? b64El.textContent : '').trim();
  function decodeUtf8B64(str) {
    if (!str) return '';
    try {
      var bin = atob(str);
      var bytes = new Uint8Array(bin.length);
      for (var i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
      if (typeof TextDecoder !== 'undefined') return new TextDecoder('utf-8').decode(bytes);
      return decodeURIComponent(escape(bin));
    } catch (e) {
      return '';
    }
  }
  var RAW_SOURCE = decodeUtf8B64(rawB64);
  var stage = document.getElementById('ml-stage');
  var sizer = document.getElementById('ml-sizer');
  var subtitle = document.getElementById('ml-subtitle');
  var zoom = 1;
  var baseW = 0;
  var baseH = 0;

  function syncBaseSize() {
    if (!stage) return;
    var svgEl = stage.querySelector ? stage.querySelector('svg') : null;
    if (svgEl) {
      var wRaw = String(svgEl.getAttribute('width') || '').trim();
      var hRaw = String(svgEl.getAttribute('height') || '').trim();
      var wAttr = /%$/.test(wRaw) ? NaN : parseFloat(wRaw);
      var hAttr = /%$/.test(hRaw) ? NaN : parseFloat(hRaw);
      if (wAttr > 0 && hAttr > 0) {
        baseW = wAttr;
        baseH = hAttr;
      } else {
        var vb = String(svgEl.getAttribute('viewBox') || '').trim().split(/[\s,]+/);
        if (vb.length === 4 && parseFloat(vb[2]) > 0 && parseFloat(vb[3]) > 0) {
          baseW = parseFloat(vb[2]);
          baseH = parseFloat(vb[3]);
        }
      }
    }
    if ((!baseW || !baseH) && stage.scrollWidth > 0 && stage.scrollHeight > 0) {
      baseW = stage.scrollWidth;
      baseH = stage.scrollHeight;
    }
  }

  function applyZoom(next) {
    syncBaseSize();
    zoom = Math.max(0.35, Math.min(3.5, next));
    stage.style.transform = 'scale(' + zoom.toFixed(2) + ')';
    if (sizer && baseW > 0 && baseH > 0) {
      sizer.style.width = Math.ceil(baseW * zoom) + 'px';
      sizer.style.height = Math.ceil(baseH * zoom) + 'px';
    }
    document.getElementById('btn-zreset').textContent = Math.round(zoom * 100) + '%';
  }
  function escXml(s) {
    return String(s || '')
      .replace(/&/g, '&amp;')
      .replace(/</g, '&lt;')
      .replace(/>/g, '&gt;')
      .replace(/"/g, '&quot;')
      .replace(/'/g, '&#39;');
  }
  function highlightSource(src) {
    var escaped = escXml(src);
    return escaped
      .replace(/(^|\n)(%%[^\n]*)/g, '$1<span class="cm">$2</span>')
      .replace(/\b(flowchart|graph|subgraph|end|sequenceDiagram|participant|actor|Note|loop|alt|else|opt|par|pie|title|showData|classDef|style)\b/g, '<span class="kw">$1</span>')
      .replace(/(&quot;[^&]*?&quot;)/g, '<span class="str">$1</span>');
  }

  document.getElementById('btn-zout').addEventListener('click', function() { applyZoom(zoom - 0.2); });
  document.getElementById('btn-zin').addEventListener('click', function() { applyZoom(zoom + 0.2); });
  document.getElementById('btn-zreset').addEventListener('click', function() { applyZoom(1); });
  __BOOTSTRAP_JS__
  applyZoom(zoom);
})();
</script>
</body>
</html>
""".trimIndent()

    private const val SVG_BOOTSTRAP_JS = """
  var svgEl = stage.querySelector('svg');
  if (svgEl) {
    if (!svgEl.getAttribute('viewBox') && svgEl.getAttribute('width') && svgEl.getAttribute('height')) {
      var w = parseFloat(svgEl.getAttribute('width')) || 400;
      var h = parseFloat(svgEl.getAttribute('height')) || 300;
      svgEl.setAttribute('viewBox', '0 0 ' + w + ' ' + h);
    }
    var vpW = Math.max(240, window.innerWidth - 48);
    var rect = svgEl.getBoundingClientRect();
    if (rect.width > vpW && rect.width > 0) {
      applyZoom(vpW / rect.width);
    }
    subtitle.textContent = 'SVG 离线矢量图';
  }
"""

    private const val MERMAID_ENGINE_JS = """
  function textWidthPx(s, fontSize) {
    var fs = fontSize || 13;
    var units = 0;
    for (var i = 0; i < s.length; i++) {
      var code = s.charCodeAt(i);
      units += (code > 0x2E7F) ? 1.05 : 0.58;
    }
    return Math.ceil(units * fs);
  }
  function splitLabelLines(label) {
    var clean = String(label || '').replace(/<br\s*\/?>/gi, '\n').replace(/\\n/g, '\n');
    return clean.split('\n').map(function(l) { return l.trim(); }).filter(function(l, idx, arr) {
      return l.length > 0 || arr.length === 1;
    });
  }
  function stripQuotes(s) {
    var t = String(s || '').trim();
    if ((t.charAt(0) === '"' && t.charAt(t.length - 1) === '"') ||
        (t.charAt(0) === "'" && t.charAt(t.length - 1) === "'")) {
      return t.slice(1, -1);
    }
    return t;
  }

  function renderFallback(kindLabel, reason) {
    subtitle.textContent = kindLabel + ' · 源码模式';
    stage.innerHTML =
      '<div class="fallback-card">' +
      '<h3>' + escXml(kindLabel) + '（离线源码视图）</h3>' +
      '<p>' + escXml(reason) + '</p>' +
      '<pre class="src-pre">' + highlightSource(RAW_SOURCE) + '</pre>' +
      '</div>';
  }

  function renderFlowchart(lines, dir) {
    var nodes = {};
    var nodeOrder = [];
    var edges = [];
    var subgraphs = [];
    var subStack = [];

    function ensureNode(id, label, shape) {
      if (!id) return null;
      if (!nodes[id]) {
        nodes[id] = { id: id, label: label || id, shape: shape || 'rect', sub: subStack.length ? subStack[subStack.length - 1].id : null };
        nodeOrder.push(id);
      } else {
        if (label && nodes[id].label === id) nodes[id].label = label;
        if (shape && nodes[id].shape === 'rect' && shape !== 'rect') nodes[id].shape = shape;
        if (!nodes[id].sub && subStack.length) nodes[id].sub = subStack[subStack.length - 1].id;
      }
      if (subStack.length) {
        var curSub = subStack[subStack.length - 1];
        if (curSub.nodes.indexOf(id) < 0) curSub.nodes.push(id);
      }
      return nodes[id];
    }

    function parseNodeExpr(token) {
      var t = token.trim().replace(/:::[\w-]+$/, '').trim();
      if (!t) return null;
      var m;
      if ((m = t.match(/^([A-Za-z0-9_\u4e00-\u9fa5-]+)\(\(\(([\s\S]+)\)\)\)$/))) return ensureNode(m[1], stripQuotes(m[2]), 'circle');
      if ((m = t.match(/^([A-Za-z0-9_\u4e00-\u9fa5-]+)\(\(([\s\S]+)\)\)$/))) return ensureNode(m[1], stripQuotes(m[2]), 'circle');
      if ((m = t.match(/^([A-Za-z0-9_\u4e00-\u9fa5-]+)\(\[([\s\S]+)\]\)$/))) return ensureNode(m[1], stripQuotes(m[2]), 'stadium');
      if ((m = t.match(/^([A-Za-z0-9_\u4e00-\u9fa5-]+)\[\(([\s\S]+)\)\]$/))) return ensureNode(m[1], stripQuotes(m[2]), 'cylinder');
      if ((m = t.match(/^([A-Za-z0-9_\u4e00-\u9fa5-]+)\{\{([\s\S]+)\}\}$/))) return ensureNode(m[1], stripQuotes(m[2]), 'hex');
      if ((m = t.match(/^([A-Za-z0-9_\u4e00-\u9fa5-]+)\{([\s\S]+)\}$/))) return ensureNode(m[1], stripQuotes(m[2]), 'diamond');
      if ((m = t.match(/^([A-Za-z0-9_\u4e00-\u9fa5-]+)\(([\s\S]+)\)$/))) return ensureNode(m[1], stripQuotes(m[2]), 'round');
      if ((m = t.match(/^([A-Za-z0-9_\u4e00-\u9fa5-]+)\[\[([\s\S]+)\]\]$/))) return ensureNode(m[1], stripQuotes(m[2]), 'rect');
      if ((m = t.match(/^([A-Za-z0-9_\u4e00-\u9fa5-]+)\[([\s\S]+)\]$/))) return ensureNode(m[1], stripQuotes(m[2]), 'rect');
      if ((m = t.match(/^([A-Za-z0-9_\u4e00-\u9fa5-]+)$/))) return ensureNode(m[1], m[1], 'rect');
      return null;
    }

    function parseEdgeLine(line) {
      var edgeTokenRe = /(<-->|-.->|-\.-|==>|===|-->|---|--[ox]|--\s+[^-]+?\s+-->|-\.\s+[^.]+?\s+\.->|==\s+[^=]+?\s+==>)/g;
      var parts = [];
      var ops = [];
      var last = 0;
      var m;
      while ((m = edgeTokenRe.exec(line)) !== null) {
        parts.push(line.slice(last, m.index).trim());
        ops.push(m[0]);
        last = m.index + m[0].length;
      }
      parts.push(line.slice(last).trim());
      if (ops.length === 0) return false;

      for (var i = 0; i < ops.length; i++) {
        var leftRaw = parts[i];
        var rightRaw = parts[i + 1];
        var op = ops[i];
        var label = '';
        var pipeMatch = rightRaw.match(/^\|([^|]*)\|\s*([\s\S]+)$/);
        if (pipeMatch) {
          label = stripQuotes(pipeMatch[1].trim());
          rightRaw = pipeMatch[2].trim();
          parts[i + 1] = rightRaw;
        } else {
          var inlineDash = op.match(/^--\s+(.+?)\s+-->$/);
          var inlineDot = op.match(/^-\.\s+(.+?)\s+\.->$/);
          var inlineThick = op.match(/^==\s+(.+?)\s+==>$/);
          if (inlineDash) label = stripQuotes(inlineDash[1].trim());
          else if (inlineDot) label = stripQuotes(inlineDot[1].trim());
          else if (inlineThick) label = stripQuotes(inlineThick[1].trim());
        }
        var style = op.indexOf('-.') >= 0 ? 'dotted' : (op.indexOf('==') >= 0 ? 'thick' : 'solid');
        var arrow = op.indexOf('>') >= 0;
        var leftList = leftRaw.split('&').map(parseNodeExpr).filter(Boolean);
        var rightList = rightRaw.split('&').map(parseNodeExpr).filter(Boolean);
        for (var a = 0; a < leftList.length; a++) {
          for (var b = 0; b < rightList.length; b++) {
            edges.push({ from: leftList[a].id, to: rightList[b].id, label: label, style: style, arrow: arrow });
          }
        }
      }
      return true;
    }

    for (var li = 0; li < lines.length; li++) {
      var raw = lines[li].trim();
      if (!raw || raw.indexOf('%%') === 0) continue;
      if (/^(classDef|class|style|linkStyle|click|direction)\b/i.test(raw)) continue;
      var subM = raw.match(/^subgraph\s+(.+)$/i);
      if (subM) {
        var subSpec = subM[1].trim();
        var subId = 'sub_' + subgraphs.length;
        var subTitle = subSpec;
        var bracketM = subSpec.match(/^([A-Za-z0-9_-]+)\s*\[([\s\S]+)\]$/);
        if (bracketM) {
          subId = bracketM[1];
          subTitle = stripQuotes(bracketM[2]);
        } else {
          subTitle = stripQuotes(subSpec);
        }
        var sg = { id: subId, title: subTitle, nodes: [] };
        subgraphs.push(sg);
        subStack.push(sg);
        continue;
      }
      if (/^end$/i.test(raw)) {
        if (subStack.length) subStack.pop();
        continue;
      }
      var stmts = raw.split(';');
      for (var si = 0; si < stmts.length; si++) {
        var st = stmts[si].trim();
        if (!st) continue;
        if (!parseEdgeLine(st)) {
          parseNodeExpr(st);
        }
      }
    }

    if (nodeOrder.length === 0) {
      renderFallback('Mermaid Flowchart', '未解析到可渲染的节点，已展示源码。');
      return;
    }

    // 计算节点尺寸
    for (var ni = 0; ni < nodeOrder.length; ni++) {
      var nd = nodes[nodeOrder[ni]];
      nd.lines = splitLabelLines(nd.label);
      var maxW = 0;
      for (var k = 0; k < nd.lines.length; k++) maxW = Math.max(maxW, textWidthPx(nd.lines[k], 13));
      var baseW = Math.max(76, maxW + 30);
      var baseH = Math.max(40, nd.lines.length * 18 + 20);
      if (nd.shape === 'diamond') {
        nd.w = Math.max(96, Math.round(baseW * 1.25));
        nd.h = Math.max(58, Math.round(baseH * 1.32));
      } else if (nd.shape === 'circle') {
        var diam = Math.max(54, Math.max(baseW, baseH));
        nd.w = diam;
        nd.h = diam;
      } else {
        nd.w = baseW;
        nd.h = baseH;
      }
    }

    // 拓扑分层（防环）
    var indeg = {};
    var adj = {};
    for (var i2 = 0; i2 < nodeOrder.length; i2++) { indeg[nodeOrder[i2]] = 0; adj[nodeOrder[i2]] = []; }
    for (var ei = 0; ei < edges.length; ei++) {
      var e = edges[ei];
      if (e.from !== e.to) {
        adj[e.from].push(e.to);
        indeg[e.to] = (indeg[e.to] || 0) + 1;
      }
    }
    var layer = {};
    var queue = [];
    for (var i3 = 0; i3 < nodeOrder.length; i3++) {
      var nid = nodeOrder[i3];
      if (indeg[nid] === 0) { layer[nid] = 0; queue.push(nid); }
    }
    if (queue.length === 0) { layer[nodeOrder[0]] = 0; queue.push(nodeOrder[0]); }
    var guard = 0;
    while (queue.length && guard < nodeOrder.length * 8) {
      guard++;
      var cur = queue.shift();
      var curL = layer[cur] || 0;
      var outs = adj[cur] || [];
      for (var oi = 0; oi < outs.length; oi++) {
        var nxt = outs[oi];
        if (layer[nxt] === undefined || layer[nxt] < curL + 1) {
          if (curL + 1 <= nodeOrder.length) {
            layer[nxt] = curL + 1;
            queue.push(nxt);
          }
        }
      }
    }
    var maxLayer = 0;
    for (var i4 = 0; i4 < nodeOrder.length; i4++) {
      var id4 = nodeOrder[i4];
      if (layer[id4] === undefined) layer[id4] = 0;
      if (layer[id4] > maxLayer) maxLayer = layer[id4];
    }

    var buckets = [];
    for (var bl = 0; bl <= maxLayer; bl++) buckets.push([]);
    for (var i5 = 0; i5 < nodeOrder.length; i5++) buckets[layer[nodeOrder[i5]]].push(nodes[nodeOrder[i5]]);

    var horizontal = (dir === 'LR' || dir === 'RL');
    var reversed = (dir === 'RL' || dir === 'BT');
    var pad = 44;
    var rankGap = 62;
    var crossGap = 32;

    if (reversed) buckets.reverse();

    var rankSizes = buckets.map(function(b) {
      var mx = 0;
      for (var j = 0; j < b.length; j++) mx = Math.max(mx, horizontal ? b[j].w : b[j].h);
      return mx;
    });
    var crossTotals = buckets.map(function(b) {
      var sum = 0;
      for (var j = 0; j < b.length; j++) sum += (horizontal ? b[j].h : b[j].w) + (j > 0 ? crossGap : 0);
      return sum;
    });
    var maxCross = 0;
    for (var c = 0; c < crossTotals.length; c++) maxCross = Math.max(maxCross, crossTotals[c]);

    var cursorRank = pad;
    for (var r = 0; r < buckets.length; r++) {
      var b = buckets[r];
      var offsetCross = pad + Math.round((maxCross - crossTotals[r]) / 2);
      var curCross = offsetCross;
      for (var j2 = 0; j2 < b.length; j2++) {
        var n = b[j2];
        if (horizontal) {
          n.cx = cursorRank + Math.round(rankSizes[r] / 2);
          n.cy = curCross + Math.round(n.h / 2);
          curCross += n.h + crossGap;
        } else {
          n.cx = curCross + Math.round(n.w / 2);
          n.cy = cursorRank + Math.round(rankSizes[r] / 2);
          curCross += n.w + crossGap;
        }
      }
      cursorRank += rankSizes[r] + rankGap;
    }

    var totalW = horizontal ? (cursorRank - rankGap + pad) : (maxCross + pad * 2);
    var totalH = horizontal ? (maxCross + pad * 2) : (cursorRank - rankGap + pad);
    totalW = Math.max(totalW, 280);
    totalH = Math.max(totalH, 160);

    var parts = [];
    parts.push('<defs><marker id="ml-arr" viewBox="0 0 10 10" refX="8.5" refY="5" markerWidth="7" markerHeight="7" orient="auto-start-reverse"><path d="M 0 1.2 L 9 5 L 0 8.8 z" fill="var(--edge-stroke)"/></marker></defs>');

    // 绘制 subgraph 外框
    for (var sgi = 0; sgi < subgraphs.length; sgi++) {
      var sg = subgraphs[sgi];
      if (!sg.nodes.length) continue;
      var minX = 1e9, minY = 1e9, maxX = -1e9, maxY = -1e9;
      for (var sn = 0; sn < sg.nodes.length; sn++) {
        var snd = nodes[sg.nodes[sn]];
        if (!snd) continue;
        minX = Math.min(minX, snd.cx - snd.w / 2);
        minY = Math.min(minY, snd.cy - snd.h / 2);
        maxX = Math.max(maxX, snd.cx + snd.w / 2);
        maxY = Math.max(maxY, snd.cy + snd.h / 2);
      }
      if (minX < maxX) {
        var bx = minX - 16, by = minY - 28, bw = (maxX - minX) + 32, bh = (maxY - minY) + 44;
        parts.push('<rect x="' + bx + '" y="' + by + '" width="' + bw + '" height="' + bh + '" rx="12" fill="var(--sub-fill)" stroke="var(--sub-stroke)" stroke-width="1.2" stroke-dasharray="5 4"/>');
        parts.push('<text x="' + (bx + 12) + '" y="' + (by + 18) + '" font-size="11.5" font-weight="600" fill="var(--muted)">' + escXml(sg.title) + '</text>');
      }
    }

    // 绘制边
    for (var eIdx = 0; eIdx < edges.length; eIdx++) {
      var ed = edges[eIdx];
      var sNode = nodes[ed.from];
      var tNode = nodes[ed.to];
      if (!sNode || !tNode) continue;
      var x1, y1, x2, y2, pathD, lx, ly;
      if (ed.from === ed.to) {
        x1 = sNode.cx + sNode.w / 2;
        y1 = sNode.cy - 8;
        x2 = sNode.cx + sNode.w / 2;
        y2 = sNode.cy + 10;
        pathD = 'M ' + x1 + ' ' + y1 + ' C ' + (x1 + 42) + ' ' + (y1 - 24) + ', ' + (x2 + 42) + ' ' + (y2 + 24) + ', ' + x2 + ' ' + y2;
        lx = x1 + 36;
        ly = sNode.cy;
      } else if (horizontal) {
        var goRight = tNode.cx >= sNode.cx;
        x1 = sNode.cx + (goRight ? sNode.w / 2 : -sNode.w / 2);
        y1 = sNode.cy;
        x2 = tNode.cx + (goRight ? -tNode.w / 2 : tNode.w / 2);
        y2 = tNode.cy;
        var mx = (x1 + x2) / 2;
        pathD = 'M ' + x1 + ' ' + y1 + ' C ' + mx + ' ' + y1 + ', ' + mx + ' ' + y2 + ', ' + x2 + ' ' + y2;
        lx = mx;
        ly = (y1 + y2) / 2;
      } else {
        var goDown = tNode.cy >= sNode.cy;
        x1 = sNode.cx;
        y1 = sNode.cy + (goDown ? sNode.h / 2 : -sNode.h / 2);
        x2 = tNode.cx;
        y2 = tNode.cy + (goDown ? -tNode.h / 2 : tNode.h / 2);
        var my = (y1 + y2) / 2;
        pathD = 'M ' + x1 + ' ' + y1 + ' C ' + x1 + ' ' + my + ', ' + x2 + ' ' + my + ', ' + x2 + ' ' + y2;
        lx = (x1 + x2) / 2;
        ly = my;
      }
      var dash = ed.style === 'dotted' ? ' stroke-dasharray="5 4"' : '';
      var sw = ed.style === 'thick' ? '2.6' : '1.6';
      var mk = ed.arrow ? ' marker-end="url(#ml-arr)"' : '';
      parts.push('<path d="' + pathD + '" fill="none" stroke="var(--edge-stroke)" stroke-width="' + sw + '"' + dash + mk + '/>');
      if (ed.label) {
        var lw = textWidthPx(ed.label, 11) + 14;
        parts.push('<rect x="' + (lx - lw / 2) + '" y="' + (ly - 10) + '" width="' + lw + '" height="20" rx="5" fill="var(--surface)" stroke="var(--border)" stroke-width="0.9"/>');
        parts.push('<text x="' + lx + '" y="' + (ly + 4) + '" text-anchor="middle" font-size="11" fill="var(--muted)">' + escXml(ed.label) + '</text>');
      }
    }

    // 绘制节点
    for (var nIdx = 0; nIdx < nodeOrder.length; nIdx++) {
      var node = nodes[nodeOrder[nIdx]];
      var x = node.cx - node.w / 2;
      var y = node.cy - node.h / 2;
      if (node.shape === 'diamond') {
        var pts = node.cx + ',' + y + ' ' + (x + node.w) + ',' + node.cy + ' ' + node.cx + ',' + (y + node.h) + ' ' + x + ',' + node.cy;
        parts.push('<polygon points="' + pts + '" fill="var(--node-fill)" stroke="var(--node-stroke)" stroke-width="1.6"/>');
      } else if (node.shape === 'circle') {
        parts.push('<circle cx="' + node.cx + '" cy="' + node.cy + '" r="' + (node.w / 2) + '" fill="var(--node-fill)" stroke="var(--node-stroke)" stroke-width="1.6"/>');
      } else if (node.shape === 'hex') {
        var d = 14;
        var hpts = (x + d) + ',' + y + ' ' + (x + node.w - d) + ',' + y + ' ' + (x + node.w) + ',' + node.cy + ' ' + (x + node.w - d) + ',' + (y + node.h) + ' ' + (x + d) + ',' + (y + node.h) + ' ' + x + ',' + node.cy;
        parts.push('<polygon points="' + hpts + '" fill="var(--node-fill)" stroke="var(--node-stroke)" stroke-width="1.6"/>');
      } else if (node.shape === 'cylinder') {
        parts.push('<rect x="' + x + '" y="' + (y + 6) + '" width="' + node.w + '" height="' + (node.h - 12) + '" rx="6" fill="var(--node-fill)" stroke="var(--node-stroke)" stroke-width="1.6"/>');
        parts.push('<ellipse cx="' + node.cx + '" cy="' + (y + 7) + '" rx="' + (node.w / 2) + '" ry="7" fill="var(--node-fill)" stroke="var(--node-stroke)" stroke-width="1.6"/>');
      } else {
        var rx = (node.shape === 'round' || node.shape === 'stadium') ? Math.round(node.h / 2) : 8;
        parts.push('<rect x="' + x + '" y="' + y + '" width="' + node.w + '" height="' + node.h + '" rx="' + rx + '" fill="var(--node-fill)" stroke="var(--node-stroke)" stroke-width="1.6"/>');
      }
      var lineH = 18;
      var startY = node.cy - ((node.lines.length - 1) * lineH) / 2 + 4.5;
      for (var li2 = 0; li2 < node.lines.length; li2++) {
        parts.push('<text x="' + node.cx + '" y="' + (startY + li2 * lineH) + '" text-anchor="middle" font-size="13" font-weight="500" fill="var(--text)">' + escXml(node.lines[li2]) + '</text>');
      }
    }

    subtitle.textContent = 'Flowchart (' + dir + ') · ' + nodeOrder.length + ' 节点';
    stage.innerHTML = '<svg viewBox="0 0 ' + totalW + ' ' + totalH + '" width="' + totalW + '" height="' + totalH + '" role="img">' + parts.join('') + '</svg>';
  }

  function renderSequence(lines) {
    var participants = [];
    var pMap = {};
    var events = [];
    var blockStack = [];
    var blocks = [];

    function ensureParticipant(id, alias, kind) {
      if (!pMap[id]) {
        pMap[id] = { id: id, label: alias || id, kind: kind || 'participant', idx: participants.length };
        participants.push(pMap[id]);
      } else {
        if (alias) pMap[id].label = alias;
        if (kind === 'actor') pMap[id].kind = 'actor';
      }
      return pMap[id];
    }

    for (var i = 0; i < lines.length; i++) {
      var raw = lines[i].trim();
      if (!raw || raw.indexOf('%%') === 0 || /^autonumber$/i.test(raw)) continue;
      var pm = raw.match(/^(participant|actor)\s+([^\s:]+)(?:\s+as\s+(.+))?$/i);
      if (pm) {
        ensureParticipant(pm[2].trim(), pm[3] ? stripQuotes(pm[3].trim()) : pm[2].trim(), pm[1].toLowerCase());
        continue;
      }
      var bm = raw.match(/^(loop|alt|opt|par|critical|break)\s*(.*)$/i);
      if (bm) {
        var blk = { kind: bm[1].toLowerCase(), label: bm[2].trim(), startRow: events.length, endRow: events.length };
        blockStack.push(blk);
        blocks.push(blk);
        continue;
      }
      if (/^else\b/i.test(raw)) {
        events.push({ type: 'divider', text: raw });
        continue;
      }
      if (/^end$/i.test(raw)) {
        if (blockStack.length) {
          blockStack.pop().endRow = Math.max(0, events.length - 1);
        }
        continue;
      }
      var nm = raw.match(/^Note\s+(right of|left of|over)\s+([^:]+):\s*(.*)$/i);
      if (nm) {
        var targets = nm[2].split(',').map(function(s) { return s.trim(); }).filter(Boolean);
        targets.forEach(function(t) { ensureParticipant(t, t, 'participant'); });
        events.push({ type: 'note', pos: nm[1].toLowerCase(), targets: targets, text: nm[3].trim() });
        continue;
      }
      var mm = raw.match(/^([^-\s]+)\s*(-->>|->>|-->|->|--x|-x|--\)|-\))\s*[+-]?([^:\s]+)\s*:\s*(.*)$/);
      if (mm) {
        var fromP = ensureParticipant(mm[1].trim(), mm[1].trim(), 'participant');
        var toP = ensureParticipant(mm[3].trim(), mm[3].trim(), 'participant');
        var op = mm[2];
        events.push({
          type: 'msg',
          from: fromP.id,
          to: toP.id,
          dashed: op.indexOf('--') === 0,
          text: mm[4].trim()
        });
      }
    }

    if (participants.length === 0) {
      renderFallback('Mermaid SequenceDiagram', '未解析到参与者或消息，已展示源码。');
      return;
    }

    var colGap = 148;
    for (var pi = 0; pi < participants.length; pi++) {
      var lw = textWidthPx(participants[pi].label, 13) + 28;
      participants[pi].w = Math.max(88, lw);
      colGap = Math.max(colGap, participants[pi].w + 36);
    }
    var padX = 48;
    var topY = 26;
    var headerH = 42;
    var rowH = 46;
    var totalW = padX * 2 + Math.max(1, participants.length - 1) * colGap + 120;
    var bodyStartY = topY + headerH + 24;
    var bodyEndY = bodyStartY + Math.max(1, events.length) * rowH + 18;
    var totalH = bodyEndY + headerH + 28;

    for (var p2 = 0; p2 < participants.length; p2++) {
      participants[p2].cx = padX + 56 + p2 * colGap;
    }

    // 预扫描右侧批注与自调用文本，避免最右侧元素被裁剪
    for (var pre = 0; pre < events.length; pre++) {
      var pev = events[pre];
      if (pev.type === 'msg' && pev.from === pev.to) {
        var sp = pMap[pev.from];
        totalW = Math.max(totalW, sp.cx + 56 + textWidthPx(pev.text, 12) + 24);
      } else if (pev.type === 'note' && pev.targets.length) {
        var nt0 = pMap[pev.targets[0]];
        var nt1 = pMap[pev.targets[pev.targets.length - 1]] || nt0;
        var nwPre = Math.max(96, textWidthPx(pev.text, 11.5) + 22);
        var nxPre = pev.pos === 'right of' ? (nt0.cx + 12) : (pev.pos === 'left of' ? (nt0.cx - nwPre - 12) : ((nt0.cx + nt1.cx) / 2 - nwPre / 2));
        totalW = Math.max(totalW, nxPre + nwPre + 24);
      }
    }

    var parts = [];
    parts.push('<defs><marker id="seq-arr" viewBox="0 0 10 10" refX="8.5" refY="5" markerWidth="7" markerHeight="7" orient="auto"><path d="M 0 1.2 L 9 5 L 0 8.8 z" fill="var(--edge-stroke)"/></marker></defs>');

    // 区块框
    for (var bi = 0; bi < blocks.length; bi++) {
      var b = blocks[bi];
      var by = bodyStartY + b.startRow * rowH - 18;
      var bh = Math.max(1, b.endRow - b.startRow + 1) * rowH + 12;
      var bx = 20, bw = totalW - 40;
      parts.push('<rect x="' + bx + '" y="' + by + '" width="' + bw + '" height="' + bh + '" rx="8" fill="var(--sub-fill)" fill-opacity="0.55" stroke="var(--sub-stroke)" stroke-dasharray="5 4"/>');
      parts.push('<text x="' + (bx + 10) + '" y="' + (by + 15) + '" font-size="11" font-weight="700" fill="var(--accent)">' + escXml(b.kind.toUpperCase() + (b.label ? ' ' + b.label : '')) + '</text>');
    }

    // 生命线与顶部/底部参与者框
    for (var p3 = 0; p3 < participants.length; p3++) {
      var pt = participants[p3];
      parts.push('<line x1="' + pt.cx + '" y1="' + (topY + headerH) + '" x2="' + pt.cx + '" y2="' + bodyEndY + '" stroke="var(--border)" stroke-width="1.4" stroke-dasharray="5 5"/>');
      var drawBox = function(yPos) {
        var rx = pt.kind === 'actor' ? 20 : 8;
        parts.push('<rect x="' + (pt.cx - pt.w / 2) + '" y="' + yPos + '" width="' + pt.w + '" height="' + headerH + '" rx="' + rx + '" fill="var(--node-fill)" stroke="var(--node-stroke)" stroke-width="1.5"/>');
        parts.push('<text x="' + pt.cx + '" y="' + (yPos + 25) + '" text-anchor="middle" font-size="13" font-weight="600" fill="var(--text)">' + escXml(pt.label) + '</text>');
      };
      drawBox(topY);
      drawBox(bodyEndY);
    }

    // 消息与批注
    for (var ei = 0; ei < events.length; ei++) {
      var ev = events[ei];
      var y = bodyStartY + ei * rowH + 12;
      if (ev.type === 'msg') {
        var fp = pMap[ev.from], tp = pMap[ev.to];
        var dash = ev.dashed ? ' stroke-dasharray="6 4"' : '';
        if (fp.id === tp.id) {
          var loopD = 'M ' + fp.cx + ' ' + y + ' H ' + (fp.cx + 46) + ' V ' + (y + 22) + ' H ' + (fp.cx + 4);
          parts.push('<path d="' + loopD + '" fill="none" stroke="var(--edge-stroke)" stroke-width="1.6"' + dash + ' marker-end="url(#seq-arr)"/>');
          parts.push('<text x="' + (fp.cx + 52) + '" y="' + (y + 14) + '" font-size="12" fill="var(--text)">' + escXml(ev.text) + '</text>');
        } else {
          var dirSign = tp.cx > fp.cx ? 1 : -1;
          var xStart = fp.cx + dirSign * 4;
          var xEnd = tp.cx - dirSign * 6;
          parts.push('<line x1="' + xStart + '" y1="' + y + '" x2="' + xEnd + '" y2="' + y + '" stroke="var(--edge-stroke)" stroke-width="1.6"' + dash + ' marker-end="url(#seq-arr)"/>');
          var midX = (xStart + xEnd) / 2;
          parts.push('<text x="' + midX + '" y="' + (y - 7) + '" text-anchor="middle" font-size="12" fill="var(--text)">' + escXml(ev.text) + '</text>');
        }
      } else if (ev.type === 'note') {
        var t0 = pMap[ev.targets[0]];
        var t1 = pMap[ev.targets[ev.targets.length - 1]] || t0;
        var nw = Math.max(96, textWidthPx(ev.text, 11.5) + 22);
        var nx = ev.pos === 'right of' ? (t0.cx + 12) : (ev.pos === 'left of' ? (t0.cx - nw - 12) : ((t0.cx + t1.cx) / 2 - nw / 2));
        parts.push('<rect x="' + nx + '" y="' + (y - 14) + '" width="' + nw + '" height="26" rx="6" fill="var(--surface)" stroke="var(--accent)" stroke-width="1.2"/>');
        parts.push('<text x="' + (nx + nw / 2) + '" y="' + (y + 3) + '" text-anchor="middle" font-size="11.5" fill="var(--text)">' + escXml(ev.text) + '</text>');
      } else if (ev.type === 'divider') {
        parts.push('<line x1="26" y1="' + y + '" x2="' + (totalW - 26) + '" y2="' + y + '" stroke="var(--sub-stroke)" stroke-dasharray="4 4"/>');
        parts.push('<text x="34" y="' + (y - 4) + '" font-size="11" fill="var(--muted)">' + escXml(ev.text) + '</text>');
      }
    }

    subtitle.textContent = 'SequenceDiagram · ' + participants.length + ' 参与者';
    stage.innerHTML = '<svg viewBox="0 0 ' + totalW + ' ' + totalH + '" width="' + totalW + '" height="' + totalH + '" role="img">' + parts.join('') + '</svg>';
  }

  function renderPie(lines, headerLine) {
    var titleText = '';
    var headerTitleM = headerLine.match(/\btitle\s+(.+)$/i);
    if (headerTitleM) titleText = headerTitleM[1].trim();
    var items = [];
    for (var i = 0; i < lines.length; i++) {
      var raw = lines[i].trim();
      if (!raw || raw.indexOf('%%') === 0) continue;
      var tm = raw.match(/^title\s+(.+)$/i);
      if (tm) { titleText = tm[1].trim(); continue; }
      var im = raw.match(/^"([^"]+)"\s*:\s*([0-9]+(?:\.[0-9]+)?)$/);
      if (im) {
        var val = parseFloat(im[2]);
        if (val > 0) items.push({ label: im[1], value: val });
      }
    }
    if (items.length === 0) {
      renderFallback('Mermaid Pie', '未解析到有效的饼图数据项，已展示源码。');
      return;
    }
    var palette = ['#3B82F6', '#10B981', '#F59E0B', '#EF4444', '#8B5CF6', '#EC4899', '#06B6D4', '#84CC16', '#F97316', '#6366F1'];
    var sum = 0;
    for (var j = 0; j < items.length; j++) sum += items[j].value;

    var cx = 150, cy = titleText ? 175 : 148, r = 104, innerR = 46;
    var legendX = 290;
    var maxLegendW = 140;
    for (var l = 0; l < items.length; l++) {
      var pct = ((items[l].value / sum) * 100).toFixed(1) + '%';
      maxLegendW = Math.max(maxLegendW, textWidthPx(items[l].label + ' (' + pct + ')', 12) + 36);
    }
    var totalW = legendX + maxLegendW + 20;
    var totalH = Math.max(cy + r + 32, (titleText ? 80 : 48) + items.length * 28 + 24);

    var parts = [];
    if (titleText) {
      parts.push('<text x="' + (totalW / 2) + '" y="32" text-anchor="middle" font-size="16" font-weight="700" fill="var(--text)">' + escXml(titleText) + '</text>');
    }
    var angle = -Math.PI / 2;
    for (var k = 0; k < items.length; k++) {
      var slice = (items[k].value / sum) * Math.PI * 2;
      var color = palette[k % palette.length];
      if (items.length === 1) {
        parts.push('<circle cx="' + cx + '" cy="' + cy + '" r="' + r + '" fill="' + color + '"/>');
      } else {
        var x1 = cx + r * Math.cos(angle), y1 = cy + r * Math.sin(angle);
        var x2 = cx + r * Math.cos(angle + slice), y2 = cy + r * Math.sin(angle + slice);
        var large = slice > Math.PI ? 1 : 0;
        var d = 'M ' + cx + ' ' + cy + ' L ' + x1.toFixed(2) + ' ' + y1.toFixed(2) + ' A ' + r + ' ' + r + ' 0 ' + large + ' 1 ' + x2.toFixed(2) + ' ' + y2.toFixed(2) + ' Z';
        parts.push('<path d="' + d + '" fill="' + color + '" stroke="var(--bg)" stroke-width="2"/>');
      }
      angle += slice;

      var ly = (titleText ? 76 : 48) + k * 28;
      var pctText = ((items[k].value / sum) * 100).toFixed(1) + '%';
      parts.push('<rect x="' + legendX + '" y="' + (ly - 11) + '" width="13" height="13" rx="3" fill="' + color + '"/>');
      parts.push('<text x="' + (legendX + 20) + '" y="' + ly + '" font-size="12.5" fill="var(--text)">' + escXml(items[k].label) + ' <tspan fill="var(--muted)">(' + pctText + ')</tspan></text>');
    }
    parts.push('<circle cx="' + cx + '" cy="' + cy + '" r="' + innerR + '" fill="var(--bg)"/>');
    parts.push('<text x="' + cx + '" y="' + (cy + 5) + '" text-anchor="middle" font-size="13" font-weight="600" fill="var(--muted)">' + items.length + ' 项</text>');

    subtitle.textContent = 'Pie Chart · ' + items.length + ' 分类';
    stage.innerHTML = '<svg viewBox="0 0 ' + totalW + ' ' + totalH + '" width="' + totalW + '" height="' + totalH + '" role="img">' + parts.join('') + '</svg>';
  }

  // 主调度
  var allLines = RAW_SOURCE.replace(/\r\n/g, '\n').replace(/\r/g, '\n').split('\n');
  var firstIdx = -1;
  for (var fi = 0; fi < allLines.length; fi++) {
    var trimmed = allLines[fi].trim();
    if (trimmed && trimmed.indexOf('%%') !== 0) { firstIdx = fi; break; }
  }
  if (firstIdx < 0) {
    renderFallback('Mermaid', '图表内容为空。');
  } else {
    var header = allLines[firstIdx].trim();
    var rest = allLines.slice(firstIdx + 1);
    var flowM = header.match(/^(?:flowchart|graph)\s*(TD|TB|LR|RL|BT)?\b/i);
    if (flowM) {
      renderFlowchart(rest, (flowM[1] || 'TD').toUpperCase());
    } else if (/^sequenceDiagram\b/i.test(header)) {
      renderSequence(rest);
    } else if (/^pie\b/i.test(header)) {
      renderPie(rest, header);
    } else {
      var dialect = header.split(/\s+/)[0] || 'Mermaid';
      renderFallback('Mermaid · ' + dialect, '当前离线引擎原生支持 flowchart/graph、sequenceDiagram 与 pie，其它方言已自动切换为源码高亮展示。');
    }
  }
"""
}
