package cn.adgry.maling.util

import org.junit.Assert.assertEquals
import org.junit.Test

class AppConfigTest {
    @Test
    fun constantsMatchMaLingSpecification() {
        assertEquals("码灵助手", AppConfig.APP_NAME)
        assertEquals("adgry", AppConfig.GITHUB_OWNER)
        assertEquals("MaLingAgent", AppConfig.GITHUB_REPO)
        assertEquals("https://github.com/adgry/MaLingAgent", AppConfig.REPO_URL)
        assertEquals("https://github.com/adgry/MaLingAgent#readme", AppConfig.DOCS_URL)
        assertEquals("https://github.com/adgry/MaLingAgent/issues", AppConfig.ISSUES_URL)
        assertEquals("https://api.github.com/repos/adgry/MaLingAgent/releases/latest", AppConfig.RELEASE_API_URL)
        assertEquals("https://raw.githubusercontent.com/adgry/MaLingAgent/main/marketplace.json", AppConfig.MARKETPLACE_URL)
        assertEquals("https://raw.githubusercontent.com/adgry/MaLingAgent/main/extensions/index.json", AppConfig.EXTENSIONS_INDEX_URL)
        assertEquals("/sdcard/MaLing", AppConfig.DEFAULT_EXTERNAL_WORKSPACE)
        assertEquals("MaLingAgent", AppConfig.USER_AGENT_PREFIX)
    }
}
