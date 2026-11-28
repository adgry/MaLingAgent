package cn.adgry.maling.preview

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.Base64

/**
 * Wave 8A 离线交互式结构化数据（JSON / CSV / TSV）HTML5 渲染器。
 *
 * - 100% 离线零 CDN，每次渲染生成独立 128-bit `SecureRandom` CSP `'nonce-...'`，**零 `'unsafe-inline'`**；
 * - 原始数据通过 `<script id="ml-data-b64" type="application/octet-stream">` Base64 传入，彻底杜绝 `</script>` 注入；
 * - JSON 模式：可折叠树、键/值实时搜索过滤、全部展开/折叠、点击复制 JSONPath（`$.a[0].b`）；
 * - CSV/TSV 模式：UTF-8 / BOM / GB18030 自动识别 + RFC-4180 状态机解析 + 实时行过滤 + 列头点击智能数值/字典排序（▲/▼）+ 冻结表头。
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
    ): Result<ConvertedHtml> = runCatching {
        require(file.isFile) { "JSON 文件不存在：${file.name}" }
        val limit = maxBytes.coerceAtLeast(1024)
        val bytes = readBoundedBytes(file, limit + 1)
        if (bytes.size > limit) {
            throw IllegalArgumentException("JSON 文件超过 ${limit / 1024} KB 交互树上限，请使用源码视图查看")
        }
        val text = decodeUtf8OrGb18030(bytes)
        renderJsonHtml(text, darkTheme = darkTheme, maxBytes = limit, title = file.name).getOrThrow()
    }

    /**
     * 将 JSON 文本渲染为带折叠树、搜索过滤与点击复制 JSONPath 的离线交互式 HTML。
     */
    fun renderJsonHtml(
        rawJson: String,
        darkTheme: Boolean,
        maxBytes: Int = DEFAULT_MAX_JSON_BYTES,
        title: String = "JSON 预览",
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
        val html = applyThemeTokens(JSON_HTML_TEMPLATE, darkTheme)
            .replace("__CSP_NONCE__", nonce)
            .replace("__TITLE__", escapeHtml(title))
            .replace("__SUMMARY__", escapeHtml(summary))
            .replace("__DATA_B64__", dataB64)

        ConvertedHtml(html = html, truncated = false, summary = summary)
    }

    /**
     * 将 `.csv` / `.tsv` 文件解析（UTF-8 / BOM / GB18030 自动识别 + RFC-4180）并渲染为可实时筛选与列排序的离线 HTML。
     */
    fun renderInteractiveCsvHtml(
        file: File,
        delimiter: Char = ',',
        darkTheme: Boolean = false,
        maxRows: Int = MAX_CSV_ROWS,
        maxCols: Int = MAX_CSV_COLS,
    ): Result<ConvertedHtml> = runCatching {
        require(file.isFile) { "表格文件不存在：${file.name}" }
        val effectiveDelimiter = if (delimiter == ',' && file.extension.equals("tsv", ignoreCase = true)) {
            '\t'
        } else {
            delimiter
        }
        val rawBytes = readBoundedBytes(file, MAX_CSV_RAW_BYTES + 1)
        val rawTruncated = rawBytes.size > MAX_CSV_RAW_BYTES
        val usableBytes = if (rawTruncated) rawBytes.copyOf(MAX_CSV_RAW_BYTES) else rawBytes
        val decodedText = decodeUtf8OrGb18030(usableBytes)
        val safeMaxRows = maxRows.coerceAtLeast(1)
        val parsed = parseRfc4180(
            text = decodedText,
            delimiter = effectiveDelimiter,
            maxRows = safeMaxRows + 1,
            maxCols = maxCols.coerceAtLeast(1),
        )
        val truncated = rawTruncated || parsed.truncated

        val headerRow = parsed.rows.firstOrNull().orEmpty()
        val dataRows = if (parsed.rows.size > 1) parsed.rows.drop(1) else emptyList()
        val colCount = maxOf(parsed.colCount, headerRow.size)
        val normalizedHeaders = (0 until colCount).map { idx ->
            headerRow.getOrNull(idx)?.takeIf { it.isNotBlank() } ?: "列 ${idx + 1}"
        }

        val payloadJson = buildJsonObject {
            put("headers", buildJsonArray { normalizedHeaders.forEach { add(JsonPrimitive(it)) } })
            put(
                "rows",
                buildJsonArray {
                    dataRows.forEach { row ->
                        add(
                            buildJsonArray {
                                for (c in 0 until colCount) {
                                    add(JsonPrimitive(row.getOrNull(c).orEmpty()))
                                }
                            },
                        )
                    }
                },
            )
            put("truncated", truncated)
        }.toString()

        val summary = "${dataRows.size} 行数据 · $colCount 列" + if (truncated) "（已截断）" else ""
        val nonce = generateCspNonce()
        val dataB64 = Base64.getEncoder().encodeToString(payloadJson.toByteArray(StandardCharsets.UTF_8))
        val html = applyThemeTokens(CSV_HTML_TEMPLATE, darkTheme)
            .replace("__CSP_NONCE__", nonce)
            .replace("__TITLE__", escapeHtml(file.name))
            .replace("__SUMMARY__", escapeHtml(summary))
            .replace("__DATA_B64__", dataB64)

        ConvertedHtml(html = html, truncated = truncated, summary = summary)
    }

    private fun readBoundedBytes(file: File, maxBytes: Int): ByteArray {
        val baos = ByteArrayOutputStream(minOf(maxBytes, 32_768))
        val buf = ByteArray(8192)
        var total = 0
        file.inputStream().buffered().use { input ->
            while (total < maxBytes) {
                val n = input.read(buf, 0, minOf(buf.size, maxBytes - total))
                if (n < 0) break
                baos.write(buf, 0, n)
                total += n
            }
        }
        return baos.toByteArray()
    }

    /** 优先严格 UTF-8 解码（支持 BOM），若遇非法 UTF-8 字节序列自动回退至 GB18030（兼容中文 Excel 导出）。 */
    internal fun decodeUtf8OrGb18030(bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""
        val hasUtf8Bom = bytes.size >= 3 &&
            bytes[0] == 0xEF.toByte() &&
            bytes[1] == 0xBB.toByte() &&
            bytes[2] == 0xBF.toByte()
        if (hasUtf8Bom) {
            return String(bytes, 3, bytes.size - 3, StandardCharsets.UTF_8)
        }
        val probeLen = minOf(bytes.size, 64 * 1024)
        var checkLen = probeLen
        if (probeLen < bytes.size && checkLen > 4) {
            var cont = 0
            while (cont < 3 && checkLen > 0 && ((bytes[checkLen - 1].toInt() and 0xC0) == 0x80)) {
                checkLen--
                cont++
            }
            if (checkLen > 0 && ((bytes[checkLen - 1].toInt() and 0x80) != 0)) {
                checkLen--
            }
        }
        val isUtf8 = runCatching {
            val dec = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            dec.decode(ByteBuffer.wrap(bytes, 0, checkLen))
            true
        }.getOrDefault(false)

        if (isUtf8) {
            return String(bytes, StandardCharsets.UTF_8)
        }
        val gb = runCatching { Charset.forName("GB18030") }.getOrElse { StandardCharsets.UTF_8 }
        return String(bytes, gb)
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

    private fun applyThemeTokens(template: String, darkTheme: Boolean): String = template
        .replace("__BG__", if (darkTheme) "#0B0E14" else "#F8FAFC")
        .replace("__SURFACE__", if (darkTheme) "#141923" else "#FFFFFF")
        .replace("__SURFACE_ALT__", if (darkTheme) "#1C2331" else "#F1F5F9")
        .replace("__BORDER__", if (darkTheme) "#2D3648" else "#CBD5E1")
        .replace("__TEXT__", if (darkTheme) "#E6EDF3" else "#0F172A")
        .replace("__MUTED__", if (darkTheme) "#94A3B8" else "#475569")
        .replace("__ACCENT__", if (darkTheme) "#60A5FA" else "#2563EB")
        .replace("__KEY__", if (darkTheme) "#93C5FD" else "#1D4ED8")
        .replace("__STR__", if (darkTheme) "#86EFAC" else "#15803D")
        .replace("__NUM__", if (darkTheme) "#FDBA74" else "#C2410C")
        .replace("__BOOL__", if (darkTheme) "#C4B5FD" else "#7C3AED")
        .replace("__NULL__", if (darkTheme) "#F87171" else "#B91C1C")
        .replace("__HIT_BG__", if (darkTheme) "#422006" else "#FEF08A")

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
  function copyText(txt) {
    if (navigator.clipboard && navigator.clipboard.writeText) {
      navigator.clipboard.writeText(txt).catch(function() { legacyCopy(txt); });
    } else {
      legacyCopy(txt);
    }
  }
  function legacyCopy(txt) {
    try {
      var ta = document.createElement('textarea');
      ta.value = txt;
      document.body.appendChild(ta);
      ta.select();
      document.execCommand('copy');
      document.body.removeChild(ta);
    } catch (e) {}
  }

  var rootData = JSON.parse(decodeB64(document.getElementById('ml-data-b64').textContent));
  var treeEl = document.getElementById('tree');
  var metaEl = document.getElementById('meta');
  var pathEl = document.getElementById('jpath');
  var currentPath = '$';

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

  function buildNode(key, val, path, depth, isArrItem) {
    var wrap = document.createElement('div');
    wrap.className = depth === 0 ? 'node root-node' : 'node';
    var isObj = val !== null && typeof val === 'object';
    var isArr = Array.isArray(val);
    var row = document.createElement('div');
    row.className = 'row';
    row.setAttribute('data-path', path);

    var keyHtml = key === null ? '' : (isArrItem ? '<span class="cnt">[' + esc(key) + ']</span> ' : '<span class="jk">"' + esc(key) + '"</span>: ');
    if (isObj) {
      var keys = isArr ? val : Object.keys(val);
      var count = keys.length;
      var openBrace = isArr ? '[' : '{';
      var closeBrace = isArr ? ']' : '}';
      var collapsed = depth >= 2 && count > 0;
      var cbCls = (collapsed || count === 0) ? 'cb' : 'cb hidden';
      row.innerHTML = '<span class="tw">' + (count > 0 ? (collapsed ? '▸' : '▾') : '·') + '</span>' +
        '<span>' + keyHtml + openBrace + '<span class="cnt">' + count + (isArr ? ' 项' : ' 键') + '</span>' + '<span class="' + cbCls + '">' + closeBrace + '</span></span>';
      wrap.appendChild(row);

      var children = document.createElement('div');
      children.className = collapsed ? 'children hidden' : 'children';
      if (count > 0) {
        if (isArr) {
          for (var i = 0; i < val.length; i++) {
            children.appendChild(buildNode(i, val[i], formatPath(path, i, true), depth + 1, true));
          }
        } else {
          for (var k = 0; k < keys.length; k++) {
            var kn = keys[k];
            children.appendChild(buildNode(kn, val[kn], formatPath(path, kn, false), depth + 1, false));
          }
        }
        var closer = document.createElement('div');
        closer.className = 'row';
        closer.innerHTML = '<span class="tw"></span><span>' + closeBrace + '</span>';
        children.appendChild(closer);
      }
      wrap.appendChild(children);
      wrap._children = children;
      wrap._tw = row.querySelector('.tw');
      wrap._cb = row.querySelector('.cb');
      wrap._hasKids = count > 0;
      wrap._searchText = (key === null ? '' : String(key)).toLowerCase();

      row.addEventListener('click', function() {
        currentPath = path;
        pathEl.textContent = path + '（已复制）';
        copyText(path);
        if (wrap._hasKids) {
          var hide = !children.classList.contains('hidden');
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
      row.addEventListener('click', function() {
        currentPath = path;
        pathEl.textContent = path + '（已复制）';
        copyText(path);
      });
    }
    wrap._row = row;
    return wrap;
  }

  var rootEl = buildNode(null, rootData, '$', 0, false);
  treeEl.appendChild(rootEl);

  function setAllCollapsed(node, collapse) {
    if (node._hasKids && node._children) {
      node._children.classList.toggle('hidden', collapse);
      if (node._tw) node._tw.textContent = collapse ? '▸' : '▾';
      if (node._cb) node._cb.classList.toggle('hidden', !collapse);
      var kids = node._children.children;
      for (var i = 0; i < kids.length; i++) {
        if (kids[i]._row) setAllCollapsed(kids[i], collapse);
      }
    }
  }

  function applyFilter(node, q) {
    var selfMatch = q.length > 0 && node._searchText && node._searchText.indexOf(q) >= 0;
    if (node._row) node._row.classList.toggle('hit', selfMatch);
    var childHits = 0;
    if (node._hasKids && node._children) {
      var kids = node._children.children;
      for (var i = 0; i < kids.length; i++) {
        if (kids[i]._row) childHits += applyFilter(kids[i], q);
      }
      if (q.length > 0 && childHits > 0) {
        node._children.classList.remove('hidden');
        if (node._tw) node._tw.textContent = '▾';
        if (node._cb) node._cb.classList.add('hidden');
      }
    }
    var visible = q.length === 0 || selfMatch || childHits > 0;
    node.classList.toggle('hidden', !visible);
    return (selfMatch ? 1 : 0) + childHits;
  }

  document.getElementById('exp').addEventListener('click', function() { setAllCollapsed(rootEl, false); });
  document.getElementById('col').addEventListener('click', function() { setAllCollapsed(rootEl, true); });
  document.getElementById('cpy').addEventListener('click', function() {
    copyText(currentPath);
    pathEl.textContent = currentPath + '（已复制）';
  });
  var baseSummary = metaEl.textContent;
  document.getElementById('q').addEventListener('input', function(ev) {
    var q = String(ev.target.value || '').trim().toLowerCase();
    var hits = applyFilter(rootEl, q);
    metaEl.textContent = q ? (baseSummary + ' · 命中 ' + hits + ' 处') : baseSummary;
  });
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
    vertical-align: top; max-width: 320px; word-break: break-word;
    font-variant-numeric: tabular-nums;
  }
  tbody tr:nth-child(even) { background: var(--surface); }
  .rownum { color: var(--muted); text-align: right; white-space: nowrap; user-select: none; }
  .empty { padding: 28px; text-align: center; color: var(--muted); font-size: 13px; }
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
<script id="ml-data-b64" type="application/octet-stream">__DATA_B64__</script>
<script nonce="__CSP_NONCE__">
(function() {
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
    var t = String(s || '').trim().replace(/^[\x24¥€£+]/, '').replace(/%$/, '').replace(/,/g, '');
    if (!t || !/^-?\d+(?:\.\d+)?$/.test(t)) return null;
    var n = parseFloat(t);
    return isNaN(n) ? null : n;
  }

  var payload = JSON.parse(decodeB64(document.getElementById('ml-data-b64').textContent));
  var headers = payload.headers || [];
  var allRows = (payload.rows || []).map(function(r, i) { return { idx: i + 1, cells: r, hay: r.join('\t').toLowerCase() }; });
  var sortCol = -1;
  var sortDir = 0; // 0=none, 1=asc, -1=desc
  var query = '';

  var thEl = document.getElementById('th');
  var tbEl = document.getElementById('tb');
  var metaEl = document.getElementById('meta');
  var emptyEl = document.getElementById('empty');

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
    metaEl.textContent = '显示 ' + filtered.length + ' / ' + allRows.length + ' 行 · ' + headers.length + ' 列' + (payload.truncated ? '（已截断）' : '');
    if (filtered.length === 0) {
      tbEl.innerHTML = '';
      emptyEl.textContent = query ? '未找到匹配行' : '表格无数据行';
      return;
    }
    emptyEl.textContent = '';
    var parts = [];
    for (var r = 0; r < filtered.length; r++) {
      var row = filtered[r];
      var tr = '<tr><td class="rownum">' + row.idx + '</td>';
      for (var c = 0; c < headers.length; c++) {
        tr += '<td>' + esc(row.cells[c] || '') + '</td>';
      }
      tr += '</tr>';
      parts.push(tr);
    }
    tbEl.innerHTML = parts.join('');
  }

  document.getElementById('q').addEventListener('input', function(ev) {
    query = String(ev.target.value || '').trim().toLowerCase();
    render();
  });
  document.getElementById('rst').addEventListener('click', function() {
    sortCol = -1; sortDir = 0;
    render();
  });
  render();
})();
</script>
</body>
</html>
""".trimIndent()
}
