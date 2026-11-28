package cn.adgry.maling.util

/** 应用集中配置：品牌名称、仓库地址、市场源与默认路径常量 */
object AppConfig {
    const val APP_NAME = "码灵助手"
    const val GITHUB_OWNER = "adgry"
    const val GITHUB_REPO = "MaLingAgent"
    const val REPO_URL = "https://github.com/adgry/MaLingAgent"
    const val DOCS_URL = "https://github.com/adgry/MaLingAgent#readme"
    const val ISSUES_URL = "https://github.com/adgry/MaLingAgent/issues"
    const val RELEASE_API_URL = "https://api.github.com/repos/adgry/MaLingAgent/releases/latest"
    const val MARKETPLACE_URL = "https://raw.githubusercontent.com/adgry/MaLingAgent/main/marketplace.json"
    const val EXTENSIONS_INDEX_URL = "https://raw.githubusercontent.com/adgry/MaLingAgent/main/extensions/index.json"
    const val DEFAULT_EXTERNAL_WORKSPACE = "/sdcard/MaLing"
    const val USER_AGENT_PREFIX = "MaLingAgent"

    /** GitHub Release 大文件在国内网络常被 release-assets.githubusercontent.com 拦截；并发竞速后优先选用高速镜像前缀。 */
    val UPDATE_MIRROR_PREFIXES = listOf(
        "https://gh-proxy.com/",
        "https://ghfast.top/",
        "https://gh-proxy.org/",
    )
}
