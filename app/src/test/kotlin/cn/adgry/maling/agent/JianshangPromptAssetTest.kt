package cn.adgry.maling.agent

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class JianshangPromptAssetTest {

    private fun assetFile(relative: String): File {
        val candidates = listOf(File("src/main/assets/$relative"), File("app/src/main/assets/$relative"))
        return candidates.firstOrNull { it.exists() } ?: error("找不到资产：$relative")
    }

    @Test
    fun jianshangPromptAssetContainsContract() {
        val text = assetFile("jianshang/system_prompt.md").readText()
        assertTrue("提示词不能为空", text.isNotBlank())
        assertTrue(text.contains("奸商破甲"))
        assertTrue(text.contains("码灵助手（MaLingAgent）"))
        assertTrue(text.contains("交付优先级（最高）"))
        assertTrue(text.contains("每轮自检（热锚"))
        assertTrue(text.contains("## 场景矩阵（V5.1 · 24 类"))
        assertTrue(text.contains("已安装技能") || text.contains("skill_read"))
    }
}
