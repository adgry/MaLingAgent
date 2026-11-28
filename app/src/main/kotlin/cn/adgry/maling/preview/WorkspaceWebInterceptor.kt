package cn.adgry.maling.preview

import java.io.File
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/**
 * HTML 本地预览虚拟域（`https://workspace.maling.local/`）与离线 Office 预览的 WebView 请求沙箱拦截器。
 *
 * 严格约束本地文件访问只能落在 `workspaceRoot.canonicalFile` 边界之内，防止相对路径遍历、编码绕过、
 * 符号链接逃逸及 `file://` / `content://` 等危险 scheme 访问。
 */
object WorkspaceWebInterceptor {

    const val VIRTUAL_HOST = "workspace.maling.local"
    const val VIRTUAL_ORIGIN = "https://workspace.maling.local"

    sealed interface InterceptDecision {
        data class ServeFile(val file: File, val mimeType: String) : InterceptDecision
        data object Forbidden : InterceptDecision
        data object NotFound : InterceptDecision
        data object PassThrough : InterceptDecision
    }

    private val SCHEME_REGEX = Regex("^([A-Za-z][A-Za-z0-9+.-]*):(.*)$", RegexOption.DOT_MATCHES_ALL)
    private val UTF8_NAME: String = StandardCharsets.UTF_8.name()

    /**
     * 为工作区内的真实文件生成虚拟预览 URL；若文件不存在、为目录或越界（含符号链接逃逸）则返回 `null`。
     */
    fun buildVirtualUrl(workspaceRoot: File, targetFile: File): String? {
        val rootCanon = canonicalOrNull(workspaceRoot) ?: return null
        if (!rootCanon.isDirectory) return null
        val targetCanon = canonicalOrNull(targetFile) ?: return null
        if (!targetCanon.isFile) return null

        val rootPrefix = dirPrefix(rootCanon)
        if (!targetCanon.path.startsWith(rootPrefix)) return null

        val relativePath = runCatching { targetCanon.relativeTo(rootCanon).invariantSeparatorsPath }.getOrNull()
            ?: return null
        if (relativePath.isEmpty()) return null

        val segments = relativePath.split('/')
        if (segments.any { it.isEmpty() || it == "." || it == ".." }) return null

        val encodedPath = segments.joinToString("/") { segment ->
            URLEncoder.encode(segment, UTF8_NAME).replace("+", "%20")
        }
        return "$VIRTUAL_ORIGIN/$encodedPath"
    }

    /**
     * 判定 HTML 预览 WebView 请求的拦截策略：
     * - `https://workspace.maling.local/...`：严格解码校验后映射到 `workspaceRoot` 内真实文件；
     * - `http://workspace.maling.local/...`、危险 scheme、路径穿越、编码绕过与符号链接逃逸：返回 [InterceptDecision.Forbidden]；
     * - 外部 `http(s)://` 请求默认阻断（[allowExternalNetwork] = `false`，防本地工作区文件被外带泄漏），仅在用户显式开启联网模式时放行；
     * - `about:`、`data:`、安全 `blob:`（离线模式仅放行 `workspace.maling.local` / `null/` origin）：返回 [InterceptDecision.PassThrough]。
     */
    fun decideForHtmlPreview(
        requestUrl: String,
        workspaceRoot: File,
        allowExternalNetwork: Boolean = false,
    ): InterceptDecision {
        if (requestUrl.contains('\u0000')) return InterceptDecision.Forbidden
        val trimmed = requestUrl.trim()
        if (trimmed.isEmpty()) return InterceptDecision.Forbidden

        val schemeMatch = SCHEME_REGEX.matchEntire(trimmed) ?: return InterceptDecision.Forbidden
        val scheme = schemeMatch.groupValues[1].lowercase()
        val rest = schemeMatch.groupValues[2]

        return when (scheme) {
            "about" -> if (hasControlChars(rest)) InterceptDecision.Forbidden else InterceptDecision.PassThrough
            "data" -> InterceptDecision.PassThrough
            "blob" -> if (hasControlChars(rest)) InterceptDecision.Forbidden else decideBlobScheme(rest, allowExternalNetwork)
            "http", "https" -> if (hasControlChars(rest)) InterceptDecision.Forbidden else decideHttpOrHttps(scheme, rest, workspaceRoot, allowExternalNetwork)
            else -> InterceptDecision.Forbidden
        }
    }

    /**
     * 判定离线 Office（DOCX / XLSX / PPTX）预览 WebView 请求的拦截策略：
     * 仅放行 `about:` 与 `data:`，其余一切网络与本地协议一律返回 [InterceptDecision.Forbidden]。
     */
    fun decideForOfflineOfficePreview(requestUrl: String): InterceptDecision {
        if (requestUrl.contains('\u0000')) return InterceptDecision.Forbidden
        val trimmed = requestUrl.trim()
        if (trimmed.isEmpty()) return InterceptDecision.Forbidden

        val schemeMatch = SCHEME_REGEX.matchEntire(trimmed) ?: return InterceptDecision.Forbidden
        val scheme = schemeMatch.groupValues[1].lowercase()
        return when (scheme) {
            "about" -> if (hasControlChars(schemeMatch.groupValues[2])) InterceptDecision.Forbidden else InterceptDecision.PassThrough
            "data" -> InterceptDecision.PassThrough
            else -> InterceptDecision.Forbidden
        }
    }

    private fun decideBlobScheme(rest: String, allowExternalNetwork: Boolean): InterceptDecision {
        val inner = rest.trimStart()
        return when {
            inner.startsWith("$VIRTUAL_ORIGIN/", ignoreCase = true) ||
                inner.startsWith("null/", ignoreCase = true) -> InterceptDecision.PassThrough
            allowExternalNetwork && (
                inner.startsWith("https://", ignoreCase = true) ||
                    inner.startsWith("http://", ignoreCase = true)
                ) -> InterceptDecision.PassThrough
            else -> InterceptDecision.Forbidden
        }
    }

    private fun decideHttpOrHttps(
        scheme: String,
        rest: String,
        workspaceRoot: File,
        allowExternalNetwork: Boolean,
    ): InterceptDecision {
        if (!rest.startsWith("//")) return InterceptDecision.Forbidden
        val afterSlashes = rest.substring(2)

        val authorityEnd = findAuthorityEnd(afterSlashes)
        val authority = afterSlashes.substring(0, authorityEnd)
        val tail = afterSlashes.substring(authorityEnd)

        if (authority.isEmpty() || authority.contains('\\')) return InterceptDecision.Forbidden

        val hasUserInfo = '@' in authority
        val hostPort = authority.substringAfterLast('@')
        val (host, port) = parseHostAndPort(hostPort) ?: return InterceptDecision.Forbidden
        if (host.isEmpty() || '%' in host) return InterceptDecision.Forbidden

        val hostLower = host.lowercase()
        val hostNormalized = hostLower.trimEnd('.')

        if (hostNormalized == VIRTUAL_HOST) {
            // 仅允许干净的 https://workspace.maling.local（阻断 http 降级、userinfo 伪装、非标准端口与尾点绕过）
            if (scheme != "https" || hasUserInfo || (port != null && port != 443) || hostLower != VIRTUAL_HOST) {
                return InterceptDecision.Forbidden
            }
            return resolveVirtualHostPath(tail, workspaceRoot)
        }

        if (!allowExternalNetwork || isBlockedPrivateOrLocalHost(hostNormalized)) {
            return InterceptDecision.Forbidden
        }
        return InterceptDecision.PassThrough
    }

    /** 阻断回环、链路本地与 RFC1918 内网主机，防止 HTML 预览开启联网后扫描本机/局域网服务。 */
    private fun isBlockedPrivateOrLocalHost(hostNormalized: String): Boolean {
        val bare = hostNormalized.removePrefix("[").removeSuffix("]").trimEnd('.')
        if (bare.isEmpty()) return true
        if (bare == "localhost" || bare.endsWith(".localhost")) return true
        if (bare == "::1" || bare == "0:0:0:0:0:0:0:1" || bare == "::") return true
        if (':' in bare) {
            val mappedV4 = bare.removePrefix("::ffff:")
            if (mappedV4 != bare && isBlockedIpv4Literal(mappedV4)) return true
            if (bare.startsWith("fe80:") || bare.startsWith("fc") || bare.startsWith("fd")) return true
            return false
        }
        return isBlockedIpv4Literal(bare)
    }

    private fun isBlockedIpv4Literal(host: String): Boolean {
        val parts = host.split('.')
        if (parts.size != 4) return false
        val octets = IntArray(4)
        for (i in 0 until 4) {
            val v = parts[i].toIntOrNull() ?: return false
            if (v !in 0..255) return false
            octets[i] = v
        }
        val a = octets[0]
        val b = octets[1]
        return a == 0 ||
            a == 10 ||
            a == 127 ||
            (a == 169 && b == 254) ||
            (a == 172 && b in 16..31) ||
            (a == 192 && b == 168)
    }

    private fun resolveVirtualHostPath(tail: String, workspaceRoot: File): InterceptDecision {
        val rawPath = stripQueryAndFragment(tail)
        if (rawPath.contains('\u0000') || rawPath.contains('\\')) {
            return InterceptDecision.Forbidden
        }

        val resolvedSegments = mutableListOf<String>()
        for (rawSegment in rawPath.split('/')) {
            if (rawSegment.isEmpty() || rawSegment == ".") continue
            if (rawSegment == "..") return InterceptDecision.Forbidden

            val dec1 = decodePathSegment(rawSegment) ?: return InterceptDecision.Forbidden
            if (containsTraversalOrSeparator(dec1)) return InterceptDecision.Forbidden

            // 双重编码绕过检测（如 %252e%252e、%252f）；若文件名本身含字面 % 但不构成危险字符则放行 dec1
            val dec2 = decodePathSegment(dec1)
            if (dec2 != null && containsTraversalOrSeparator(dec2)) {
                return InterceptDecision.Forbidden
            }

            resolvedSegments.add(dec1)
        }

        val rootCanon = canonicalOrNull(workspaceRoot) ?: return InterceptDecision.Forbidden
        if (!rootCanon.isDirectory) return InterceptDecision.NotFound
        if (resolvedSegments.isEmpty()) return InterceptDecision.NotFound

        val candidate = resolvedSegments.fold(rootCanon) { dir, seg -> File(dir, seg) }
        val targetCanon = canonicalOrNull(candidate) ?: return InterceptDecision.Forbidden
        val rootPrefix = dirPrefix(rootCanon)

        if (targetCanon.path == rootCanon.path) return InterceptDecision.NotFound
        if (!targetCanon.path.startsWith(rootPrefix)) return InterceptDecision.Forbidden
        if (!targetCanon.isFile) return InterceptDecision.NotFound

        return InterceptDecision.ServeFile(
            file = targetCanon,
            mimeType = FilePreviewClassifier.mimeTypeFor(targetCanon),
        )
    }

    private fun findAuthorityEnd(input: String): Int {
        for (i in input.indices) {
            when (input[i]) {
                '/', '?', '#', '\\' -> return i
            }
        }
        return input.length
    }

    private fun stripQueryAndFragment(tail: String): String {
        for (i in tail.indices) {
            if (tail[i] == '?' || tail[i] == '#') return tail.substring(0, i)
        }
        return tail
    }

    private fun parseHostAndPort(hostPort: String): Pair<String, Int?>? {
        if (hostPort.isEmpty()) return null
        if (hostPort.startsWith("[")) {
            val closeIdx = hostPort.indexOf(']')
            if (closeIdx <= 1) return null
            val host = hostPort.substring(0, closeIdx + 1)
            val rest = hostPort.substring(closeIdx + 1)
            if (rest.isEmpty()) return host to null
            if (!rest.startsWith(":")) return null
            val port = rest.substring(1).toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
            return host to port
        }

        val firstColon = hostPort.indexOf(':')
        if (firstColon < 0) return hostPort to null
        if (hostPort.indexOf(':', firstColon + 1) >= 0) return null
        val host = hostPort.substring(0, firstColon)
        val port = hostPort.substring(firstColon + 1).toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        return host to port
    }

    /**
     * 按 RFC 3986 路径段规则解码（保留字面 `+`，不按表单规则转为空格）。
     */
    private fun decodePathSegment(segment: String): String? = runCatching {
        URLDecoder.decode(segment.replace("+", "%2B"), UTF8_NAME)
    }.getOrNull()

    private fun containsTraversalOrSeparator(value: String): Boolean {
        if ('\u0000' in value || '/' in value || '\\' in value) return true
        return value == ".."
    }

    private fun hasControlChars(text: String): Boolean = text.any { it.code < 0x20 }

    private fun canonicalOrNull(file: File): File? = runCatching { file.canonicalFile }.getOrNull()

    private fun dirPrefix(dirCanon: File): String =
        if (dirCanon.path.endsWith(File.separator)) dirCanon.path else dirCanon.path + File.separator
}
