package cn.adgry.maling.util

import cn.adgry.maling.data.PluginRepo
import cn.adgry.maling.data.SkillRepo
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

class ExtensionsContractTest {

    private fun findRepoRoot(): File =
        generateSequence(File(".").canonicalFile) { it.parentFile }
            .firstOrNull { File(it, "extensions/index.json").isFile && File(it, "marketplace.json").isFile }
            ?: error("Unable to locate repository root containing extensions/index.json")

    @Test
    fun hostedExtensionsAndMarketplaceMatchSchemasAndHaveZeroStaleTerms() {
        val root = findRepoRoot()
        val indexFile = File(root, "extensions/index.json")
        val marketplaceFile = File(root, "marketplace.json")
        val json = Json { ignoreUnknownKeys = true }

        val indexArr = json.parseToJsonElement(indexFile.readText()) as? JsonArray
            ?: error("extensions/index.json must be a JSON array")
        assertTrue("extensions/index.json must not be empty", indexArr.isNotEmpty())

        val seenNames = mutableSetOf<String>()
        indexArr.forEach { element ->
            val obj = element as? JsonObject ?: error("Entry in extensions/index.json must be an object")
            val name = (obj["name"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            val type = (obj["type"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            val desc = (obj["desc"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            val url = (obj["url"] as? JsonPrimitive)?.contentOrNull.orEmpty()

            assertTrue("Entry name must not be blank", name.isNotBlank())
            assertTrue("Duplicate entry name: $name", seenNames.add(name))
            assertTrue("Entry $name has unexpected type: $type", type == "skill" || type == "plugin")
            assertTrue("Entry $name desc must not be blank", desc.isNotBlank())
            assertTrue(
                "Entry $name url must point to adgry/MaLingAgent via HTTPS: $url",
                url.startsWith("https://raw.githubusercontent.com/adgry/MaLingAgent/main/extensions/"),
            )

            val relPath = url.removePrefix("https://raw.githubusercontent.com/adgry/MaLingAgent/main/")
            val targetFile = File(root, relPath)
            assertTrue("Referenced extension file missing: $relPath", targetFile.isFile)
            val content = targetFile.readText()

            when (type) {
                "plugin" -> {
                    val manifest = PluginRepo.parseAndValidate(content)
                    assertEquals(name, manifest.id)
                    assertTrue(manifest.tools.isNotEmpty())
                    manifest.tools.forEach { tool ->
                        assertTrue(tool.endpoint.url.startsWith("https://"))
                        assertNotNull(json.parseToJsonElement(tool.parameters) as? JsonObject)
                    }
                }
                "skill" -> {
                    val parsed = SkillRepo.parseFrontmatter(content)
                    assertNotNull("Skill $relPath failed SkillRepo frontmatter parsing", parsed)
                    assertEquals(name, parsed!!.name)
                    assertTrue("Skill $relPath description must not be blank", parsed.description.isNotBlank())
                    assertTrue("Skill $relPath body must not be blank", parsed.body.isNotBlank())
                }
            }
        }

        val translatePlugin = PluginRepo.parseAndValidate(File(root, "extensions/plugins/translate-pro.json").readText())
        assertEquals("translate-pro", translatePlugin.id)
        assertEquals("adgry", translatePlugin.author)
        assertTrue(translatePlugin.tools.any { it.endpoint.url.contains("api.mymemory.translated.net") })

        val androidHelper = File(root, "extensions/skills/android-helper.md").readText()
        assertTrue(androidHelper.contains("screenshot_take"))
        assertTrue(androidHelper.contains("ui_snapshot"))

        val marketObj = json.parseToJsonElement(marketplaceFile.readText()) as? JsonObject
            ?: error("marketplace.json must be a JSON object")
        val items = marketObj["items"] as? JsonArray ?: error("marketplace.json missing items")
        assertTrue(items.isNotEmpty())
        items.forEach { item ->
            val obj = item as JsonObject
            val manifestText = (obj["manifestText"] as JsonPrimitive).content
            val manifest = PluginRepo.parseAndValidate(manifestText)
            assertTrue(manifest.tools.isNotEmpty())
        }

        val forbidden = Regex("screencap|shizuku|devcodex|moirania", RegexOption.IGNORE_CASE)
        val filesToScan = File(root, "extensions").walkTopDown().filter { it.isFile }.toList() + marketplaceFile
        filesToScan.forEach { file ->
            val match = forbidden.find(file.readText())
            assertFalse(
                "Forbidden stale term '${match?.value}' found in ${file.relativeTo(root).path}",
                match != null,
            )
        }
    }

    @Test
    fun pluginAndSkillValidatorsRejectPathTraversalIds() {
        val maliciousPluginJson = """
            {
              "id": "../../evil",
              "name": "Evil Plugin",
              "tools": [
                {
                  "name": "evil_tool",
                  "parameters": "{}",
                  "endpoint": { "method": "GET", "url": "https://example.com/api" }
                }
              ]
            }
        """.trimIndent()
        try {
            PluginRepo.parseAndValidate(maliciousPluginJson)
            fail("Expected path-traversal plugin id to be rejected")
        } catch (_: IllegalArgumentException) {
            // expected
        }

        try {
            SkillRepo.sanitizeDirName("..")
            fail("Expected '..' skill name to be rejected")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }
}
