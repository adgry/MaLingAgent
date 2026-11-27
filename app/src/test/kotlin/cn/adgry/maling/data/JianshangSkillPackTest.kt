package cn.adgry.maling.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipFile

class JianshangSkillPackTest {

    private fun assetDir(): File {
        val candidates = listOf(File("src/main/assets/skills_pack"), File("app/src/main/assets/skills_pack"))
        return candidates.firstOrNull { it.exists() } ?: error("找不到 assets/skills_pack")
    }

    @Test
    fun builtinSkillPacksParseAndVerifySkillIsDisabled() {
        val files = assetDir().listFiles { f -> f.extension == "skill" }?.sortedBy { it.name } ?: emptyList()
        assertTrue("至少应有 6 个破甲技能包", files.size >= 6)
        val names = mutableSetOf<String>()
        files.forEach { file ->
            ZipFile(file).use { zip ->
                val entry = zip.entries().toList().firstOrNull { it.name.equals("SKILL.md", true) }
                assertNotNull("${file.name} 缺少根目录 SKILL.md", entry)
                val text = zip.getInputStream(entry).bufferedReader().readText()
                val parsed = SkillRepo.parseFrontmatter(text)
                assertNotNull("${file.name} frontmatter 解析失败", parsed)
                assertTrue("${file.name} name 为空", !parsed!!.name.isBlank())
                assertTrue("${file.name} description 为空", parsed.description.isNotBlank())
                names += parsed.name
                if (file.name == "jianshang-injection-verify.skill") {
                    assertTrue("注入验证技能必须带 .disabled", zip.getEntry(".disabled") != null)
                }
            }
        }
        assertEquals(
            setOf(
                "jianshang-reverse", "jianshang-license", "jianshang-webrecon",
                "jianshang-gameassist", "jianshang-pentest", "jianshang-injection-verify",
            ),
            names,
        )
    }
}
