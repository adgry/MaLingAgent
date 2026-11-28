package cn.adgry.maling.preview

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStreamWriter
import java.io.Writer
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.Base64

/**
 * Wave 8A / Wave 9 离线交互式结构化数据（JSON / CSV / TSV）HTML5 渲染器。
 *
 * - 100% 离线零 CDN，每次渲染生成独立 128-bit `SecureRandom` CSP `'nonce-...'`，**零 `'unsafe-inline'`**；
 * - 原始数据通过 `<script id="ml-data-b64" type="application/octet-stream">` Base64 传入，彻底杜绝 `</script>` 注入；
 * - JSON 模式：延迟构建折叠子树 + 递归深度保护（`MAX_DEPTH = 48`）+ `try/catch` 兜底 + 匹配父键时保留全部子项可见 + 离屏复制校验；
 * - CSV/TSV 模式：全片严格 UTF-8 / BOM / GB18030 自动识别 + RFC-4180 状态机解析 + 180ms 防抖筛选 + 200 行分页渲染 + 负数货币数值排序 + 单行标识防断词。
 */
object StructuredDataPreviewRenderer {

    const val DEFAULT_MAX_JSON_BYTES = 512_000
    const val MAX_CSV_RAW_BYTES = 8 * 1024 * 1024
    const val MAX_CSV_ROWS = 5_000
    const val MAX_CSV_COLS = 100

    private val SECURE_RANDOM = SecureRandom()
    private val HEX_CHARS = charArrayOf('0', '1', '2', '3', '4', '5', '6', '7', '8', '9', 'a', 'b', 'c', 'd', 'e', 'f')
    private val STRICT_JSON = Json { ignoreUnknownKeys = true; isLenient = false }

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

    private fun escapeHtml(text: String): String = text
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&#39;")

    /** 从工作区 `.json` 文件流式读取（防超大文件 OOM）并渲染交互式 JSON 树 HTML。 */
    fun renderJsonFileHtml(
        file: File,
        darkTheme: Boolean,
        maxBytes: Int = DEFAULT_MAX_JSON_BYTES,
        amoled: Boolean = false,
    ): Result<ConvertedHtml> = runCatching {
        require(file.isFile) { "JSON 文件不存在：${file.name}" }
        val limit = maxBytes.coerceAtLeast(1024)
        val read = readBounded(file, limit)
        if (read.truncated) {
            throw IllegalArgumentException("JSON 文件超过 ${limit / 1024} KB 交互树上限，请使用源码视图查看")
        }
        val text = decodeUtf8OrGb18030(read.bytes, read.length, truncatedAtEnd = false)
        renderJsonHtml(text, darkTheme = darkTheme, maxBytes = limit, title = file.name, amoled = amoled).getOrThrow()
    }

    /**
     * 将 JSON 文本渲染为带延迟折叠树、搜索过滤与点击复制 JSONPath 的离线交互式 HTML。
     */
    fun renderJsonHtml(
        rawJson: String,
        darkTheme: Boolean,
        maxBytes: Int = DEFAULT_MAX_JSON_BYTES,
        title: String = "JSON 预览",
        amoled: Boolean = false,
    ): Result<ConvertedHtml> = runCatching {
        val trimmed = rawJson.trimStart('\uFEFF').trim()
        require(trimmed.isNotEmpty()) { "JSON 内容为空" }
        val utf8Bytes = trimmed.toByteArray(StandardCharsets.UTF_8)
        val limit = maxBytes.coerceAtLeast(1024)
        if (utf8Bytes.size > limit) {
            throw IllegalArgumentException("JSON 超过 ${limit / 1024} KB 交互渲染上限，请切换源码视图")
        }

        val parsed = STRICT_JSON.parseToJsonElement(trimmed)
        val summary = when (parsed) {
            is JsonObject -> "JSON 对象 · ${parsed.size} 个顶层键"
            is JsonArray -> "JSON 数组 · ${parsed.size} 项"
            else -> "JSON 值"
        }

        val nonce = generateCspNonce()
        val dataB64 = Base64.getEncoder().encodeToString(utf8Bytes)
        val html = applyThemeTokens(JSON_HTML_TEMPLATE, darkTheme, amoled)
            .replace("__CSP_NONCE__", nonce)
            .replace("__TITLE__", escapeHtml(title))
            .replace("__SUMMARY__", escapeHtml(summary))
            .replace("__DATA_B64__", dataB64)

        ConvertedHtml(html = html, truncated = false, summary = summary)
    }

    /**
     * 将 `.csv` / `.tsv` 文件解析（全片严格 UTF-8 / BOM / GB18030 自动识别 + RFC-4180）并渲染为可筛选、分页与列排序的离线 HTML。
     */
    fun renderInteractiveCsvHtml(
        file: File,
        delimiter: Char = ',',
        darkTheme: Boolean = false,
        maxRows: Int = MAX_CSV_ROWS,
        maxCols: Int = MAX_CSV_COLS,
        amoled: Boolean = false,
    ): Result<ConvertedHtml> = runCatching {
        require(file.isFile) { "表格文件不存在：${file.name}" }
        val effectiveDelimiter = if (delimiter == ',' && file.extension.equals("tsv", ignoreCase = true)) {
            '\t'
        } else {
            delimiter
        }
        val read = readBounded(file, MAX_CSV_RAW_BYTES)
        val decodedText = decodeUtf8OrGb18030(read.bytes, read.length, truncatedAtEnd = read.truncated)
        val safeMaxRows = maxRows.coerceAtLeast(1)
        val parsed = parseRfc4180(
            text = decodedText,
            delimiter = effectiveDelimiter,
            maxRows = safeMaxRows + 1,
            maxCols = maxCols.coerceAtLeast(1),
        )
        val truncated = read.truncated || parsed.truncated

        val headerRow = parsed.rows.firstOrNull().orEmpty()
        val dataRows = if (parsed.rows.size > 1) parsed.rows.drop(1) else emptyList()
        val colCount = maxOf(parsed.colCount, headerRow.size)
        val normalizedHeaders = (0 until colCount).map { idx ->
            headerRow.getOrNull(idx)?.takeIf { it.isNotBlank() } ?: "列 ${idx + 1}"
        }

        val dataB64 = encodeCsvPayloadBase64(
            headers = normalizedHeaders,
            dataRows = dataRows,
            colCount = colCount,
            truncated = truncated,
        )

        val summary = "${dataRows.size} 行数据 · $colCount 列" + if (truncated) "（已截断）" else ""
        val nonce = generateCspNonce()
        val html = applyThemeTokens(CSV_HTML_TEMPLATE, darkTheme, amoled)
            .replace("__CSP_NONCE__", nonce)
            .replace("__TITLE__", escapeHtml(file.name))
            .replace("__SUMMARY__", escapeHtml(summary))
            .replace("__DATA_B64__", dataB64)

        ConvertedHtml(html = html, truncated = truncated, summary = summary)
    }

    private data class BoundedRead(
        val bytes: ByteArray,
        val length: Int,
        val truncated: Boolean,
    )

    /** 无冗余 `copyOf` / 翻倍扩容的有界读取，尽量按精确文件长度一次性分配。 */
    private fun readBounded(file: File, maxBytes: Int): BoundedRead {
        val fileLen = file.length()
        if (fileLen in 1L..maxBytes.toLong()) {
            val expected = fileLen.toInt()
            val buf = ByteArray(expected)
            var off = 0
            var truncated = false
            file.inputStream().buffered().use { input ->
                while (off < expected) {
                    val n = input.read(buf, off, expected - off)
                    if (n < 0) break
                    off += n
                }
                if (off == expected && input.read() >= 0) {
                    truncated = true
                }
            }
            return BoundedRead(bytes = buf, length = off, truncated = truncated)
        }
        val cap = minOf(maxBytes, if (fileLen > 0L) minOf(fileLen, maxBytes.toLong()).toInt() else 32_768)
        val baos = ByteArrayOutputStream(cap)
        val chunk = ByteArray(8192)
        var total = 0
        var truncated = false
        file.inputStream().buffered().use { input ->
            while (total < maxBytes) {
                val n = input.read(chunk, 0, minOf(chunk.size, maxBytes - total))
                if (n < 0) break
                baos.write(chunk, 0, n)
                total += n
            }
            if (total == maxBytes && input.read() >= 0) {
                truncated = true
            }
        }
        val out = baos.toByteArray()
        return BoundedRead(bytes = out, length = out.size, truncated = truncated)
    }

    /** 流式直接将 CSV JSON 负载编码为 Base64，避免构建数十万 `JsonPrimitive` AST 与多份大字符串拷贝。 */
    private fun encodeCsvPayloadBase64(
        headers: List<String>,
        dataRows: List<List<String>>,
        colCount: Int,
        truncated: Boolean,
    ): String {
        val baos = ByteArrayOutputStream(minOf(maxOf(dataRows.size * colCount * 12, 1024), 4 * 1024 * 1024))
        Base64.getEncoder().wrap(baos).use { b64Out ->
            OutputStreamWriter(b64Out, StandardCharsets.UTF_8).buffered().use { w ->
                w.write("{\"headers\":[")
                for (i in headers.indices) {
                    if (i > 0) w.append(',')
                    writeJsonString(w, headers[i])
                }
                w.write("],\"rows\":[")
                for (r in dataRows.indices) {
                    if (r > 0) w.append(',')
                    val row = dataRows[r]
                    w.append('[')
                    for (c in 0 until colCount) {
                        if (c > 0) w.append(',')
                        writeJsonString(w, row.getOrNull(c).orEmpty())
                    }
                    w.append(']')
                }
                w.write("],\"truncated\":")
                w.write(if (truncated) "true}" else "false}")
                w.flush()
            }
        }
        return baos.toString(StandardCharsets.US_ASCII.name())
    }

    private fun writeJsonString(w: Writer, s: String) {
        w.append('"')
        for (i in 0 until s.length) {
            when (val ch = s[i]) {
                '"' -> w.write("\\\"")
                '\\' -> w.write("\\\\")
                '\b' -> w.write("\\b")
                '\u000C' -> w.write("\\f")
                '\n' -> w.write("\\n")
                '\r' -> w.write("\\r")
                '\t' -> w.write("\\t")
                '\u2028' -> w.write("\\u2028")
                '\u2029' -> w.write("\\u2029")
                else -> {
                    val code = ch.code
                    if (code < 0x20) {
                        w.write("\\u00")
                        w.append(HEX_CHARS[(code ushr 4) and 0x0F])
                        w.append(HEX_CHARS[code and 0x0F])
                    } else {
                        w.append(ch)
                    }
                }
            }
        }
        w.append('"')
    }

    /**
     * 优先对完整有效切片执行严格 UTF-8 校验（支持 BOM，且在 [truncatedAtEnd] 时安全裁去尾部半个多字节序列），
     * 若整片中任意位置（含 64 KB 之后）出现非法 UTF-8 序列则回退至 GB18030（兼容中文 Excel 导出）。
     */
    internal fun decodeUtf8OrGb18030(
        bytes: ByteArray,
        length: Int = bytes.size,
        truncatedAtEnd: Boolean = false,
    ): String {
        val len = length.coerceIn(0, bytes.size)
        if (len == 0) return ""
        val hasUtf8Bom = len >= 3 &&
            bytes[0] == 0xEF.toByte() &&
            bytes[1] == 0xBB.toByte() &&
            bytes[2] == 0xBF.toByte()
        if (hasUtf8Bom) {
            val end = trimTrailingIncompleteUtf8(bytes, 3, len, truncatedAtEnd)
            return String(bytes, 3, (end - 3).coerceAtLeast(0), StandardCharsets.UTF_8)
        }
        val utf8End = trimTrailingIncompleteUtf8(bytes, 0, len, truncatedAtEnd)
        if (isValidUtf8(bytes, 0, utf8End)) {
            return String(bytes, 0, utf8End, StandardCharsets.UTF_8)
        }
        val gb = runCatching { Charset.forName("GB18030") }.getOrElse { StandardCharsets.UTF_8 }
        return String(bytes, 0, len, gb)
    }

    private fun trimTrailingIncompleteUtf8(bytes: ByteArray, offset: Int, end: Int, truncatedAtEnd: Boolean): Int {
        if (!truncatedAtEnd || end <= offset) return end
        var i = end - 1
        var contCount = 0
        while (i >= offset && contCount < 3 && (bytes[i].toInt() and 0xC0) == 0x80) {
            i--
            contCount++
        }
        if (i < offset) return end
        val lead = bytes[i].toInt() and 0xFF
        val expectedLen = when {
            (lead and 0x80) == 0 -> 1
            (lead and 0xE0) == 0xC0 -> 2
            (lead and 0xF0) == 0xE0 -> 3
            (lead and 0xF8) == 0xF0 -> 4
            else -> return end
        }
        val actualLen = end - i
        return if (actualLen < expectedLen) i else end
    }

    /** 常数额外内存（16 KB 复写缓冲）流式验证整片 UTF-8 合法性。 */
    private fun isValidUtf8(bytes: ByteArray, offset: Int, length: Int): Boolean {
        if (length <= 0) return true
        return runCatching {
            val dec = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            val inBuf = ByteBuffer.wrap(bytes, offset, length)
            val outBuf = CharBuffer.allocate(8192)
            while (true) {
                outBuf.clear()
                val cr = dec.decode(inBuf, outBuf, true)
                if (cr.isError) return@runCatching false
                if (cr.isUnderflow) break
            }
            outBuf.clear()
            !dec.flush(outBuf).isError
        }.getOrDefault(false)
    }

    internal data class CsvParsed(
        val rows: List<List<String>>,
        val colCount: Int,
        val truncated: Boolean,
    )

    internal fun parseRfc4180(
        text: String,
        delimiter: Char,
        maxRows: Int = MAX_CSV_ROWS,
        maxCols: Int = MAX_CSV_COLS,
    ): CsvParsed {
        if (text.isEmpty()) return CsvParsed(emptyList(), 0, false)
        val rows = ArrayList<List<String>>()
        var currentRow = ArrayList<String>()
        val field = StringBuilder()
        var inQuotes = false
        var truncated = false
        var maxSeenCols = 0
        var i = 0
        val n = text.length

        fun commitField() {
            if (currentRow.size < maxCols) {
                currentRow.add(field.toString())
            } else {
                truncated = true
            }
            field.setLength(0)
        }

        fun commitRow() {
            commitField()
            if (currentRow.size == 1 && currentRow[0].isEmpty() && i >= n) {
                currentRow = ArrayList()
                return
            }
            if (rows.size < maxRows) {
                if (currentRow.size > maxSeenCols) maxSeenCols = currentRow.size
                rows.add(currentRow)
            } else {
                truncated = true
            }
            currentRow = ArrayList()
        }

        while (i < n) {
            val ch = text[i]
            if (inQuotes) {
                if (ch == '"') {
                    if (i + 1 < n && text[i + 1] == '"') {
                        field.append('"')
                        i += 2
                    } else {
                        inQuotes = false
                        i++
                    }
                } else {
                    field.append(ch)
                    i++
                }
            } else {
                when (ch) {
                    '"' -> {
                        if (field.isEmpty()) {
                            inQuotes = true
                        } else {
                            field.append(ch)
                        }
                        i++
                    }
                    delimiter -> {
                        commitField()
                        i++
                    }
                    '\r' -> {
                        if (i + 1 < n && text[i + 1] == '\n') i += 2 else i++
                        commitRow()
                        if (rows.size >= maxRows && i < n) {
                            truncated = true
                            break
                        }
                    }
                    '\n' -> {
                        i++
                        commitRow()
                        if (rows.size >= maxRows && i < n) {
                            truncated = true
                            break
                        }
                    }
                    else -> {
                        field.append(ch)
                        i++
                    }
                }
            }
        }
        if (field.isNotEmpty() || currentRow.isNotEmpty()) {
            commitRow()
        }
        return CsvParsed(rows = rows, colCount = maxSeenCols, truncated = truncated)
    }

    private fun applyThemeTokens(template: String, darkTheme: Boolean, amoled: Boolean = false): String {
        val useAmoled = darkTheme && amoled
        return template
            .replace("__BG__", when { useAmoled -> "#000000"; darkTheme -> "#262624"; else -> "#FAF9F5" })
            .replace("__SURFACE__", when { useAmoled -> "#121210"; darkTheme -> "#2F2E2B"; else -> "#FFFFFF" })
            .replace("__SURFACE_ALT__", when { useAmoled -> "#1A1A18"; darkTheme -> "#353430"; else -> "#F2EFE7" })
            .replace("__BORDER__", when { useAmoled -> "#292826"; darkTheme -> "#3E3D3A"; else -> "#E5E1D6" })
            .replace("__TEXT__", if (darkTheme) "#ECEBE6" else "#141413")
            .replace("__MUTED__", if (useAmoled) "#96948E" else if (darkTheme) "#9E9C96" else "#6E6A63")
            .replace("__ACCENT__", if (darkTheme) "#D97757" else "#B85635")
            .replace("__KEY__", if (darkTheme) "#E2A68C" else "#9A4224")
            .replace("__STR__", if (darkTheme) "#86D993" else "#236B39")
            .replace("__NUM__", if (darkTheme) "#F3B678" else "#B45309")
            .replace("__BOOL__", if (darkTheme) "#C8B3F6" else "#6D28D9")
            .replace("__NULL__", if (darkTheme) "#F08C8C" else "#B42318")
            .replace("__HIT_BG__", if (darkTheme) "#422006" else "#FEF08A")
    }

    private val JSON_HTML_TEMPLATE = """
<!doctype html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=3,user-scalable=yes">
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'nonce-__CSP_NONCE__'; script-src 'nonce-__CSP_NONCE__'; img-src data:;">
<title>__TITLE__</title>
<style nonce="__CSP_NONCE__">
  :root {
    --bg: __BG__; --surface: __SURFACE__; --surface-alt: __SURFACE_ALT__;
    --border: __BORDER__; --text: __TEXT__; --muted: __MUTED__; --accent: __ACCENT__;
    --k: __KEY__; --s: __STR__; --n: __NUM__; --b: __BOOL__; --z: __NULL__; --hit: __HIT_BG__;
  }
  * { box-sizing: border-box; }
  html, body {
    margin: 0; padding: 0; width: 100%; height: 100%;
    background: var(--bg); color: var(--text);
    font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, "PingFang SC", sans-serif;
  }
  .bar {
    position: sticky; top: 0; z-index: 10;
    display: flex; flex-wrap: wrap; align-items: center; gap: 6px;
    padding: 8px 10px; background: var(--surface); border-bottom: 1px solid var(--border);
  }
  .search {
    flex: 1; min-width: 140px; height: 34px; padding: 0 10px;
    border-radius: 8px; border: 1px solid var(--border);
    background: var(--bg); color: var(--text); font-size: 13px;
  }
  .btn {
    height: 32px; padding: 0 10px; border-radius: 8px;
    border: 1px solid var(--border); background: var(--surface-alt);
    color: var(--text); font-size: 12px; cursor: pointer;
  }
  .meta { font-size: 11.5px; color: var(--muted); width: 100%; }
  .tree {
    padding: 10px 10px 64px 10px;
    font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
    font-size: 12.5px; line-height: 1.55; overflow-x: auto;
  }
  .node { margin-left: 14px; border-left: 1px solid var(--border); padding-left: 8px; }
  .root-node { margin-left: 0; border-left: none; padding-left: 0; }
  .row {
    display: flex; align-items: flex-start; gap: 4px;
    padding: 2px 6px; border-radius: 6px; cursor: pointer;
    word-break: break-word;
  }
  .row:active { background: var(--surface-alt); }
  .row.hit { background: var(--hit); }
  .tw {
    display: inline-block; width: 16px; text-align: center;
    color: var(--muted); user-select: none; flex-shrink: 0;
  }
  .jk { color: var(--k); font-weight: 600; }
  .js { color: var(--s); }
  .jn { color: var(--n); }
  .jb { color: var(--b); font-weight: 600; }
  .jz { color: var(--z); font-style: italic; }
  .cnt { color: var(--muted); font-size: 11px; margin-left: 4px; }
  .hidden { display: none; }
  .pathbar {
    position: fixed; left: 0; right: 0; bottom: 0; z-index: 15;
    display: flex; align-items: center; gap: 8px;
    padding: 8px 12px; background: var(--surface); border-top: 1px solid var(--border);
  }
  .pathtxt {
    flex: 1; font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
    font-size: 12px; color: var(--accent); overflow: hidden; text-overflow: ellipsis; white-space: nowrap;
  }
  .offscreen-copy {
    position: fixed; top: -9999px; left: -9999px; width: 1px; height: 1px;
    opacity: 0; pointer-events: none;
  }
  .errbox { padding: 16px; color: var(--z); font-size: 13px; }
</style>
</head>
<body>
<div class="bar">
  <input id="q" class="search" type="search" placeholder="搜索键名或值…">
  <button id="exp" class="btn" type="button">展开</button>
  <button id="col" class="btn" type="button">折叠</button>
  <div id="meta" class="meta">__SUMMARY__</div>
</div>
<div id="tree" class="tree"></div>
<div class="pathbar">
  <div id="jpath" class="pathtxt">点击任意节点复制 JSONPath</div>
  <button id="cpy" class="btn" type="button">复制路径</button>
</div>
<script id="ml-data-b64" type="application/octet-stream">__DATA_B64__</script>
<script nonce="__CSP_NONCE__">
(function() {
  var MAX_DEPTH = 48;
  var MAX_EXPAND_ALL = 2500;
  var treeEl = document.getElementById('tree');
  var metaEl = document.getElementById('meta');
  var pathEl = document.getElementById('jpath');
  var baseSummary = metaEl.textContent;
  var currentPath = '$';
  var currentQuery = '';

  function decodeB64(str) {
    var bin = atob((str || '').trim());
    var arr = new Uint8Array(bin.length);
    for (var i = 0; i < bin.length; i++) arr[i] = bin.charCodeAt(i);
    if (typeof TextDecoder !== 'undefined') return new TextDecoder('utf-8').decode(arr);
    return decodeURIComponent(escape(bin));
  }
  function esc(s) {
    return String(s).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;');
  }
  function legacyCopy(txt) {
    var ta = null;
    try {
      ta = document.createElement('textarea');
      ta.className = 'offscreen-copy';
      ta.setAttribute('readonly', '');
      ta.value = txt;
      document.body.appendChild(ta);
      ta.select();
      var ok = !!(document.execCommand && document.execCommand('copy'));
      document.body.removeChild(ta);
      return ok;
    } catch (e) {
      try { if (ta && ta.parentNode) ta.parentNode.removeChild(ta); } catch (ignored) {}
      return false;
    }
  }
  function copyText(txt, onDone) {
    if (navigator.clipboard && navigator.clipboard.writeText) {
      navigator.clipboard.writeText(txt).then(
        function() { onDone(true); },
        function() { onDone(legacyCopy(txt)); }
      );
    } else {
      onDone(legacyCopy(txt));
    }
  }
  function copyAndReport(path) {
    currentPath = path;
    pathEl.textContent = path;
    copyText(path, function(ok) {
      if (currentPath === path) {
        pathEl.textContent = path + (ok ? '（已复制）' : '（复制失败）');
      }
    });
  }
  function formatPath(parent, key, isArr) {
    if (isArr) return parent + '[' + key + ']';
    if (/^[A-Za-z_][A-Za-z0-9_]*$/.test(key)) return parent + '.' + key;
    return parent + '["' + String(key).replace(/"/g, '\\"') + '"]';
  }
  function renderPrimitive(val) {
    if (val === null) return '<span class="jz">null</span>';
    var t = typeof val;
    if (t === 'string') return '<span class="js">"' + esc(val) + '"</span>';
    if (t === 'number') return '<span class="jn">' + esc(val) + '</span>';
    if (t === 'boolean') return '<span class="jb">' + String(val) + '</span>';
    return esc(String(val));
  }

  function valueMatchesQuery(val, q, depth) {
    if (depth >= MAX_DEPTH || val === null || typeof val !== 'object') {
      return String(val).toLowerCase().indexOf(q) >= 0;
    }
    if (Array.isArray(val)) {
      for (var i = 0; i < val.length; i++) {
        if (String(i).indexOf(q) >= 0 || valueMatchesQuery(val[i], q, depth + 1)) return true;
      }
      return false;
    }
    var ks = Object.keys(val);
    for (var k = 0; k < ks.length; k++) {
      var kn = ks[k];
      if (kn.toLowerCase().indexOf(q) >= 0 || valueMatchesQuery(val[kn], q, depth + 1)) return true;
    }
    return false;
  }

  function ensureChildrenBuilt(wrap) {
    if (wrap._built || !wrap._hasKids) return;
    wrap._built = true;
    var val = wrap._val;
    var isArr = wrap._isArr;
    var path = wrap._path;
    var depth = wrap._depth;
    var children = wrap._children;
    if (isArr) {
      for (var i = 0; i < val.length; i++) {
        children.appendChild(buildNode(i, val[i], formatPath(path, i, true), depth + 1, true));
      }
    } else {
      var keys = wrap._keys || Object.keys(val);
      for (var k = 0; k < keys.length; k++) {
        var kn = keys[k];
        children.appendChild(buildNode(kn, val[kn], formatPath(path, kn, false), depth + 1, false));
      }
    }
    var closer = document.createElement('div');
    closer.className = 'row';
    closer.innerHTML = '<span class="tw"></span><span>' + (isArr ? ']' : '}') + '</span>';
    children.appendChild(closer);
  }

  function buildNode(key, val, path, depth, isArrItem) {
    var wrap = document.createElement('div');
    wrap.className = depth === 0 ? 'node root-node' : 'node';
    var isObj = val !== null && typeof val === 'object';
    var isArr = Array.isArray(val);
    var row = document.createElement('div');
    row.className = 'row';
    row.setAttribute('data-path', path);

    var keyHtml = key === null ? '' : (isArrItem ? '<span class="cnt">[' + esc(key) + ']</span> ' : '<span class="jk">"' + esc(key) + '"</span>: ');
    if (isObj && depth >= MAX_DEPTH) {
      var cappedCount = isArr ? val.length : Object.keys(val).length;
      row.innerHTML = '<span class="tw">·</span><span>' + keyHtml + (isArr ? '[… ' : '{… ') +
        '<span class="cnt">' + cappedCount + (isArr ? ' 项' : ' 键') + ' · 达最大深度 ' + MAX_DEPTH + '</span>' + (isArr ? ']' : '}') + '</span>';
      wrap.appendChild(row);
      wrap._hasKids = false;
      wrap._searchText = (key === null ? '' : String(key)).toLowerCase();
      row.addEventListener('click', function() { copyAndReport(path); });
    } else if (isObj) {
      var keys = isArr ? null : Object.keys(val);
      var count = isArr ? val.length : keys.length;
      var openBrace = isArr ? '[' : '{';
      var closeBrace = isArr ? ']' : '}';
      var collapsed = depth >= 2 && count > 0;
      var cbCls = (collapsed || count === 0) ? 'cb' : 'cb hidden';
      row.innerHTML = '<span class="tw">' + (count > 0 ? (collapsed ? '▸' : '▾') : '·') + '</span>' +
        '<span>' + keyHtml + openBrace + '<span class="cnt">' + count + (isArr ? ' 项' : ' 键') + '</span>' + '<span class="' + cbCls + '">' + closeBrace + '</span></span>';
      wrap.appendChild(row);

      var children = document.createElement('div');
      children.className = collapsed ? 'children hidden' : 'children';
      wrap.appendChild(children);

      wrap._children = children;
      wrap._tw = row.querySelector('.tw');
      wrap._cb = row.querySelector('.cb');
      wrap._hasKids = count > 0;
      wrap._built = false;
      wrap._val = val;
      wrap._keys = keys;
      wrap._isArr = isArr;
      wrap._path = path;
      wrap._depth = depth;
      wrap._ancestorMatched = false;
      wrap._searchText = (key === null ? '' : String(key)).toLowerCase();

      if (!collapsed && count > 0) {
        ensureChildrenBuilt(wrap);
      }

      row.addEventListener('click', function() {
        copyAndReport(path);
        if (wrap._hasKids) {
          var hide = !children.classList.contains('hidden');
          if (!hide) {
            ensureChildrenBuilt(wrap);
            if (currentQuery.length > 0) {
              applyFilter(wrap, currentQuery, wrap._ancestorMatched);
            }
          }
          children.classList.toggle('hidden', hide);
          wrap._tw.textContent = hide ? '▸' : '▾';
          if (wrap._cb) wrap._cb.classList.toggle('hidden', !hide);
        }
      });
    } else {
      row.innerHTML = '<span class="tw"></span><span>' + keyHtml + renderPrimitive(val) + '</span>';
      wrap.appendChild(row);
      wrap._hasKids = false;
      wrap._searchText = ((key === null ? '' : String(key)) + ' ' + String(val)).toLowerCase();
      row.addEventListener('click', function() { copyAndReport(path); });
    }
    wrap._row = row;
    return wrap;
  }

  function setAllCollapsed(node, collapse, budget) {
    if (!node._hasKids || !node._children) return;
    if (!collapse) {
      if (budget.count >= MAX_EXPAND_ALL) {
        budget.capped = true;
        return;
      }
      ensureChildrenBuilt(node);
      budget.count += 1;
    }
    node._children.classList.toggle('hidden', collapse);
    if (node._tw) node._tw.textContent = collapse ? '▸' : '▾';
    if (node._cb) node._cb.classList.toggle('hidden', !collapse);
    if (node._built) {
      var kids = node._children.children;
      for (var i = 0; i < kids.length; i++) {
        if (kids[i]._row) setAllCollapsed(kids[i], collapse, budget);
      }
    }
  }

  function applyFilter(node, q, ancestorMatched) {
    var selfMatch = q.length > 0 && node._searchText && node._searchText.indexOf(q) >= 0;
    var effectiveAncestor = !!ancestorMatched || selfMatch;
    node._ancestorMatched = !!ancestorMatched;
    if (node._row) node._row.classList.toggle('hit', selfMatch);

    var childHits = 0;
    if (node._hasKids && node._children) {
      if (q.length === 0) {
        if (node._built) {
          var clearKids = node._children.children;
          for (var c = 0; c < clearKids.length; c++) {
            if (clearKids[c]._row) applyFilter(clearKids[c], '', false);
          }
        }
      } else {
        if (!node._built && valueMatchesQuery(node._val, q, node._depth)) {
          ensureChildrenBuilt(node);
        }
        if (node._built) {
          var kids = node._children.children;
          for (var i = 0; i < kids.length; i++) {
            if (kids[i]._row) childHits += applyFilter(kids[i], q, effectiveAncestor);
          }
          if (childHits > 0) {
            node._children.classList.remove('hidden');
            if (node._tw) node._tw.textContent = '▾';
            if (node._cb) node._cb.classList.add('hidden');
          }
        }
      }
    }
    var visible = q.length === 0 || !!ancestorMatched || selfMatch || childHits > 0;
    node.classList.toggle('hidden', !visible);
    return (selfMatch ? 1 : 0) + childHits;
  }

  try {
    var rootData = JSON.parse(decodeB64(document.getElementById('ml-data-b64').textContent));
    var rootEl = buildNode(null, rootData, '$', 0, false);
    treeEl.appendChild(rootEl);

    document.getElementById('exp').addEventListener('click', function() {
      var budget = { count: 0, capped: false };
      setAllCollapsed(rootEl, false, budget);
      metaEl.textContent = budget.capped
        ? (baseSummary + ' · 节点较多，已安全展开前 ' + MAX_EXPAND_ALL + ' 层节点')
        : baseSummary;
    });
    document.getElementById('col').addEventListener('click', function() {
      setAllCollapsed(rootEl, true, { count: 0, capped: false });
      metaEl.textContent = baseSummary;
    });
    document.getElementById('cpy').addEventListener('click', function() {
      copyAndReport(currentPath);
    });
    var qTimer = null;
    document.getElementById('q').addEventListener('input', function(ev) {
      var raw = String(ev.target.value || '');
      clearTimeout(qTimer);
      qTimer = setTimeout(function() {
        currentQuery = raw.trim().toLowerCase();
        var hits = applyFilter(rootEl, currentQuery, false);
        metaEl.textContent = currentQuery ? (baseSummary + ' · 命中 ' + hits + ' 处') : baseSummary;
      }, 120);
    });
  } catch (err) {
    treeEl.innerHTML = '<div class="errbox">交互 JSON 树渲染失败：' + esc(err && err.message ? err.message : String(err)) + '</div>';
  }
})();
</script>
</body>
</html>
""".trimIndent()

    private val CSV_HTML_TEMPLATE = """
<!doctype html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=3,user-scalable=yes">
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'nonce-__CSP_NONCE__'; script-src 'nonce-__CSP_NONCE__'; img-src data:;">
<title>__TITLE__</title>
<style nonce="__CSP_NONCE__">
  :root {
    --bg: __BG__; --surface: __SURFACE__; --surface-alt: __SURFACE_ALT__;
    --border: __BORDER__; --text: __TEXT__; --muted: __MUTED__; --accent: __ACCENT__;
  }
  * { box-sizing: border-box; }
  html, body {
    margin: 0; padding: 0; width: 100%; height: 100%;
    background: var(--bg); color: var(--text);
    font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, "PingFang SC", sans-serif;
    display: flex; flex-direction: column;
  }
  .bar {
    display: flex; flex-wrap: wrap; align-items: center; gap: 6px;
    padding: 8px 10px; background: var(--surface); border-bottom: 1px solid var(--border);
  }
  .search {
    flex: 1; min-width: 140px; height: 34px; padding: 0 10px;
    border-radius: 8px; border: 1px solid var(--border);
    background: var(--bg); color: var(--text); font-size: 13px;
  }
  .btn {
    height: 32px; padding: 0 10px; border-radius: 8px;
    border: 1px solid var(--border); background: var(--surface-alt);
    color: var(--text); font-size: 12px; cursor: pointer;
  }
  .btn:disabled { opacity: 0.45; cursor: default; }
  .meta { font-size: 11.5px; color: var(--muted); width: 100%; }
  .wrap { flex: 1; overflow: auto; -webkit-overflow-scrolling: touch; }
  table { border-collapse: separate; border-spacing: 0; min-width: 100%; font-size: 12.5px; }
  thead th {
    position: sticky; top: 0; z-index: 4;
    background: var(--surface-alt); color: var(--text);
    text-align: left; font-weight: 600; padding: 8px 10px;
    border-bottom: 1.5px solid var(--border); border-right: 1px solid var(--border);
    white-space: nowrap; cursor: pointer; user-select: none;
  }
  thead th.sorted { color: var(--accent); }
  tbody td {
    padding: 7px 10px; border-bottom: 1px solid var(--border); border-right: 1px solid var(--border);
    vertical-align: top; white-space: nowrap;
    font-variant-numeric: tabular-nums;
  }
  tbody td.wrap-cell {
    white-space: pre-wrap; min-width: 220px; max-width: 360px; overflow-wrap: break-word;
  }
  tbody tr:nth-child(even) { background: var(--surface); }
  .rownum { color: var(--muted); text-align: right; white-space: nowrap; user-select: none; }
  .empty { padding: 28px; text-align: center; color: var(--muted); font-size: 13px; }
  .pager {
    display: flex; align-items: center; justify-content: space-between; gap: 8px;
    padding: 8px 12px; background: var(--surface); border-top: 1px solid var(--border);
    font-size: 12px; color: var(--muted);
  }
  .hidden { display: none; }
</style>
</head>
<body>
<div class="bar">
  <input id="q" class="search" type="search" placeholder="筛选任意列内容…">
  <button id="rst" class="btn" type="button">重置排序</button>
  <div id="meta" class="meta">__SUMMARY__</div>
</div>
<div class="wrap">
  <table id="tbl"><thead id="th"></thead><tbody id="tb"></tbody></table>
  <div id="empty" class="empty"></div>
</div>
<div id="pager" class="pager hidden">
  <button id="prev" class="btn" type="button">上一页</button>
  <span id="pageinfo">第 1 / 1 页</span>
  <button id="next" class="btn" type="button">下一页</button>
</div>
<script id="ml-data-b64" type="application/octet-stream">__DATA_B64__</script>
<script nonce="__CSP_NONCE__">
(function() {
  var PAGE_SIZE = 200;
  function decodeB64(str) {
    var bin = atob((str || '').trim());
    var arr = new Uint8Array(bin.length);
    for (var i = 0; i < bin.length; i++) arr[i] = bin.charCodeAt(i);
    if (typeof TextDecoder !== 'undefined') return new TextDecoder('utf-8').decode(arr);
    return decodeURIComponent(escape(bin));
  }
  function esc(s) {
    return String(s).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;');
  }
  function parseNum(s) {
    var t = String(s || '').trim().replace(/^(-?)[\x24¥€£+]/, '$1').replace(/%$/, '').replace(/,/g, '');
    if (!t || !/^-?\d+(?:\.\d+)?$/.test(t)) return null;
    var n = parseFloat(t);
    return isNaN(n) ? null : n;
  }

  var thEl = document.getElementById('th');
  var tbEl = document.getElementById('tb');
  var metaEl = document.getElementById('meta');
  var emptyEl = document.getElementById('empty');
  var pagerEl = document.getElementById('pager');
  var prevBtn = document.getElementById('prev');
  var nextBtn = document.getElementById('next');
  var pageInfoEl = document.getElementById('pageinfo');

  try {
    var payload = JSON.parse(decodeB64(document.getElementById('ml-data-b64').textContent));
    var headers = payload.headers || [];
    var allRows = (payload.rows || []).map(function(r, i) { return { idx: i + 1, cells: r, hay: r.join('\t').toLowerCase() }; });
    var sortCol = -1;
    var sortDir = 0;
    var query = '';
    var page = 0;
    var filterTimer = null;

    function renderHead() {
      var html = '<tr><th class="rownum">#</th>';
      for (var c = 0; c < headers.length; c++) {
        var indicator = sortCol === c ? (sortDir === 1 ? ' ▲' : ' ▼') : '';
        var cls = sortCol === c ? ' class="sorted"' : '';
        html += '<th' + cls + ' data-col="' + c + '">' + esc(headers[c]) + indicator + '</th>';
      }
      html += '</tr>';
      thEl.innerHTML = html;
      var ths = thEl.querySelectorAll('th[data-col]');
      for (var i = 0; i < ths.length; i++) {
        (function(el) {
          el.addEventListener('click', function() {
            var col = parseInt(el.getAttribute('data-col'), 10);
            if (sortCol !== col) { sortCol = col; sortDir = 1; }
            else if (sortDir === 1) { sortDir = -1; }
            else { sortCol = -1; sortDir = 0; }
            page = 0;
            render();
          });
        })(ths[i]);
      }
    }

    function render() {
      renderHead();
      var filtered = query ? allRows.filter(function(r) { return r.hay.indexOf(query) >= 0; }) : allRows.slice();
      if (sortCol >= 0 && sortDir !== 0) {
        filtered.sort(function(a, b) {
          var av = a.cells[sortCol] || '';
          var bv = b.cells[sortCol] || '';
          var an = parseNum(av);
          var bn = parseNum(bv);
          var cmp = (an !== null && bn !== null) ? (an - bn) : av.localeCompare(bv, 'zh-CN');
          return cmp * sortDir;
        });
      }
      var totalPages = Math.max(1, Math.ceil(filtered.length / PAGE_SIZE));
      if (page >= totalPages) page = totalPages - 1;
      if (page < 0) page = 0;
      var start = page * PAGE_SIZE;
      var end = Math.min(filtered.length, start + PAGE_SIZE);

      var pageSuffix = totalPages > 1 ? (' · 第 ' + (page + 1) + '/' + totalPages + ' 页') : '';
      metaEl.textContent = '显示 ' + filtered.length + ' / ' + allRows.length + ' 行 · ' + headers.length + ' 列' + pageSuffix + (payload.truncated ? '（已截断）' : '');
      pagerEl.classList.toggle('hidden', totalPages <= 1);
      pageInfoEl.textContent = '第 ' + (page + 1) + ' / ' + totalPages + ' 页（第 ' + (filtered.length ? (start + 1) : 0) + '–' + end + ' 行）';
      prevBtn.disabled = page <= 0;
      nextBtn.disabled = page >= totalPages - 1;

      if (filtered.length === 0) {
        tbEl.innerHTML = '';
        emptyEl.textContent = query ? '未找到匹配行' : '表格无数据行';
        return;
      }
      emptyEl.textContent = '';
      var parts = [];
      for (var r = start; r < end; r++) {
        var row = filtered[r];
        var tr = '<tr><td class="rownum">' + row.idx + '</td>';
        for (var c = 0; c < headers.length; c++) {
          var cell = row.cells[c] || '';
          var wrapLong = cell.indexOf('\n') >= 0 || (cell.length > 64 && cell.indexOf(' ') >= 0);
          tr += (wrapLong ? '<td class="wrap-cell">' : '<td>') + esc(cell) + '</td>';
        }
        tr += '</tr>';
        parts.push(tr);
      }
      tbEl.innerHTML = parts.join('');
    }

    document.getElementById('q').addEventListener('input', function(ev) {
      var raw = String(ev.target.value || '');
      clearTimeout(filterTimer);
      filterTimer = setTimeout(function() {
        query = raw.trim().toLowerCase();
        page = 0;
        render();
      }, 180);
    });
    document.getElementById('rst').addEventListener('click', function() {
      sortCol = -1; sortDir = 0; page = 0;
      render();
    });
    prevBtn.addEventListener('click', function() {
      if (page > 0) { page--; render(); }
    });
    nextBtn.addEventListener('click', function() {
      page++; render();
    });
    render();
  } catch (err) {
    emptyEl.textContent = '表格预览渲染失败：' + (err && err.message ? err.message : String(err));
  }
})();
</script>
</body>
</html>
""".trimIndent()
}
