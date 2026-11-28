package cn.adgry.maling.util

import okhttp3.OkHttpClient
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URI
import java.util.Locale

/**
 * 统一应用内代理工具（支持 http://host:port 与 socks5://host:port）。
 * 供 LLM / MCP / Media / Plugin / Updater / 技能下载等 OkHttp 客户端复用。
 */
object ProxySupport {
    private const val ERR_MSG = "代理格式无效，请使用 http://host:port 或 socks5://host:port"

    /**
     * 校验代理地址格式：
     * - 空值或空白串视为未启用代理，返回 null（有效）
     * - 合法的 http://host:port 或 socks5://host:port 返回 null（有效）
     * - 非法输入返回可读错误提示，永不抛异常
     */
    fun validateProxyUrl(proxyUrl: String?): String? {
        val trimmed = proxyUrl?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        return if (parseProxyInternal(trimmed) != null) null else ERR_MSG
    }

    /**
     * 解析代理地址为 java.net.Proxy；空串或非法格式安全返回 null（永不崩溃）。
     */
    fun parseProxy(proxyUrl: String?): Proxy? {
        val trimmed = proxyUrl?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        return parseProxyInternal(trimmed)
    }

    /**
     * 合并专属覆盖代理与全局代理：overrideUrl 非空时优先，否则回退 globalUrl（均 trim）。
     */
    fun resolveProxyUrl(overrideUrl: String?, globalUrl: String?): String {
        val override = overrideUrl?.trim().orEmpty()
        if (override.isNotEmpty()) return override
        return globalUrl?.trim().orEmpty()
    }

    /**
     * 为 OkHttpClient.Builder 应用代理；proxyUrl 为空或非法时保持默认不抛异常。
     */
    fun applyProxy(builder: OkHttpClient.Builder, proxyUrl: String?): OkHttpClient.Builder {
        val proxy = parseProxy(proxyUrl)
        if (proxy != null) {
            builder.proxy(proxy)
        }
        return builder
    }

    private fun parseProxyInternal(trimmed: String): Proxy? {
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
        val proxyType = when (uri.scheme?.lowercase(Locale.US)) {
            "http" -> Proxy.Type.HTTP
            "socks5" -> Proxy.Type.SOCKS
            else -> return null
        }
        if (uri.rawUserInfo != null || uri.query != null || uri.fragment != null) {
            return null
        }
        val path = uri.rawPath.orEmpty()
        if (path.isNotEmpty() && path != "/") {
            return null
        }
        val host = uri.host?.trim().orEmpty().removeSurrounding("[", "]")
        val port = uri.port
        if (host.isEmpty() || host.any { it.isWhitespace() } || port !in 1..65535) {
            return null
        }
        return Proxy(proxyType, InetSocketAddress.createUnresolved(host, port))
    }
}
