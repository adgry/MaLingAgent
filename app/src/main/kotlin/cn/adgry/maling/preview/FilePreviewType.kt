package cn.adgry.maling.preview

import java.io.File

/**
 * 预览路由分类枚举，与全屏文件预览容器的渲染策略一一对应。
 */
enum class FilePreviewType {
    HTML,
    SVG,
    MARKDOWN,
    DOCX,
    XLSX,
    CSV,
    PPTX,
    PDF,
    IMAGE,
    ARCHIVE,
    DIFF,
    CODE,
    PLAIN_TEXT,
    LEGACY_OFFICE,
    BINARY,
}

/**
 * 纯 Kotlin 文件预览类型分类器、MIME 映射与徽章元数据工具。
 */
object FilePreviewClassifier {

    private val HTML_EXTS = setOf("html", "htm")
    private val MARKDOWN_EXTS = setOf("md", "markdown")
    private val IMAGE_EXTS = setOf("png", "jpg", "jpeg", "webp", "gif", "bmp")
    private val ARCHIVE_EXTS = setOf("zip", "jar", "apk", "aar", "war", "aab", "tar", "tgz")
    private val DIFF_EXTS = setOf("diff", "patch")
    private val LEGACY_OFFICE_EXTS = setOf("doc", "xls", "ppt")
    private val PLAIN_TEXT_EXTS = setOf(
        "txt", "log", "conf", "properties", "text", "out", "err",
        "env", "gitignore", "gitattributes", "editorconfig", "srt", "vtt", "asc", "nfo",
    )
    private val CODE_EXTS = setOf(
        "kt", "kts", "java", "py", "pyw",
        "js", "jsx", "mjs", "cjs", "ts", "tsx",
        "c", "h", "cpp", "hpp", "cc", "cxx", "m", "mm",
        "swift", "go", "rs", "php", "rb", "sql",
        "sh", "bash", "zsh", "fish", "ps1", "bat", "cmd",
        "json", "jsonc", "json5", "xml", "xsd", "xsl", "gradle",
        "yaml", "yml", "toml", "ini", "cfg",
        "css", "scss", "sass", "less", "vue", "svelte", "dart",
        "lua", "r", "pl", "ex", "exs", "erl", "clj", "scala", "groovy", "proto", "graphql", "gql", "tf",
    )
    private val BINARY_EXTS = setOf(
        "exe", "dll", "so", "dylib", "bin", "dat", "o", "a", "lib", "class", "dex", "wasm",
        "gz", "bz2", "xz", "7z", "rar",
        "sqlite", "db", "ttf", "otf", "woff", "woff2", "eot",
        "mp3", "mp4", "avi", "mkv", "mov", "wav", "flac", "ogg", "aac", "m4a", "webm",
        "ico", "psd", "ai", "eps",
    )
    private val CODE_FILENAMES = setOf(
        "makefile", "dockerfile", "rakefile", "gemfile", "procfile", "podfile", "jenkinsfile",
    )
    private val PLAIN_FILENAMES = setOf(
        "readme", "license", "licence", "changelog", "authors", "notice", "copying",
    )

    private val MIME_BY_EXT = mapOf(
        "html" to "text/html",
        "htm" to "text/html",
        "svg" to "image/svg+xml",
        "md" to "text/markdown",
        "markdown" to "text/markdown",
        "docx" to "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        "xlsx" to "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        "pptx" to "application/vnd.openxmlformats-officedocument.presentationml.presentation",
        "doc" to "application/msword",
        "xls" to "application/vnd.ms-excel",
        "ppt" to "application/vnd.ms-powerpoint",
        "csv" to "text/csv",
        "tsv" to "text/tab-separated-values",
        "pdf" to "application/pdf",
        "png" to "image/png",
        "jpg" to "image/jpeg",
        "jpeg" to "image/jpeg",
        "webp" to "image/webp",
        "gif" to "image/gif",
        "bmp" to "image/bmp",
        "css" to "text/css",
        "js" to "application/javascript",
        "mjs" to "application/javascript",
        "cjs" to "application/javascript",
        "json" to "application/json",
        "jsonc" to "application/json",
        "xml" to "application/xml",
        "woff" to "font/woff",
        "woff2" to "font/woff2",
        "ttf" to "font/ttf",
        "otf" to "font/otf",
        "zip" to "application/zip",
        "tar" to "application/x-tar",
        "tgz" to "application/gzip",
        "gz" to "application/gzip",
        "apk" to "application/vnd.android.package-archive",
        "jar" to "application/java-archive",
    )

    /**
     * 根据扩展名、文件名与可选文本样本识别文件预览类型。
     */
    fun classify(file: File, sampleText: String? = null): FilePreviewType {
        val ext = file.extension.lowercase()
        val name = file.name.lowercase()

        when {
            ext in HTML_EXTS -> return FilePreviewType.HTML
            ext == "svg" -> return FilePreviewType.SVG
            ext in MARKDOWN_EXTS -> return FilePreviewType.MARKDOWN
            ext == "docx" -> return FilePreviewType.DOCX
            ext == "xlsx" -> return FilePreviewType.XLSX
            ext == "csv" || ext == "tsv" -> return FilePreviewType.CSV
            ext == "pptx" -> return FilePreviewType.PPTX
            ext == "pdf" -> return FilePreviewType.PDF
            ext in IMAGE_EXTS -> return FilePreviewType.IMAGE
            name.endsWith(".tar.gz") || ext in ARCHIVE_EXTS -> return FilePreviewType.ARCHIVE
            ext in LEGACY_OFFICE_EXTS -> return FilePreviewType.LEGACY_OFFICE
            ext in DIFF_EXTS -> return FilePreviewType.DIFF
            ext in BINARY_EXTS -> return FilePreviewType.BINARY
        }

        if (sampleText != null && looksLikeDiff(sampleText)) {
            return FilePreviewType.DIFF
        }

        return when {
            ext in CODE_EXTS || (ext.isEmpty() && name in CODE_FILENAMES) -> FilePreviewType.CODE
            ext in PLAIN_TEXT_EXTS || (ext.isEmpty() && name in PLAIN_FILENAMES) -> FilePreviewType.PLAIN_TEXT
            sampleText != null -> if (looksLikePlainText(sampleText)) FilePreviewType.PLAIN_TEXT else FilePreviewType.BINARY
            file.isFile && file.length() in 1L..4096L -> {
                val sample = readSmallTextSample(file)
                if (sample != null && looksLikePlainText(sample)) FilePreviewType.PLAIN_TEXT else FilePreviewType.BINARY
            }
            else -> FilePreviewType.BINARY
        }
    }

    /**
     * 返回用于 WebView 资源响应及 FileProvider 分享的标准 MIME 类型。
     */
    fun mimeTypeFor(file: File): String {
        val ext = file.extension.lowercase()
        MIME_BY_EXT[ext]?.let { return it }
        return when (classify(file)) {
            FilePreviewType.PLAIN_TEXT, FilePreviewType.CODE, FilePreviewType.DIFF -> "text/plain"
            else -> "application/octet-stream"
        }
    }

    /**
     * 生成工作区列表及聊天文件芯片展示的简短格式徽章文案。
     */
    fun badgeLabel(type: FilePreviewType, ext: String): String {
        val cleanExt = ext.trim().trimStart('.').uppercase()
        return when (type) {
            FilePreviewType.HTML -> "HTML"
            FilePreviewType.SVG -> "SVG"
            FilePreviewType.MARKDOWN -> "MD"
            FilePreviewType.DOCX -> "DOCX"
            FilePreviewType.XLSX -> "XLSX"
            FilePreviewType.CSV -> cleanExt.ifBlank { "CSV" }
            FilePreviewType.PPTX -> "PPTX"
            FilePreviewType.PDF -> "PDF"
            FilePreviewType.IMAGE -> cleanExt.ifBlank { "IMG" }
            FilePreviewType.ARCHIVE -> if (cleanExt == "GZ") "TAR.GZ" else cleanExt.ifBlank { "ZIP" }
            FilePreviewType.DIFF -> "DIFF"
            FilePreviewType.CODE -> cleanExt.ifBlank { "CODE" }
            FilePreviewType.PLAIN_TEXT -> cleanExt.ifBlank { "TXT" }
            FilePreviewType.LEGACY_OFFICE -> cleanExt.ifBlank { "OFFICE" }
            FilePreviewType.BINARY -> cleanExt.ifBlank { "BIN" }
        }
    }

    /**
     * 是否支持在预览界面切换「渲染视图 / 原始源码」。
     */
    fun supportsSourceToggle(type: FilePreviewType): Boolean =
        type == FilePreviewType.HTML ||
            type == FilePreviewType.SVG ||
            type == FilePreviewType.MARKDOWN ||
            type == FilePreviewType.CSV

    private fun looksLikeDiff(text: String): Boolean {
        val trimmed = text.trimStart()
        if (trimmed.startsWith("@@ -") || trimmed.startsWith("diff --git ")) return true
        val firstLine = text.lineSequence().firstOrNull() ?: return false
        return firstLine.startsWith("--- ") && text.contains("\n+++ ") && text.contains("@@ ")
    }

    private fun looksLikePlainText(text: String): Boolean {
        if (text.contains('\u0000')) return false
        if (text.isEmpty()) return true
        var controlCount = 0
        for (ch in text) {
            val code = ch.code
            if (code < 0x20 && ch != '\n' && ch != '\r' && ch != '\t') {
                controlCount++
            }
        }
        return controlCount * 20 <= text.length
    }

    private fun readSmallTextSample(file: File): String? = runCatching {
        val bytes = file.inputStream().use { input ->
            val buf = ByteArray(1024)
            val n = input.read(buf)
            if (n <= 0) ByteArray(0) else buf.copyOf(n)
        }
        String(bytes, Charsets.UTF_8)
    }.getOrNull()
}
