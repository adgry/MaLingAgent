package cn.adgry.maling.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneId

class PromptVariableEngineTest {

    @Test
    fun defaultMacrosUseDeterministicClockAndFallbacks() {
        // 2026-11-28 is a Saturday in Asia/Shanghai (21:30 CST = 13:30 UTC)
        val fixedClock = Clock.fixed(Instant.parse("2026-11-28T13:30:00Z"), ZoneId.of("Asia/Shanghai"))
        val macros = PromptVariableEngine.buildDefaultMacros(
            modelName = "deepseek-v4-1-flash-1017",
            workspacePath = "/sdcard/MaLing",
            clock = fixedClock,
        )

        assertEquals("2026-11-28", macros["date"])
        assertEquals("21:30", macros["time"])
        assertEquals("星期六", macros["weekday"])
        assertEquals("deepseek-v4-1-flash-1017", macros["model"])
        assertEquals("/sdcard/MaLing", macros["workspace"])

        val fallbackMacros = PromptVariableEngine.buildDefaultMacros(clock = fixedClock)
        assertEquals("默认模型", fallbackMacros["model"])
        assertEquals("默认工作区", fallbackMacros["workspace"])
    }

    @Test
    fun parseVariablesHandlesFreeTextDefaultsEnumChipsDedupAndExcludesMacros() {
        val template = """
            今天是 {{date}}（{{weekday}}）{{time}}，使用 {{model}} 在 {{workspace}} 工作。
            请写一篇关于 {{主题}} 的文章，编程语言用 {{语言=Kotlin}}，风格选择 {{风格:简洁|详细|专业}}。
            再次强调主题 {{主题}} 与风格 {{风格}}，并补充 {{目标读者}}，另外再确认 {{目标读者=Android 开发者}}。
        """.trimIndent()

        assertTrue(PromptVariableEngine.hasInteractiveVariables(template))
        val specs = PromptVariableEngine.parseVariables(template)

        // Built-in macros excluded; deduplicated in first-appearance order
        assertEquals(listOf("主题", "语言", "风格", "目标读者"), specs.map { it.name })

        assertEquals(PromptVarSpec(name = "主题", defaultValue = "", options = emptyList()), specs[0])
        assertEquals(PromptVarSpec(name = "语言", defaultValue = "Kotlin", options = emptyList()), specs[1])
        assertEquals(
            PromptVarSpec(name = "风格", defaultValue = "简洁", options = listOf("简洁", "详细", "专业")),
            specs[2],
        )
        // Bare first appearance upgraded with later default while keeping position #4
        assertEquals(
            PromptVarSpec(name = "目标读者", defaultValue = "Android 开发者", options = emptyList()),
            specs[3],
        )
    }

    @Test
    fun hasInteractiveVariablesIsFalseForStaticOrMacroOnlyTemplates() {
        assertFalse(PromptVariableEngine.hasInteractiveVariables("请帮我总结这段文字"))
        assertFalse(PromptVariableEngine.hasInteractiveVariables("今天 {{date}} {{time}} {{weekday}} 模型 {{model}} 工作区 {{workspace}}"))
        assertTrue(PromptVariableEngine.hasInteractiveVariables("今天 {{date}}，请总结 {{主题}}"))
    }

    @Test
    fun renderExpandsMacrosUserValuesDefaultsAndPreventsDoubleExpansion() {
        val fixedClock = Clock.fixed(Instant.parse("2026-11-28T01:05:00Z"), ZoneId.of("Asia/Shanghai"))
        val macros = PromptVariableEngine.buildDefaultMacros("gpt-6-luna", "/ws", fixedClock)

        val template = "[{{date}} {{time}} {{model}}] 用{{语言=Kotlin}}按{{风格:简洁|详细|专业}}说明{{主题}}（重复：{{风格}}）"

        // Rely on defaults for 语言 and 风格, fill 主题
        val renderedDefault = PromptVariableEngine.render(
            template = template,
            values = mapOf("主题" to "协程取消"),
            macros = macros,
        )
        assertEquals(
            "[2026-11-28 09:05 gpt-6-luna] 用Kotlin按简洁说明协程取消（重复：简洁）",
            renderedDefault,
        )

        // Override defaults and verify single-pass safety (value containing {{date}} must NOT be expanded)
        val renderedOverride = PromptVariableEngine.render(
            template = template,
            values = mapOf(
                "语言" to "Rust",
                "风格" to "专业",
                "主题" to "字面量 {{date}} 占位符",
            ),
            macros = macros,
        )
        assertEquals(
            "[2026-11-28 09:05 gpt-6-luna] 用Rust按专业说明字面量 {{date}} 占位符（重复：专业）",
            renderedOverride,
        )

        // Explicit empty string clears a variable with defaultValue instead of snapping back
        val renderedCleared = PromptVariableEngine.render(
            template = "语言=[{{语言=Kotlin}}] 主题=[{{主题}}]",
            values = mapOf("语言" to "", "主题" to "测试"),
            macros = macros,
        )
        assertEquals("语言=[] 主题=[测试]", renderedCleared)
    }

    @Test
    fun starterAgentRecipesProvideSixCuratedValidTemplatesWithOneArenaRecipe() {
        val recipes = PromptVariableEngine.STARTER_AGENT_RECIPES
        assertEquals(6, recipes.size)
        assertEquals(6, recipes.map { it.id }.toSet().size)
        assertEquals(1, recipes.count { it.launchArena })
        assertEquals("单文件 HTML 可视化原型", recipes.first { it.id == "interactive_web" }.subtitle)
        assertEquals("排查安全漏洞与性能瓶颈", recipes.first { it.id == "code_review" }.subtitle)

        val fixedClock = Clock.fixed(Instant.parse("2026-11-28T10:00:00Z"), ZoneId.of("Asia/Shanghai"))
        val macros = PromptVariableEngine.buildDefaultMacros("deepseek-v4-1-flash-1017", "/ws", fixedClock)

        recipes.forEach { recipe ->
            assertTrue("Recipe ${recipe.id} title must not be blank", recipe.title.isNotBlank())
            assertTrue("Recipe ${recipe.id} subtitle must not be blank", recipe.subtitle.isNotBlank())
            assertTrue("Recipe ${recipe.id} iconKey must not be blank", recipe.iconKey.isNotBlank())
            assertTrue("Recipe ${recipe.id} should expose fillable vars", PromptVariableEngine.hasInteractiveVariables(recipe.promptTemplate))

            val vars = PromptVariableEngine.parseVariables(recipe.promptTemplate)
            val sampleValues = vars.associate { it.name to (it.defaultValue.ifBlank { "示例输入" }) }
            val rendered = PromptVariableEngine.render(recipe.promptTemplate, sampleValues, macros)
            assertFalse("Recipe ${recipe.id} rendered text should not contain unresolved {{", rendered.contains("{{"))
        }
    }
}
