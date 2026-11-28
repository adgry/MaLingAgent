package cn.adgry.maling.tools

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.net.Uri
import android.net.http.SslError
import android.os.Build
import android.provider.CalendarContract
import android.view.View
import android.webkit.CookieManager
import android.webkit.SslErrorHandler
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import cn.adgry.maling.MaLingApp
import cn.adgry.maling.agent.ToolDef
import cn.adgry.maling.plugin.PluginExecutor
import cn.adgry.maling.provider.LlmClient
import cn.adgry.maling.provider.await
import cn.adgry.maling.service.MlAccessibilityService
import cn.adgry.maling.shell.ShellAccess
import cn.adgry.maling.util.JsonArg
import cn.adgry.maling.util.ProxySupport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import java.io.ByteArrayInputStream
import java.io.File
import java.net.InetAddress
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

/**
 * 拓展工具集（25 个）：
 * web_search / browser_render / image_info / image_convert / pipeline_run /
 * bg_list / bg_kill / calendar_list / calendar_add / clipboard_write / notify_post /
 * alarm_set / share_content / calendar_open / sandbox_pkg_install / python_run / node_run /
 * apk_build / native_build / jar_build / vibrate / open_url / screenshot_take / clipboard_get / wifi_state
 * 部分工具需要系统运行时权限（如日历/通知）或无障碍服务（无障碍截屏）
 */
object ExtraTools {

    internal val ALLOWED_IMAGE_FORMATS = setOf("png", "jpg", "jpeg", "webp")
    private const val MAX_BROWSER_SHOT_W = 1440
    private const val MAX_BROWSER_SHOT_H = 2800
    private const val BROWSER_USER_AGENT =
        "Mozilla/5.0 (Linux; Android 15; Pixel 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

    private val PKG_TOKEN_REGEX = Regex("^[A-Za-z0-9][A-Za-z0-9.+_-]*$")
    private val SAFE_FILENAME_REGEX = Regex("^[A-Za-z0-9._-]+$")
    private val JAVA_MAIN_CLASS_REGEX = Regex("^[A-Za-z_\$][A-Za-z0-9_\$.]*$")

    /** 已注册的后台子进程表（pid -> Process） */
    private val bgProcesses = ConcurrentHashMap<Long, Process>()

    internal fun registerBgProcess(pid: Long, process: Process) {
        if (pid > 0L) bgProcesses[pid] = process
    }

    internal fun unregisterBgProcess(pid: Long) {
        bgProcesses.remove(pid)
    }

    internal fun activeBgProcessCount(): Int = bgProcesses.size

    private fun ctx(): Context = BuiltinTools.appContext()

    private fun obj(block: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit): JsonObject =
        kotlinx.serialization.json.buildJsonObject(block)

    private fun req(vararg names: String) = kotlinx.serialization.json.buildJsonArray {
        names.forEach { add(JsonPrimitive(it)) }
    }

    private fun resolveW(path: String): String = BuiltinTools.resolvePath(path, BuiltinTools.workspaceRoot())

    /** 校验图片读取路径：禁止相对路径越出工作区，禁止访问应用私有 dataDir（含 shared_prefs/databases/cache/files） */
    internal fun resolveSafeImageSource(
        rawPath: String,
        wsRoot: File,
        appDataDir: File?,
    ): Result<File> = BuiltinTools.validateAccessPath(rawPath, wsRoot, appDataDir, allowEmptyAsWorkspace = false)

    /** 严格校验 URL 仅允许 http:// 或 https://，拒绝 file:// / content:// / javascript: / data: 等危险协议 */
    internal fun validateHttpUrl(rawUrl: String?): Result<String> {
        val trimmed = rawUrl?.trim() ?: return Result.failure(IllegalArgumentException("缺少 url"))
        if (trimmed.isEmpty()) return Result.failure(IllegalArgumentException("url 不能为空"))
        val lower = trimmed.lowercase()
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
            return Result.failure(IllegalArgumentException("仅允许 http:// 或 https:// 链接，已拒绝不安全协议"))
        }
        val parsed = trimmed.toHttpUrlOrNull()
            ?: return Result.failure(IllegalArgumentException("无效的 HTTP(S) URL: $trimmed"))
        if (parsed.scheme !in setOf("http", "https") || parsed.host.isBlank()) {
            return Result.failure(IllegalArgumentException("无效的 HTTP(S) URL"))
        }
        return Result.success(parsed.toString())
    }

    private val IPV4_OR_NUMERIC_HOST_REGEX = Regex("^(?:\\d{1,3}(?:\\.\\d{1,3}){1,3}|0x[0-9a-f]+|\\d+)$", RegexOption.IGNORE_CASE)

    private fun isBlockedIpv4Octets(b0: Int, b1: Int, b2: Int): Boolean =
        b0 == 0 ||
            b0 == 10 ||
            (b0 == 100 && b1 in 64..127) ||
            b0 == 127 ||
            (b0 == 169 && b1 == 254) ||
            (b0 == 172 && b1 in 16..31) ||
            (b0 == 192 && b1 == 168) ||
            (b0 == 192 && b1 == 0 && (b2 == 0 || b2 == 2)) ||
            (b0 == 198 && (b1 == 18 || b1 == 19)) ||
            b0 >= 224

    internal fun isBlockedPrivateAddress(addr: InetAddress): Boolean {
        if (addr.isAnyLocalAddress ||
            addr.isLoopbackAddress ||
            addr.isLinkLocalAddress ||
            addr.isSiteLocalAddress ||
            addr.isMulticastAddress
        ) {
            return true
        }
        val bytes = addr.address
        return when (bytes.size) {
            4 -> isBlockedIpv4Octets(bytes[0].toInt() and 0xFF, bytes[1].toInt() and 0xFF, bytes[2].toInt() and 0xFF)
            16 -> {
                val b0 = bytes[0].toInt() and 0xFF
                val b1 = bytes[1].toInt() and 0xFF
                if ((b0 and 0xFE) == 0xFC || (b0 == 0xFE && (b1 and 0xC0) == 0x80)) return true
                val prefixZero = (0..9).all { bytes[it].toInt() == 0 }
                val mapped = prefixZero && (bytes[10].toInt() and 0xFF) == 0xFF && (bytes[11].toInt() and 0xFF) == 0xFF
                val compat = prefixZero && bytes[10].toInt() == 0 && bytes[11].toInt() == 0
                if (mapped || compat) {
                    isBlockedIpv4Octets(bytes[12].toInt() and 0xFF, bytes[13].toInt() and 0xFF, bytes[14].toInt() and 0xFF)
                } else {
                    false
                }
            }
            else -> false
        }
    }

    internal fun isBenchmarkFakeIpAddress(addr: InetAddress): Boolean {
        val bytes = addr.address
        return when (bytes.size) {
            4 -> {
                val b0 = bytes[0].toInt() and 0xFF
                val b1 = bytes[1].toInt() and 0xFF
                b0 == 198 && (b1 == 18 || b1 == 19)
            }
            16 -> {
                val prefixZero = (0..9).all { bytes[it].toInt() == 0 }
                val mapped = prefixZero && (bytes[10].toInt() and 0xFF) == 0xFF && (bytes[11].toInt() and 0xFF) == 0xFF
                if (mapped) {
                    val b0 = bytes[12].toInt() and 0xFF
                    val b1 = bytes[13].toInt() and 0xFF
                    b0 == 198 && (b1 == 18 || b1 == 19)
                } else {
                    false
                }
            }
            else -> false
        }
    }

    internal fun isValidPublicDomainName(rawHost: String): Boolean {
        val host = rawHost.trim().trim('[', ']').trimEnd('.').lowercase()
        if (host.isEmpty() || !host.contains('.')) return false
        if (host == "localhost" || host.endsWith(".localhost") ||
            host.endsWith(".local") || host.endsWith(".internal") || host.endsWith(".arpa")
        ) {
            return false
        }
        if (host.contains(':') || IPV4_OR_NUMERIC_HOST_REGEX.matches(host)) return false
        return true
    }

    /** 校验 DNS 解析地址：对合法公网域名放行 Clash/Mihomo/Surge TUN Fake-IP（198.18.0.0/15），继续拦截真实私网/回环/元数据 IP */
    internal fun isBlockedResolvedAddressForHost(hostname: String, addr: InetAddress): Boolean {
        if (isValidPublicDomainName(hostname) && isBenchmarkFakeIpAddress(addr)) {
            return false
        }
        return isBlockedPrivateAddress(addr)
    }

    internal fun isBlockedPrivateHost(rawHost: String): Boolean {
        val host = rawHost.trim().trim('[', ']').trimEnd('.').lowercase()
        if (host.isEmpty()) return true
        if (host == "localhost" || host.endsWith(".localhost") ||
            host.endsWith(".local") || host.endsWith(".internal") || host.endsWith(".arpa")
        ) {
            return true
        }
        if (host.contains(':') || IPV4_OR_NUMERIC_HOST_REGEX.matches(host)) {
            val addr = runCatching { InetAddress.getByName(host) }.getOrNull() ?: return true
            return isBlockedPrivateAddress(addr)
        }
        return false
    }

    /** 严格校验公网 HTTP(S) URL：拒绝回环/内网/链路本地/元数据地址，防 WebView SSRF */
    internal fun validatePublicHttpUrl(rawUrl: String?): Result<String> {
        val valid = validateHttpUrl(rawUrl).getOrElse { return Result.failure(it) }
        val parsed = valid.toHttpUrlOrNull()
            ?: return Result.failure(IllegalArgumentException("无效的 HTTP(S) URL"))
        if (isBlockedPrivateHost(parsed.host)) {
            return Result.failure(IllegalArgumentException("禁止访问本机、局域网或内网保留地址: ${parsed.host}"))
        }
        return Result.success(valid)
    }

    /**
     * 校验 WebView 子资源/重定向目标 URL 是否应当拦截（防 DNS 重绑定 SSRF）：
     * - 先做 `validatePublicHttpUrl` 协议与字面量私网主机校验；
     * - 未配置全局代理时，对 host 解析出的地址执行 `isBlockedResolvedAddressForHost` 校验，并按 host 缓存判定结果。
     * 返回 `true` 表示应当拦截（HTTP 403），`false` 表示允许放行。
     */
    internal fun shouldBlockBrowserSubresource(
        rawUrl: String?,
        globalProxyUrl: String,
        dnsDecisionCache: ConcurrentHashMap<String, Boolean>,
        dnsResolver: (String) -> Array<InetAddress> = { host -> InetAddress.getAllByName(host) },
    ): Boolean {
        val validUrl = validatePublicHttpUrl(rawUrl).getOrElse { return true }
        if (globalProxyUrl.isNotBlank()) return false
        val host = validUrl.toHttpUrlOrNull()?.host?.trim()?.lowercase().orEmpty()
        if (host.isEmpty()) return true
        dnsDecisionCache[host]?.let { return it }
        val resolved = runCatching {
            dnsResolver(host).any { addr -> isBlockedResolvedAddressForHost(host, addr) }
        }
        resolved.onSuccess { blocked ->
            dnsDecisionCache[host] = blocked
        }
        return resolved.getOrDefault(false)
    }

    /** 校验构建工具辅助路径（keystore / kernel_dir）：禁止控制字符、应用私有目录及 /proc / /sys */
    internal fun validateBuildAuxPath(
        rawPath: String?,
        wsRoot: File,
        appDataDir: File?,
        paramName: String,
    ): Result<File> {
        val trimmed = rawPath?.trim().orEmpty()
        if (trimmed.isEmpty()) return Result.failure(IllegalArgumentException("缺少 $paramName"))
        if (trimmed.contains('\n') || trimmed.contains('\r') || trimmed.contains('\u0000')) {
            return Result.failure(IllegalArgumentException("$paramName 包含非法控制字符"))
        }
        return BuiltinTools.validateAccessPath(trimmed, wsRoot, appDataDir, allowEmptyAsWorkspace = false)
    }

    /** 解析日历 begin_rfc：依次支持带时区偏移的 RFC 3339 (OffsetDateTime)、UTC Instant、以及本地 LocalDateTime */
    internal fun parseCalendarRfcToEpochMs(raw: String?): Long? {
        val s = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return runCatching { java.time.OffsetDateTime.parse(s).toInstant().toEpochMilli() }.getOrNull()
            ?: runCatching { java.time.Instant.parse(s).toEpochMilli() }.getOrNull()
            ?: runCatching {
                java.time.LocalDateTime.parse(s)
                    .atZone(java.time.ZoneId.systemDefault())
                    .toInstant()
                    .toEpochMilli()
            }.getOrNull()
    }

    /** 校验工作区相对子目录（禁止 .. / 换行 / 控制字符 / 绝对路径） */
    internal fun validateWorkspaceRelDir(rawDir: String?): Result<String> {
        val trimmed = rawDir?.trim() ?: return Result.failure(IllegalArgumentException("缺少目录参数"))
        if (trimmed.isEmpty() || trimmed.startsWith("/") || trimmed.contains('\u0000') ||
            trimmed.contains('\n') || trimmed.contains('\r')
        ) {
            return Result.failure(IllegalArgumentException("目录须为工作区内相对路径"))
        }
        val clean = trimmed.replace('\\', '/').trim('/')
        if (clean.isEmpty()) return Result.failure(IllegalArgumentException("目录不能为空"))
        val segs = clean.split('/')
        if (segs.any { it.isEmpty() || it == "." || it == ".." }) {
            return Result.failure(IllegalArgumentException("目录包含非法路径段: $rawDir"))
        }
        return Result.success(clean)
    }

    /** 校验简单输出文件名（不含路径分隔符、.. 或 shell 元字符） */
    internal fun validateSafeFileName(raw: String?, defaultName: String): Result<String> {
        val v = raw?.trim()?.ifEmpty { null } ?: defaultName
        if (v == "." || v == ".." || v.contains("..") || !SAFE_FILENAME_REGEX.matches(v)) {
            return Result.failure(IllegalArgumentException("无效输出文件名: $v"))
        }
        return Result.success(v)
    }

    /** 校验并拆分待安装软件包名列表（防止参数注入与 shell 注入） */
    internal fun validatePackageTokens(raw: String?): Result<List<String>> {
        val tokens = raw?.trim()?.split(Regex("\\s+"))?.filter { it.isNotEmpty() }.orEmpty()
        if (tokens.isEmpty()) return Result.failure(IllegalArgumentException("缺少 packages"))
        for (tok in tokens) {
            if (!PKG_TOKEN_REGEX.matches(tok)) {
                return Result.failure(IllegalArgumentException("非法包名: $tok"))
            }
        }
        return Result.success(tokens)
    }

    /** 严格校验图片输出格式 */
    internal fun validateImageFormat(rawFormat: String?): Result<String> {
        val fmt = rawFormat?.trim()?.lowercase()?.ifEmpty { null } ?: "webp"
        if (fmt !in ALLOWED_IMAGE_FORMATS) {
            return Result.failure(IllegalArgumentException("不支持的图片格式: $fmt（仅支持 png / jpg / jpeg / webp）"))
        }
        return Result.success(fmt)
    }

    /** 计算 BitmapFactory.Options.inSampleSize（2 的幂次，保证解码后宽高均 <= reqMaxDim，防高像素图 OOM） */
    internal fun calculateInSampleSize(srcWidth: Int, srcHeight: Int, reqMaxDim: Int): Int {
        if (srcWidth <= 0 || srcHeight <= 0 || reqMaxDim <= 0) return 1
        var sample = 1
        var w = srcWidth
        var h = srcHeight
        while (w > reqMaxDim || h > reqMaxDim) {
            w /= 2
            h /= 2
            sample *= 2
        }
        return sample
    }

    /** 安全读取 64 位 Long 参数（避免 32 位 Int 溢出时间戳） */
    internal fun parseLongArg(args: String, key: String): Long? {
        val obj = JsonArg.parse(args) as? JsonObject ?: return null
        val prim = obj[key] as? JsonPrimitive ?: return null
        return prim.content.trim().toLongOrNull()
    }

    private fun unescapeHtml(s: String): String = s
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&#x27;", "'")
        .replace("&nbsp;", " ")
        .replace(Regex("\\s+"), " ")
        .trim()

    private suspend fun readGlobalProxyUrl(): String = try {
        MaLingApp.instance.settingsRepo.settings.first().globalProxyUrl
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        ""
    }

    internal fun parseDuckDuckGoHtml(html: String): String {
        val anchorRegex = Regex("<a\\b([^>]*\\bclass=\"[^\"]*result__a[^\"]*\"[^>]*)>(.*?)</a>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        val hrefRegex = Regex("\\bhref=\"([^\"]+)\"", RegexOption.IGNORE_CASE)
        val snippetRegex = Regex("<(?:a|div|span)\\b[^>]*\\bclass=\"[^\"]*result__snippet[^\"]*\"[^>]*>(.*?)</(?:a|div|span)>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        val snippets = snippetRegex.findAll(html).map { unescapeHtml(it.groupValues[1].replace(Regex("<[^>]+>"), "")) }.toList()
        return anchorRegex.findAll(html).take(8).mapIndexedNotNull { i, m ->
            val attrs = m.groupValues[1]
            val rawHref = hrefRegex.find(attrs)?.groupValues?.get(1) ?: return@mapIndexedNotNull null
            val cleanHref = if (rawHref.contains("uddg=")) {
                val encoded = rawHref.substringAfter("uddg=").substringBefore("&")
                runCatching { URLDecoder.decode(encoded, "UTF-8") }.getOrDefault(rawHref)
            } else {
                unescapeHtml(rawHref)
            }
            val title = unescapeHtml(m.groupValues[2].replace(Regex("<[^>]+>"), ""))
            val snippet = snippets.getOrNull(i)?.takeIf { it.isNotBlank() }
            buildString {
                append("【").append(i + 1).append("】").append(title)
                append("\n  ").append(cleanHref)
                if (snippet != null) append("\n  ").append(snippet.take(220))
            }
        }.joinToString("\n")
    }

    // ============ 1. Web 搜索（DuckDuckGo HTML 免 key，走 OkHttp + 全局代理 + 浏览器 UA） ============
    val webSearch = ToolDef(
        name = "web_search",
        description = "联网搜索。参数 query(必填)。返回标题/URL/摘要（DuckDuckGo）。回答时事、新知识、版本号等需要联网信息时的首选工具",
        parameters = obj {
            put("type", "object")
            put("properties", obj { put("query", obj { put("type", "string") }) })
            put("required", req("query"))
        },
    ) { args ->
        val q = JsonArg.string(args, "query")?.trim()?.takeIf { it.isNotEmpty() }
            ?: return@ToolDef "ERROR: 缺少 query"
        try {
            val enc = URLEncoder.encode(q, "UTF-8")
            val proxyUrl = readGlobalProxyUrl()
            val client = ProxySupport.applyProxy(
                LlmClient.newBuilder()
                    .connectTimeout(15, TimeUnit.SECONDS)
                    .readTimeout(20, TimeUnit.SECONDS)
                    .callTimeout(25, TimeUnit.SECONDS),
                proxyUrl,
            ).build()
            val req = Request.Builder()
                .url("https://html.duckduckgo.com/html/?q=$enc")
                .header("User-Agent", BROWSER_USER_AGENT)
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
                .get()
                .build()
            val html = withContext(Dispatchers.IO) {
                client.newCall(req).await().use { resp ->
                    if (!resp.isSuccessful) error("HTTP ${resp.code}")
                    PluginExecutor.readBoundedBody(resp.body, maxBytes = 400_000).first
                }
            }
            val results = parseDuckDuckGoHtml(html)
            results.ifBlank { "（无结果，换关键词试试）" }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            "ERROR: ${e.message}"
        }
    }

    // ============ APK 构建（内置沙盒工具链：aapt2+javac+d8+apksigner） ============
    private val apkBuild: ToolDef = ToolDef(
        name = "apk_build",
        risk = ToolDef.Risk.MEDIUM,
        description = "在工作区内构建 Android APK（内置 Termux/Linux 沙盒工具链，缺件自动安装）。参数 project_dir(必填，含 AndroidManifest.xml 与 java/res)，产出签名 output.apk",
        parameters = obj {
            put("type", "object")
            put("properties", obj {
                put("project_dir", obj { put("type", "string"); put("description", "工程目录（工作区相对路径）") })
                put("keystore", obj { put("type", "string"); put("description", "可选签名密钥库，默认自动生成 debug 签名") })
            })
            put("required", req("project_dir"))
        },
    ) { args ->
        val cleanDir = validateWorkspaceRelDir(JsonArg.string(args, "project_dir"))
            .getOrElse { return@ToolDef "ERROR: ${it.message}" }
        val ksRaw = JsonArg.string(args, "keystore")?.trim().orEmpty()
        val validatedKs = if (ksRaw.isNotBlank()) {
            validateBuildAuxPath(ksRaw, BuiltinTools.workspaceRoot(), BuiltinTools.appPrivateDataDir(), "keystore")
                .getOrElse { return@ToolDef "ERROR: ${it.message}" }
        } else {
            null
        }
        val quotedDir = ShellAccess.shellQuote(cleanDir)
        val cmd = buildString {
            append("cd \"\$HOME/workspace\" && cd ").append(quotedDir).append(" && ")
            append("(command -v aapt2 >/dev/null 2>&1 || pkg install -y aapt openjdk-17 d8-android-tools apksigner >/dev/null 2>&1 || true) && ")
            append("mkdir -p build build/classes build/dexout && ")
            append("(test ! -d res || aapt2 compile --dir res -o build/res.zip 2>/dev/null) && ")
            append("(aapt2 link -o build/base.apk --manifest AndroidManifest.xml build/res.zip 2>/dev/null || aapt2 link -o build/base.apk --manifest AndroidManifest.xml) && ")
            append("(find java -name '*.java' > build/sources.txt 2>/dev/null || find . -name '*.java' > build/sources.txt) && ")
            append("(javac -classpath build/base.apk -d build/classes @build/sources.txt > build/javac.log 2>&1 || { head -30 build/javac.log; exit 1; }) && ")
            append("(cd build/classes && find . -name '*.class' -exec d8 --output ../dexout {} +) && ")
            append("(cp build/dexout/*.dex build/ 2>/dev/null || true) && ")
            append("(cd build && (zip -j base.apk classes*.dex dexout/*.dex -q 2>/dev/null || zip -j base.apk *.dex -q)) && ")
            if (validatedKs != null) {
                append("apksigner sign --ks ").append(ShellAccess.shellQuote(validatedKs.path))
                    .append(" --out output.apk build/base.apk && echo APK_SIGNED && ")
            } else {
                append("(test -f build/debug.ks || keytool -genkeypair -keystore build/debug.ks -storepass debugpass -keypass debugpass -alias debug -dname CN=MaLingAgent -keyalg RSA -validity 10000 2>/dev/null) && ")
                append("apksigner sign --ks build/debug.ks --ks-pass pass:debugpass --key-pass pass:debugpass --out output.apk build/base.apk && echo APK_SIGNED && ")
            }
            append("ls -la output.apk")
        }
        ShellAccess.execSandbox(cmd).take(2500)
    }

    // ============ native 构建（Termux clang：.so/.ko） ============
    private val nativeBuild: ToolDef = ToolDef(
        name = "native_build",
        risk = ToolDef.Risk.MEDIUM,
        description = "用 Termux clang 编译 native 产物。参数 src_dir(必填)、out(默认 out)、type(so|ko|o，默认 so)、kernel_dir(编 .ko 必填：内核源码树路径)。.so 直接可编；.ko 需提供匹配设备内核的源码树（无则返回说明）。",
        parameters = obj {
            put("type", "object")
            put("properties", obj {
                put("src_dir", obj { put("type", "string") })
                put("out", obj { put("type", "string") })
                put("type", obj { put("type", "string") })
                put("kernel_dir", obj { put("type", "string") })
            })
            put("required", req("src_dir"))
        },
    ) { args ->
        val cleanDir = validateWorkspaceRelDir(JsonArg.string(args, "src_dir"))
            .getOrElse { return@ToolDef "ERROR: ${it.message}" }
        val out = validateSafeFileName(JsonArg.string(args, "out"), "out")
            .getOrElse { return@ToolDef "ERROR: ${it.message}" }
        val type = JsonArg.string(args, "type")?.trim()?.lowercase()?.ifEmpty { null } ?: "so"
        if (type !in setOf("so", "ko", "o")) return@ToolDef "ERROR: type 须为 so / ko / o"
        val kdirRaw = JsonArg.string(args, "kernel_dir")?.trim().orEmpty()
        val quotedDir = ShellAccess.shellQuote(cleanDir)
        val cmd = when (type) {
            "ko" -> {
                if (kdirRaw.isBlank()) return@ToolDef "ERROR: 编 .ko 需要 kernel_dir（设备内核源码树）。"
                val validKdir = validateBuildAuxPath(
                    kdirRaw,
                    BuiltinTools.workspaceRoot(),
                    BuiltinTools.appPrivateDataDir(),
                    "kernel_dir",
                ).getOrElse { return@ToolDef "ERROR: ${it.message}" }
                val inc1 = ShellAccess.shellQuote("${validKdir.path}/include")
                val inc2 = ShellAccess.shellQuote("${validKdir.path}/arch/arm64/include")
                val outO = ShellAccess.shellQuote("../$out.o")
                val outKo = ShellAccess.shellQuote("../$out.ko")
                "cd \"\$HOME/workspace\" && cd $quotedDir && clang -target aarch64-linux-android -I$inc1 -I$inc2 -DKERNEL -c *.c -o $outO && ld -r -o $outKo $outO && echo KO_OK"
            }
            "o" -> {
                val outO = ShellAccess.shellQuote("../$out.o")
                "cd \"\$HOME/workspace\" && cd $quotedDir && clang -target aarch64-linux-android21 -fPIC -c *.c -o $outO && echo O_OK"
            }
            else -> {
                val outSo = ShellAccess.shellQuote("../$out.so")
                "cd \"\$HOME/workspace\" && cd $quotedDir && clang -target aarch64-linux-android21 -shared -fPIC *.c -o $outSo && echo SO_OK"
            }
        }
        ShellAccess.execSandbox(cmd).take(2000)
    }

    // ============ JVM 跨平台构建（javac+jar） ============
    private val jarBuild: ToolDef = ToolDef(
        name = "jar_build",
        risk = ToolDef.Risk.MEDIUM,
        description = "跨平台 JVM 构建：javac 编译 + jar 打包（产物可在任意 JVM 运行）。参数 src_dir(必填)、out(默认 app.jar)、main(主类全名，可选)。",
        parameters = obj {
            put("type", "object")
            put("properties", obj {
                put("src_dir", obj { put("type", "string") })
                put("out", obj { put("type", "string") })
                put("main", obj { put("type", "string") })
            })
            put("required", req("src_dir"))
        },
    ) { args ->
        val cleanDir = validateWorkspaceRelDir(JsonArg.string(args, "src_dir"))
            .getOrElse { return@ToolDef "ERROR: ${it.message}" }
        val out = validateSafeFileName(JsonArg.string(args, "out"), "app.jar")
            .getOrElse { return@ToolDef "ERROR: ${it.message}" }
        val main = JsonArg.string(args, "main")?.trim().orEmpty()
        if (main.isNotBlank() && !JAVA_MAIN_CLASS_REGEX.matches(main)) {
            return@ToolDef "ERROR: 无效的主类名: $main"
        }
        val quotedDir = ShellAccess.shellQuote(cleanDir)
        val quotedOutName = ShellAccess.shellQuote(out)
        val outTarget = "\"\$HOME/workspace/\"$quotedOutName"
        val fixed = if (main.isBlank()) {
            "cd \"\$HOME/workspace\" && cd $quotedDir && mkdir -p classes && find . -name '*.java' > srcs.txt && javac -d classes @srcs.txt && jar cf $outTarget -C classes . && ls -la $outTarget && echo JAR_OK"
        } else {
            val quotedMain = ShellAccess.shellQuote(main)
            "cd \"\$HOME/workspace\" && cd $quotedDir && mkdir -p classes && find . -name '*.java' > srcs.txt && javac -d classes @srcs.txt && jar cfe $outTarget $quotedMain -C classes . && ls -la $outTarget && echo JAR_OK"
        }
        ShellAccess.execSandbox(fixed).take(2000)
    }

    // ============ 2. 浏览器渲染（WebView 离屏执行 JS 取文本，严格公网校验、防子资源 SSRF 与生命周期清理） ============
    val browserRender = ToolDef(
        name = "browser_render",
        description = "无头浏览器渲染公网网页（执行 JS 后提取正文文本，可截图）。参数 url(必填，仅支持公网 http/https)、timeout_sec(默认12)、screenshot(可选，true 时保存页面截图到工作区并返回路径)。",
        parameters = obj {
            put("type", "object")
            put("properties", obj {
                put("url", obj { put("type", "string") })
                put("timeout_sec", obj { put("type", "integer") })
                put("screenshot", obj { put("type", "boolean") })
            })
            put("required", req("url"))
        },
        risk = ToolDef.Risk.MEDIUM,
    ) { args ->
        val safeUrl = validatePublicHttpUrl(JsonArg.string(args, "url"))
            .getOrElse { return@ToolDef "ERROR: ${it.message}" }
        val timeoutMs = (JsonArg.int(args, "timeout_sec") ?: 12).coerceIn(2, 60) * 1000L
        val wantShot = JsonArg.bool(args, "screenshot") == true

        // 预检 DNS 解析结果，防止域名重绑定到回环或内网地址（配置全局代理时跳过本地 DNS 预检）；同一渲染周期按 host 缓存
        val globalProxy = runCatching { MaLingApp.instance.settingsRepo.settings.first().globalProxyUrl }.getOrDefault("")
        val dnsDecisionCache = ConcurrentHashMap<String, Boolean>()
        if (globalProxy.isBlank()) {
            val dnsBlocked = withContext(Dispatchers.IO) {
                shouldBlockBrowserSubresource(safeUrl, globalProxy, dnsDecisionCache)
            }
            if (dnsBlocked) {
                return@ToolDef "ERROR: 目标域名解析到了本机或内网保留地址，已拒绝渲染"
            }
        }

        var webViewRef: WebView? = null
        var pendingShotBitmap: Bitmap? = null
        try {
            val rendered = withTimeoutOrNull(timeoutMs) {
                withContext(Dispatchers.Main) {
                    suspendCancellableCoroutine<Triple<String, String, Bitmap?>> { cont ->
                        val settled = AtomicBoolean(false)
                        fun finish(title: String, body: String, shotBmp: Bitmap?) {
                            if (settled.compareAndSet(false, true)) {
                                if (cont.isActive) {
                                    pendingShotBitmap = shotBmp
                                    cont.resume(Triple(title, body, shotBmp))
                                } else {
                                    runCatching { shotBmp?.recycle() }
                                }
                            } else {
                                runCatching { shotBmp?.recycle() }
                            }
                        }
                        try {
                            val wv = WebView(ctx())
                            webViewRef = wv
                            wv.settings.apply {
                                javaScriptEnabled = true
                                domStorageEnabled = true
                                cacheMode = WebSettings.LOAD_NO_CACHE
                                userAgentString = BROWSER_USER_AGENT
                                allowFileAccess = false
                                allowContentAccess = false
                                @Suppress("DEPRECATION")
                                allowFileAccessFromFileURLs = false
                                @Suppress("DEPRECATION")
                                allowUniversalAccessFromFileURLs = false
                            }
                            runCatching { CookieManager.getInstance().setAcceptThirdPartyCookies(wv, false) }
                            // 加载前预布局离屏视口，避免无头 WebView 渲染出 0px / 1px 空白截图
                            val initW = 1080.coerceAtMost(MAX_BROWSER_SHOT_W)
                            val initH = 1920.coerceAtMost(MAX_BROWSER_SHOT_H)
                            wv.measure(
                                View.MeasureSpec.makeMeasureSpec(initW, View.MeasureSpec.EXACTLY),
                                View.MeasureSpec.makeMeasureSpec(initH, View.MeasureSpec.EXACTLY),
                            )
                            wv.layout(0, 0, initW, initH)

                            wv.webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                                    val target = request?.url?.toString()
                                    return validatePublicHttpUrl(target).isFailure
                                }

                                @Suppress("DEPRECATION")
                                override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                                    return validatePublicHttpUrl(url).isFailure
                                }

                                override fun shouldInterceptRequest(
                                    view: WebView?,
                                    request: WebResourceRequest?,
                                ): WebResourceResponse? {
                                    val reqUrl = request?.url?.toString() ?: return null
                                    if (shouldBlockBrowserSubresource(reqUrl, globalProxy, dnsDecisionCache)) {
                                        return WebResourceResponse(
                                            "text/plain",
                                            "utf-8",
                                            403,
                                            "Forbidden",
                                            emptyMap(),
                                            ByteArrayInputStream(ByteArray(0)),
                                        )
                                    }
                                    return null
                                }

                                override fun onReceivedError(
                                    view: WebView?,
                                    request: WebResourceRequest?,
                                    error: WebResourceError?,
                                ) {
                                    if (request?.isForMainFrame == true) {
                                        val code = error?.errorCode ?: -1
                                        val desc = error?.description?.toString().orEmpty().ifBlank { "网络错误" }
                                        finish("", "ERROR: 页面加载失败（$code: $desc）", null)
                                    }
                                }

                                @Suppress("DEPRECATION")
                                override fun onReceivedError(
                                    view: WebView?,
                                    errorCode: Int,
                                    description: String?,
                                    failingUrl: String?,
                                ) {
                                    finish("", "ERROR: 页面加载失败（$errorCode: ${description ?: "网络错误"}）", null)
                                }

                                override fun onReceivedSslError(
                                    view: WebView?,
                                    handler: SslErrorHandler?,
                                    error: SslError?,
                                ) {
                                    handler?.cancel()
                                    finish("", "ERROR: SSL 证书校验失败，已中止加载", null)
                                }

                                override fun onPageFinished(view: WebView?, loadedUrl: String?) {
                                    if (settled.get() || view == null) return
                                    view.evaluateJavascript(
                                        "(function(){return JSON.stringify({t:document.title||'',b:(document.body&&document.body.innerText||'').substring(0,20000)})})()",
                                    ) { raw ->
                                        var pageTitle = loadedUrl ?: ""
                                        var pageText = ""
                                        runCatching {
                                            val decoded = raw?.let { JsonArg.parse(it) }
                                            val innerJson = (decoded as? JsonPrimitive)?.content
                                            val obj = innerJson?.let { JsonArg.parse(it) as? JsonObject }
                                            if (obj != null) {
                                                pageTitle = (obj["t"] as? JsonPrimitive)?.content ?: pageTitle
                                                pageText = (obj["b"] as? JsonPrimitive)?.content ?: ""
                                            } else {
                                                pageText = raw?.trim('"')?.replace("\\n", "\n") ?: ""
                                            }
                                        }
                                        var capturedBmp: Bitmap? = null
                                        if (wantShot) {
                                            runCatching {
                                                val targetW = 1080.coerceAtMost(MAX_BROWSER_SHOT_W)
                                                view.measure(
                                                    View.MeasureSpec.makeMeasureSpec(targetW, View.MeasureSpec.EXACTLY),
                                                    View.MeasureSpec.makeMeasureSpec(MAX_BROWSER_SHOT_H, View.MeasureSpec.AT_MOST),
                                                )
                                                val w = view.measuredWidth.coerceIn(1, MAX_BROWSER_SHOT_W)
                                                val h = view.measuredHeight.coerceIn(1, MAX_BROWSER_SHOT_H)
                                                view.layout(0, 0, w, h)
                                                val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                                                try {
                                                    view.draw(Canvas(b))
                                                    capturedBmp = b
                                                } catch (e: Throwable) {
                                                    runCatching { b.recycle() }
                                                    throw e
                                                }
                                            }
                                        }
                                        finish(pageTitle, pageText, capturedBmp)
                                    }
                                }
                            }
                            cont.invokeOnCancellation {
                                settled.set(true)
                            }
                            wv.loadUrl(safeUrl)
                        } catch (e: Exception) {
                            finish("", "ERROR: ${e.message}", null)
                        }
                    }
                }
            }
            if (rendered == null) {
                "ERROR: 页面加载超时（${timeoutMs / 1000}s）"
            } else {
                val (title, text, shotBmp) = rendered
                val shotPath = if (shotBmp != null) {
                    try {
                        withContext(Dispatchers.IO) {
                            val f = File(BuiltinTools.workspaceRoot(), "shot_${System.currentTimeMillis()}.png")
                            f.parentFile?.mkdirs()
                            f.outputStream().use { shotBmp.compress(Bitmap.CompressFormat.PNG, 90, it) }
                            f.absolutePath
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        ""
                    }
                } else ""
                val base = text.ifBlank { "ERROR: 页面无文本内容" }.let { if (it.startsWith("ERROR:")) it else "[$title]\n$it" }
                if (shotPath.isNotBlank()) "$base\n[截图已保存: $shotPath]" else base
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            "ERROR: ${e.message}"
        } finally {
            val bmpToRecycle = pendingShotBitmap
            pendingShotBitmap = null
            runCatching { bmpToRecycle?.recycle() }
            withContext(NonCancellable + Dispatchers.Main) {
                runCatching {
                    webViewRef?.stopLoading()
                    webViewRef?.webViewClient = WebViewClient()
                    webViewRef?.loadUrl("about:blank")
                    webViewRef?.destroy()
                }
                webViewRef = null
            }
        }
    }

    // ============ 3. 图像信息 ============
    val imageInfo = ToolDef(
        name = "image_info",
        description = "读取图片信息（尺寸/格式/大小）。参数 path(必填，工作区或沙箱外绝对路径)",
        parameters = obj {
            put("type", "object")
            put("properties", obj { put("path", obj { put("type", "string") }) })
            put("required", req("path"))
        },
    ) { args ->
        val p = JsonArg.string(args, "path") ?: return@ToolDef "ERROR: 缺少 path"
        val f = resolveSafeImageSource(p, BuiltinTools.workspaceRoot(), BuiltinTools.appPrivateDataDir())
            .getOrElse { return@ToolDef "ERROR: ${it.message}" }
        if (!f.isFile) return@ToolDef "ERROR: 文件不存在 $p"
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.absolutePath, opts)
        "文件: ${f.name}\n尺寸: ${opts.outWidth}x${opts.outHeight}\n格式: ${opts.outMimeType ?: "?"}\n大小: ${f.length() / 1024} KB\n路径: ${f.absolutePath}"
    }

    // ============ 4. 图像转换（缩放/压缩/webp/png/jpg，带 inSampleSize 防 OOM 与严格格式校验） ============
    val imageConvert = ToolDef(
        name = "image_convert",
        description = "图像处理：缩放/压缩/转格式。参数 path(必填)、max_width(可选)、quality(可选1-100)、format(可选 webp/png/jpg/jpeg，默认 webp)。输出到工作区 converted/",
        parameters = obj {
            put("type", "object")
            put("properties", obj {
                put("path", obj { put("type", "string") })
                put("max_width", obj { put("type", "integer") })
                put("quality", obj { put("type", "integer") })
                put("format", obj { put("type", "string") })
            })
            put("required", req("path"))
        },
    ) { args ->
        val p = JsonArg.string(args, "path") ?: return@ToolDef "ERROR: 缺少 path"
        val src = resolveSafeImageSource(p, BuiltinTools.workspaceRoot(), BuiltinTools.appPrivateDataDir())
            .getOrElse { return@ToolDef "ERROR: ${it.message}" }
        if (!src.isFile) return@ToolDef "ERROR: 文件不存在 $p"
        val maxW = (JsonArg.int(args, "max_width") ?: 0).coerceIn(0, 4096)
        val quality = (JsonArg.int(args, "quality") ?: 85).coerceIn(1, 100)
        val fmt = validateImageFormat(JsonArg.string(args, "format"))
            .getOrElse { return@ToolDef "ERROR: ${it.message}" }
        runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(src.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) error("无法解析图片尺寸或文件损坏")
            val decodeCap = if (maxW > 0) maxW else 2048
            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight, decodeCap)
            }
            var bmp: Bitmap? = null
            var scaled: Bitmap? = null
            try {
                val decoded = BitmapFactory.decodeFile(src.absolutePath, decodeOpts) ?: error("解码失败")
                bmp = decoded
                val finalBmp = if (maxW > 0 && decoded.width > maxW) {
                    val targetH = ((maxW.toLong() * decoded.height.toLong()) / decoded.width.toLong()).toInt().coerceAtLeast(1)
                    Bitmap.createScaledBitmap(decoded, maxW, targetH, true)
                } else {
                    decoded
                }
                scaled = finalBmp
                val outDir = File(BuiltinTools.workspaceRoot(), "converted").apply { mkdirs() }
                val safeStem = src.nameWithoutExtension
                    .replace(Regex("[^\\w\\u4e00-\\u9fa5.-]"), "_")
                    .ifBlank { "img_${System.currentTimeMillis()}" }
                val outFile = File(outDir, "$safeStem.$fmt").canonicalFile
                if (!BuiltinTools.isPathInside(outFile, outDir)) error("输出路径越界")
                val compressFmt = when (fmt) {
                    "png" -> Bitmap.CompressFormat.PNG
                    "jpeg", "jpg" -> Bitmap.CompressFormat.JPEG
                    else -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        Bitmap.CompressFormat.WEBP_LOSSY
                    } else {
                        @Suppress("DEPRECATION")
                        Bitmap.CompressFormat.WEBP
                    }
                }
                outFile.outputStream().use { finalBmp.compress(compressFmt, quality, it) }
                "OK: ${outFile.absolutePath}（${finalBmp.width}x${finalBmp.height}，${outFile.length() / 1024} KB）"
            } finally {
                val s = scaled
                val b = bmp
                if (s != null && s !== b) runCatching { s.recycle() }
                if (b != null) runCatching { b.recycle() }
            }
        }.getOrElse { "ERROR: ${it.message}" }
    }

    // ============ 5. 管道命令（内置 Linux 沙盒，支持 | 管道链与严格超时取消） ============
    val pipelineRun = ToolDef(
        name = "pipeline_run",
        description = "在内置 Linux 沙盒（PRoot Ubuntu → 内嵌 Termux → 本地沙盒 自动选路）运行管道链式命令（如 ls -la | grep .kt | wc -l）。参数 command(必填)、timeout_sec(默认30)",
        parameters = obj {
            put("type", "object")
            put("properties", obj {
                put("command", obj { put("type", "string") })
                put("timeout_sec", obj { put("type", "integer") })
            })
            put("required", req("command"))
        },
        risk = ToolDef.Risk.MEDIUM,
    ) { args ->
        val cmd = JsonArg.string(args, "command") ?: return@ToolDef "ERROR: 缺少 command"
        val timeoutSec = (JsonArg.int(args, "timeout_sec") ?: 30).coerceIn(1, 600)
        val out = withTimeoutOrNull(timeoutSec * 1000L) {
            ShellAccess.linuxExec(cmd, timeoutSec = timeoutSec.toLong())
        } ?: return@ToolDef "ERROR: 管道命令超时（${timeoutSec}s，已终止）"
        out.take(30000)
    }

    // ============ 6. 后台进程列表（同 uid） ============
    val bgList = ToolDef(
        name = "bg_list",
        description = "列出本应用后台子进程（pid/名称/命令），无参数",
        parameters = obj { put("type", "object"); put("properties", obj { }) },
    ) {
        runCatching {
            val procEntries = File("/proc").listFiles()?.filter { it.name.toIntOrNull() != null }
                ?.mapNotNull { pidDir ->
                    val comm = runCatching { File(pidDir, "comm").readText().trim() }.getOrNull()
                    val cmd = runCatching { File(pidDir, "cmdline").readText().replace('\u0000', ' ').trim() }.getOrNull()
                    if (comm != null) "${pidDir.name} $comm ${cmd?.take(80) ?: ""}" else null
                }.orEmpty()
            val trackedEntries = bgProcesses.entries
                .filter { it.value.isAlive }
                .map { "${it.key} [tracked] alive" }
            (procEntries + trackedEntries).distinct().joinToString("\n").ifBlank { "(空)" }
        }.getOrElse { "ERROR: ${it.message}" }.take(10000)
    }

    // ============ 7. 后台进程终止 ============
    val bgKill = ToolDef(
        name = "bg_kill",
        description = "终止本应用的后台进程。参数 pid(必填)。先 bg_list 查看",
        parameters = obj {
            put("type", "object")
            put("properties", obj { put("pid", obj { put("type", "integer") }) })
            put("required", req("pid"))
        },
        risk = ToolDef.Risk.MEDIUM,
    ) { args ->
        val pid = JsonArg.int(args, "pid") ?: return@ToolDef "ERROR: 缺少 pid"
        if (pid <= 0) return@ToolDef "ERROR: 无效的 pid: $pid"
        val myPid = runCatching { android.os.Process.myPid() }.getOrDefault(-1)
        if (myPid > 0 && pid == myPid) {
            return@ToolDef "ERROR: 禁止终止应用主进程 (pid=$pid)"
        }
        val tracked = bgProcesses.remove(pid.toLong())
        if (tracked != null) {
            return@ToolDef runCatching {
                tracked.destroyForcibly()
                runCatching { tracked.waitFor(2, TimeUnit.SECONDS) }
                "OK: 已终止后台进程 $pid"
            }.getOrElse { "ERROR: 终止进程 $pid 失败: ${it.message}" }
        }
        try {
            runInterruptible(Dispatchers.IO) {
                val p = ProcessBuilder("kill", "-9", pid.toString()).redirectErrorStream(true).start()
                try {
                    val out = p.inputStream.bufferedReader().use { it.readText().trim() }
                    val finished = p.waitFor(5, TimeUnit.SECONDS)
                    if (!finished) {
                        p.destroyForcibly()
                        return@runInterruptible "ERROR: kill $pid 超时"
                    }
                    val code = p.exitValue()
                    if (code == 0) "OK: 已终止进程 $pid"
                    else "ERROR: kill $pid 失败（exit=$code${if (out.isNotBlank()) ": $out" else ""}）"
                } finally {
                    if (p.isAlive) p.destroyForcibly()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            "ERROR: ${e.message}（toybox 通道用 pipeline_run kill）"
        }
    }

    // ============ 8. 日历事件读取 ============
    val calendarList = ToolDef(
        name = "calendar_list",
        description = "读取系统日历最近/未来日程。参数 days(可选默认14)。需要日历读取权限",
        parameters = obj {
            put("type", "object")
            put("properties", obj { put("days", obj { put("type", "integer") }) })
        },
    ) { args ->
        val days = (JsonArg.int(args, "days") ?: 14).coerceIn(1, 365)
        runCatching {
            val start = System.currentTimeMillis()
            val end = start + days * 86400_000L
            val uri = CalendarContract.Instances.CONTENT_URI.buildUpon()
                .appendPath(start.toString()).appendPath(end.toString()).build()
            val out = StringBuilder()
            ctx().contentResolver.query(
                uri,
                arrayOf(
                    CalendarContract.Instances.TITLE,
                    CalendarContract.Instances.DESCRIPTION,
                    CalendarContract.Instances.BEGIN,
                    CalendarContract.Instances.CALENDAR_DISPLAY_NAME,
                ),
                null,
                null,
                "${CalendarContract.Instances.BEGIN} ASC",
            )?.use { c ->
                val fmt = java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.US)
                while (c.moveToNext() && out.length < 15000) {
                    out.append("[${fmt.format(java.util.Date(c.getLong(2)))}] ")
                        .append(c.getString(0) ?: "(无标题)")
                        .append("（${c.getString(3) ?: "?"}）")
                        .append(c.getString(1)?.let { "\n  $it" } ?: "").append("\n")
                }
            }
            out.toString().ifBlank { "（该时段无日程）" }
        }.getOrElse { "ERROR: ${it.message}（需日历权限：设置→应用→权限）" }
    }

    // ============ 9. 日历事件创建（begin_ms / end_ms 按 64 位 Long 解析） ============
    val calendarAdd = ToolDef(
        name = "calendar_add",
        description = "添加日历日程。参数 title(必填)、begin_ms(毫秒时间戳)或 begin_rfc(ISO时间)、end_ms(可选结束毫秒时间戳)、duration_min(默认60)、description(可选)。需要日历写入权限",
        parameters = obj {
            put("type", "object")
            put("properties", obj {
                put("title", obj { put("type", "string") })
                put("begin_ms", obj { put("type", "integer") })
                put("end_ms", obj { put("type", "integer") })
                put("begin_rfc", obj { put("type", "string"); put("description", "如 2026-10-22T09:00") })
                put("duration_min", obj { put("type", "integer") })
                put("description", obj { put("type", "string") })
            })
            put("required", req("title"))
        },
        risk = ToolDef.Risk.MEDIUM,
    ) { args ->
        val title = JsonArg.string(args, "title") ?: return@ToolDef "ERROR: 缺少 title"
        val begin = parseLongArg(args, "begin_ms")
            ?: parseCalendarRfcToEpochMs(JsonArg.string(args, "begin_rfc"))
            ?: return@ToolDef "ERROR: 缺少 begin_ms 或 begin_rfc"
        val dur = (JsonArg.int(args, "duration_min") ?: 60).coerceAtLeast(1)
        val end = parseLongArg(args, "end_ms")?.takeIf { it > begin } ?: (begin + dur * 60_000L)
        runCatching {
            val cal = ctx().contentResolver.query(
                CalendarContract.Calendars.CONTENT_URI,
                arrayOf(CalendarContract.Calendars._ID),
                null,
                null,
                null,
            )?.use { if (it.moveToFirst()) it.getLong(0) else null }
                ?: error("无可用日历账户（先在系统日历 app 登录账户）")
            val cv = ContentValues().apply {
                put(CalendarContract.Events.CALENDAR_ID, cal)
                put(CalendarContract.Events.TITLE, title)
                put(CalendarContract.Events.DESCRIPTION, JsonArg.string(args, "description") ?: "${cn.adgry.maling.util.AppConfig.APP_NAME} AI")
                put(CalendarContract.Events.DTSTART, begin)
                put(CalendarContract.Events.DTEND, end)
                put(CalendarContract.Events.EVENT_TIMEZONE, java.util.TimeZone.getDefault().id)
            }
            ctx().contentResolver.insert(CalendarContract.Events.CONTENT_URI, cv)
            "OK: 日程已添加「$title」"
        }.getOrElse { "ERROR: ${it.message}（需日历写入权限）" }
    }

    // ============ 10. 剪贴板写入（切主线程执行） ============
    val clipboardWrite = ToolDef(
        name = "clipboard_write",
        description = "写剪贴板。参数 text(必填)。给用户准备可直接粘贴的内容时用",
        parameters = obj {
            put("type", "object")
            put("properties", obj { put("text", obj { put("type", "string") }) })
            put("required", req("text"))
        },
    ) { args ->
        val text = JsonArg.string(args, "text") ?: return@ToolDef "ERROR: 缺少 text"
        try {
            withContext(Dispatchers.Main) {
                val cm = ctx().getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText(cn.adgry.maling.util.AppConfig.APP_NAME, text))
            }
            "OK: 已复制 ${text.length} 字符"
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            "ERROR: ${e.message}"
        }
    }

    // ============ 11. 发通知（统一走 Notify，准确反馈权限拒绝） ============
    val notifyPost = ToolDef(
        name = "notify_post",
        description = "发送系统通知。参数 title(必填)、text(可选)。任务完成提醒",
        parameters = obj {
            put("type", "object")
            put("properties", obj {
                put("title", obj { put("type", "string") })
                put("text", obj { put("type", "string") })
            })
            put("required", req("title"))
        },
    ) { args ->
        val title = JsonArg.string(args, "title") ?: return@ToolDef "ERROR: 缺少 title"
        val text = JsonArg.string(args, "text") ?: ""
        val ok = cn.adgry.maling.util.Notify.post(ctx(), title, text)
        if (ok) "OK: 通知已发送" else "ERROR: 通知权限未授予或系统已禁用通知（Android 13+ 请开启通知权限）"
    }

    // ============ 设备便捷工具 ============
    val alarmSet = ToolDef(
        name = "alarm_set",
        description = "设置系统闹钟（跳系统闹钟预填）。参数 hour(0-23 必填) minute(0-59 必填) label(可选)",
        parameters = obj {
            put("type", "object")
            put("properties", obj {
                put("hour", obj { put("type", "integer") })
                put("minute", obj { put("type", "integer") })
                put("label", obj { put("type", "string") })
            })
            put("required", req("hour", "minute"))
        },
    ) { args ->
        val hour = JsonArg.int(args, "hour") ?: return@ToolDef "ERROR: 缺少 hour"
        val minute = JsonArg.int(args, "minute") ?: return@ToolDef "ERROR: 缺少 minute"
        val label = JsonArg.string(args, "label") ?: cn.adgry.maling.util.AppConfig.APP_NAME
        runCatching {
            val i = Intent(android.provider.AlarmClock.ACTION_SET_ALARM).apply {
                putExtra(android.provider.AlarmClock.EXTRA_HOUR, hour.coerceIn(0, 23))
                putExtra(android.provider.AlarmClock.EXTRA_MINUTES, minute.coerceIn(0, 59))
                putExtra(android.provider.AlarmClock.EXTRA_MESSAGE, label)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            ctx().startActivity(i)
            "OK: 闹钟 $hour:$minute $label 已预填，请在系统界面保存"
        }.getOrElse { "ERROR: ${it.message}（需系统闹钟应用）" }
    }

    val shareContent = ToolDef(
        name = "share_content",
        description = "系统分享文本（弹分享面板）。参数 text(必填) title(可选)",
        parameters = obj {
            put("type", "object")
            put("properties", obj {
                put("text", obj { put("type", "string") })
                put("title", obj { put("type", "string") })
            })
            put("required", req("text"))
        },
    ) { args ->
        val text = JsonArg.string(args, "text") ?: return@ToolDef "ERROR: 缺少 text"
        runCatching {
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, text)
            }
            val chooser = Intent.createChooser(send, JsonArg.string(args, "title") ?: "分享").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            ctx().startActivity(chooser)
            "OK: 分享面板已弹出"
        }.getOrElse { "ERROR: ${it.message}" }
    }

    val calendarOpen = ToolDef(
        name = "calendar_open",
        description = "打开系统日历应用",
        parameters = obj {
            put("type", "object")
            put("properties", obj { put("date", obj { put("type", "string") }) })
        },
    ) { _ ->
        runCatching {
            val i = Intent(Intent.ACTION_VIEW).apply {
                data = Uri.parse("content://com.android.calendar/time/")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            ctx().startActivity(i)
            "OK: 日历已打开"
        }.getOrElse { "ERROR: ${it.message}" }
    }

    // ============ 沙盒扩展工具（自动装包，严格校验包名 token） ============
    val sandboxPkgInstall = ToolDef(
        name = "sandbox_pkg_install",
        description = "在内置 Linux 沙盒（优先 PRoot Ubuntu，不可用时自动回退内嵌 Termux）联网安装软件包（apt / pkg），如 python、nodejs、git、ffmpeg、zip 等。装完即可在 linux_exec / shell_exec 中使用，首次约 1-2 分钟",
        parameters = obj {
            put("type", "object")
            put("properties", obj {
                put("packages", obj { put("type", "string"); put("description", "空格分隔包名，如 \"python nodejs git\"") })
            })
            put("required", req("packages"))
        },
        risk = ToolDef.Risk.MEDIUM,
    ) { args ->
        val tokens = validatePackageTokens(JsonArg.string(args, "packages"))
            .getOrElse { return@ToolDef "ERROR: ${it.message}" }
        val quotedPkgs = tokens.joinToString(" ") { ShellAccess.shellQuote(it) }
        ShellAccess.execSandbox(
            "(command -v apt-get >/dev/null 2>&1 && (DEBIAN_FRONTEND=noninteractive apt-get update 2>&1 | tail -1; DEBIAN_FRONTEND=noninteractive apt-get install -y -- $quotedPkgs) || pkg install -y $quotedPkgs) 2>&1 | tail -20",
            timeoutSec = 600,
        ).take(8000)
    }

    /** 沙盒软件后台安装状态（进程级）：bin → 是否安装中 */
    private val sandboxInstalling = ConcurrentHashMap<String, Boolean>()

    private fun sandboxInstall(bin: String, installCmd: String): String? {
        if (sandboxInstalling.putIfAbsent(bin, true) != null) {
            return "$bin 正在后台安装（首次约 1-3 分钟）。请稍后重新运行刚才的工具（不要重复触发安装），期间可以先做其他事"
        }
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val c = ctx()
                var r = try {
                    val prootUsable = cn.adgry.maling.shell.PRootUbuntu.ensure(c) &&
                        cn.adgry.maling.shell.PRootUbuntu.status(c).first
                    if (prootUsable) cn.adgry.maling.shell.PRootUbuntu.exec(c, installCmd, 600)
                    else cn.adgry.maling.shell.TermuxRuntime.exec(c, installCmd, 600)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    "ERROR: 安装协程异常"
                }
                cn.adgry.maling.util.DebugLog.i("SandboxInstall", "$bin => ${r.take(300)}")
                val aptBlocked = r.contains("ERROR") || r.contains("Unable to determine") || r.contains("seccomp")
                if (aptBlocked && bin == "python3" && !StaticToolchain.isPythonReady(c)) {
                    cn.adgry.maling.util.DebugLog.i("SandboxInstall", "apt blocked, falling back to static python")
                    val ok = StaticToolchain.ensurePython(c) { }
                    r = if (ok) "OK(static python3)" else "ERROR: 静态 Python 安装失败（网络或存储）"
                    cn.adgry.maling.util.DebugLog.i("SandboxInstall", "$bin static => ${r.take(200)}")
                }
            } finally {
                sandboxInstalling.remove(bin)
            }
        }
        return "$bin 首次安装已转后台（约 1-3 分钟，官方源）。请稍等 1-3 分钟后重新运行刚才的工具；若多次仍提示未安装，向用户说明并请其检查网络后重试"
    }

    val pythonRun = ToolDef(
        name = "python_run",
        description = "在内置 Linux 沙盒（或静态 Python 运行时）运行 Python 脚本（首次自动后台安装）。适合数据处理、文本解析与算法计算",
        parameters = obj {
            put("type", "object")
            put("properties", obj {
                put("code", obj { put("type", "string") })
                put("stdin", obj { put("type", "string") })
            })
            put("required", req("code"))
        },
        risk = ToolDef.Risk.MEDIUM,
    ) { args ->
        val code = JsonArg.string(args, "code") ?: return@ToolDef "ERROR: 缺少 code"
        val stdin = JsonArg.string(args, "stdin")
        val script = File.createTempFile("maling_py_", ".py", ctx().cacheDir)
        try {
            script.writeText(code)
            val staticPy = StaticToolchain.pythonBin(ctx())
            val runner = if (staticPy.isFile) staticPy.absolutePath else "python3"
            if (!staticPy.isFile) {
                val hasPy = ShellAccess.execSandbox("command -v python3")
                if (!hasPy.contains("python3")) {
                    val state = sandboxInstall(
                        "python3",
                        "DEBIAN_FRONTEND=noninteractive apt-get update 2>&1 | tail -1 && DEBIAN_FRONTEND=noninteractive apt-get install -y python3 2>&1 | tail -2 || pkg install -y python 2>&1 | tail -2",
                    )
                    if (state != null) return@ToolDef state
                }
            }
            val cmd = "${ShellAccess.shellQuote(runner)} ${ShellAccess.shellQuote(script.absolutePath)} 2>&1"
            ShellAccess.execSandbox(cmd, stdin = stdin).take(20000)
        } finally {
            runCatching { script.delete() }
        }
    }

    val nodeRun = ToolDef(
        name = "node_run",
        description = "在内置 Linux 沙盒运行 Node.js 脚本（首次自动后台安装）。适合 JSON 处理与工具脚本",
        parameters = obj {
            put("type", "object")
            put("properties", obj {
                put("code", obj { put("type", "string") })
            })
            put("required", req("code"))
        },
        risk = ToolDef.Risk.MEDIUM,
    ) { args ->
        val code = JsonArg.string(args, "code") ?: return@ToolDef "ERROR: 缺少 code"
        val script = File.createTempFile("maling_js_", ".js", ctx().cacheDir)
        try {
            script.writeText(code)
            val hasNode = ShellAccess.execSandbox("command -v node")
            if (!hasNode.contains("node")) {
                val state = sandboxInstall(
                    "nodejs",
                    "DEBIAN_FRONTEND=noninteractive apt-get update 2>&1 | tail -1 && DEBIAN_FRONTEND=noninteractive apt-get install -y nodejs 2>&1 | tail -2 || pkg install -y nodejs 2>&1 | tail -2",
                )
                if (state != null) return@ToolDef state
            }
            ShellAccess.execSandbox("node ${ShellAccess.shellQuote(script.absolutePath)} 2>&1").take(20000)
        } finally {
            runCatching { script.delete() }
        }
    }

    // ============ 设备控制工具 ============
    val deviceInfo = ToolDef(
        name = "device_info",
        description = "读取设备信息（型号/系统/API/屏幕/内存/电量/存储）",
        parameters = obj {
            put("type", "object")
            put("properties", obj { put("detail", obj { put("type", "string") }) })
        },
    ) { _ ->
        val am = ctx().getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        val mi = android.app.ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)
        val bat = ctx().registerReceiver(null, android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = bat?.getIntExtra("level", -1) ?: -1
        val scale = bat?.getIntExtra("scale", 100) ?: 100
        val dm = ctx().resources.displayMetrics
        buildString {
            appendLine("型号: ${Build.MODEL}（${Build.BRAND}）")
            appendLine("系统: Android ${Build.VERSION.RELEASE}（API ${Build.VERSION.SDK_INT}）")
            appendLine("屏幕: ${dm.widthPixels}x${dm.heightPixels} @${dm.densityDpi}dpi")
            appendLine("内存: 总 ${mi.totalMem / 1048576}MB / 可用 ${mi.availMem / 1048576}MB")
            appendLine("电量: ${if (level >= 0) "${level * 100 / scale}%" else "未知"}")
            append("存储: 可用 ${android.os.Environment.getDataDirectory().usableSpace / 1048576}MB")
        }
    }

    val vibrate = ToolDef(
        name = "vibrate",
        description = "振动设备（ms 毫秒）",
        parameters = obj {
            put("type", "object")
            put("properties", obj { put("ms", obj { put("type", "integer") }) })
        },
    ) { args ->
        val ms = JsonArg.int(args, "ms") ?: 300
        runCatching {
            val v = ctx().getSystemService(Context.VIBRATOR_SERVICE) as android.os.Vibrator
            if (Build.VERSION.SDK_INT >= 26) {
                v.vibrate(android.os.VibrationEffect.createOneShot(ms.coerceIn(50, 5000).toLong(), android.os.VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                v.vibrate(ms.coerceIn(50, 5000).toLong())
            }
            "OK: 已振动 ${ms}ms"
        }.getOrElse { "ERROR: ${it.message}" }
    }

    val openUrl = ToolDef(
        name = "open_url",
        description = "用系统浏览器打开链接（仅支持 http/https）",
        parameters = obj {
            put("type", "object")
            put("properties", obj { put("url", obj { put("type", "string") }) })
        },
    ) { args ->
        val safeUrl = validateHttpUrl(JsonArg.string(args, "url"))
            .getOrElse { return@ToolDef "ERROR: ${it.message}" }
        runCatching {
            ctx().startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(safeUrl)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            "OK: 已打开 $safeUrl"
        }.getOrElse { "ERROR: ${it.message}" }
    }

    // ============ 设备感知与屏幕截图 ============
    val screenshotTake = ToolDef(
        name = "screenshot_take",
        description = "截取当前屏幕并保存到工作区（通过无障碍服务，免提权，需要 Android 11+）",
        parameters = obj {
            put("type", "object")
            put("properties", obj {
                put("name", obj { put("type", "string"); put("description", "可选文件名（不含扩展名），默认按时间戳生成") })
            })
        },
        risk = ToolDef.Risk.MEDIUM,
    ) { args ->
        val fallbackName = "shot_${System.currentTimeMillis()}"
        val rawName = JsonArg.string(args, "name")
            ?.trim()
            ?.removeSuffix(".png")
            ?.ifBlank { null }
            ?: fallbackName
        val safeName = rawName.replace(Regex("[^\\w\\u4e00-\\u9fa5.-]"), "_").ifBlank { fallbackName }
        val wsRoot = BuiltinTools.workspaceRoot()
        val out = File(wsRoot, "$safeName.png")
        MlAccessibilityService.captureScreenshot(out).fold(
            onSuccess = { saved ->
                val sdcard = android.os.Environment.getExternalStorageDirectory()
                if (BuiltinTools.isPathInside(saved, sdcard)) {
                    android.media.MediaScannerConnection.scanFile(ctx(), arrayOf(saved.absolutePath), null, null)
                }
                val rel = runCatching { saved.canonicalFile.relativeTo(wsRoot.canonicalFile).path }.getOrDefault(saved.name)
                val sizeLabel = if (saved.length() >= 1024) "${saved.length() / 1024} KB" else "${saved.length()} B"
                "OK: 截屏已保存至工作区 $rel（$sizeLabel）"
            },
            onFailure = { e ->
                "ERROR: ${e.message ?: "无障碍截屏失败，请在「设置 → 工具与权限 → 无障碍服务」开启后重试"}"
            },
        )
    }

    // ============ 剪贴板读取（切主线程执行） ============
    val clipboardGet = ToolDef(
        name = "clipboard_get",
        description = "读取系统剪贴板文本（Android 10+ 前台可用）",
        parameters = obj {
            put("type", "object")
            put("properties", obj { put("dummy", obj { put("type", "string") }) })
        },
    ) { _ ->
        try {
            val t = withContext(Dispatchers.Main) {
                val cm = ctx().getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.primaryClip?.getItemAt(0)?.text?.toString() ?: ""
            }
            if (t.isBlank()) "剪贴板为空" else t.take(5000)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            "ERROR: ${e.message}"
        }
    }

    val wifiState = ToolDef(
        name = "wifi_state",
        description = "读取 WiFi 连接状态（SSID/信号/IP）",
        parameters = obj {
            put("type", "object")
            put("properties", obj { put("dummy", obj { put("type", "string") }) })
        },
    ) { _ ->
        runCatching {
            val wm = ctx().applicationContext.getSystemService(Context.WIFI_SERVICE) as android.net.wifi.WifiManager
            @Suppress("DEPRECATION")
            val info = wm.connectionInfo
            val ssid = info.ssid.removePrefix("\"").removeSuffix("\"")
            buildString {
                append("WiFi: ")
                append(if (ssid.isBlank() || ssid == "<unknown ssid>") "未连接或读取受限" else ssid)
                append(" / 信号 ")
                @Suppress("DEPRECATION")
                append(android.net.wifi.WifiManager.calculateSignalLevel(info.rssi, 100))
                append("/100 / IP ")
                @Suppress("DEPRECATION")
                append(if (info.ipAddress != 0) android.text.format.Formatter.formatIpAddress(info.ipAddress) else "无")
            }
        }.getOrElse { "ERROR: ${it.message}" }
    }

    val all = listOf(
        webSearch, browserRender, imageInfo, imageConvert,
        pipelineRun, bgList, bgKill, calendarList, calendarAdd,
        clipboardWrite, notifyPost, alarmSet, shareContent, calendarOpen,
        sandboxPkgInstall, pythonRun, nodeRun, apkBuild, nativeBuild, jarBuild, vibrate, openUrl,
        screenshotTake, clipboardGet, wifiState,
    )
}
