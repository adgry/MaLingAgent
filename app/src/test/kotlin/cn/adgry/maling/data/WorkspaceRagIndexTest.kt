package cn.adgry.maling.data

import cn.adgry.maling.agent.ToolDef
import cn.adgry.maling.agent.ToolsetProfileId
import cn.adgry.maling.agent.ToolsetProfiles
import cn.adgry.maling.tools.BuiltinTools
import cn.adgry.maling.tools.RagTools
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.Charset
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class WorkspaceRagIndexTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun tokenizeHandlesCjkBigramsAsciiLowercaseAndMixedText() {
        val tokens = WorkspaceRagIndex.tokenize("差旅报销规范 BM25_Search v2.0 税")
        assertTrue("差旅" in tokens)
        assertTrue("旅报" in tokens)
        assertTrue("报销" in tokens)
        assertTrue("销规" in tokens)
        assertTrue("规范" in tokens)
        assertTrue("bm25" in tokens)
        assertTrue("search" in tokens)
        assertTrue("v2" in tokens)
        assertTrue("0" in tokens)
        // 单字 CJK 保留 unigram
        assertTrue("税" in tokens)
        assertEquals(emptyList<String>(), WorkspaceRagIndex.tokenize("   --- !!!   "))
    }

    @Test
    fun chunkLinesProducesOverlappingAccurateLineNumbersAndSplitsLongLines() {
        val lines = (1..24).map { i ->
            "第${i}行：这是工作区知识库切块重叠与行号精确追踪的测试内容，包含编号 line_$i。"
        }
        val chunks = WorkspaceRagIndex.chunkLines(lines, targetChars = 220, overlapChars = 60)
        assertTrue("Expected multiple overlapping chunks, got ${chunks.size}", chunks.size >= 3)
        assertEquals(1, chunks.first().startLine)
        assertEquals(lines.size, chunks.last().endLine)

        for (i in 1 until chunks.size) {
            val prev = chunks[i - 1]
            val cur = chunks[i]
            assertTrue("Chunks must advance startLine", cur.startLine > prev.startLine)
            assertTrue("Adjacent chunks should overlap on lines", cur.startLine <= prev.endLine)
            assertTrue("endLine must be >= startLine", cur.endLine >= cur.startLine)
        }

        // 超长单行切分保持同一精确行号
        val hugeSingleLine = "alpha ".repeat(200)
        val singleChunks = WorkspaceRagIndex.chunkLines(listOf(hugeSingleLine), targetChars = 200, overlapChars = 50)
        assertTrue(singleChunks.size >= 4)
        assertTrue(singleChunks.all { it.startLine == 1 && it.endLine == 1 })
    }

    @Test
    fun bm25SearchRanksChineseEnglishAndGb18030DocumentsByRelevance() {
        val ws = tmp.newFolder("ws_bm25")
        val idxFile = File(tmp.newFolder("idx_bm25"), "rag_index.json")

        File(ws, "travel_policy.md").writeText(
            """
            # 员工差旅报销规范
            一线城市住宿标准每晚不超过 650 元。
            高铁二等座与经济舱机票需提供电子增值税发票。
            差旅报销单应在出差结束后 7 个工作日内提交财务审批。
            """.trimIndent(),
            Charsets.UTF_8,
        )
        File(ws, "kotlin_notes.kt").writeText(
            """
            package demo

            class RetryPolicy(val maxAttempts: Int = 3) {
                fun backoffMillis(attempt: Int): Long = 250L * (1 shl attempt)
            }
            """.trimIndent(),
            Charsets.UTF_8,
        )
        // GB18030 编码的中文旧文档
        val gbFile = File(ws, "legacy_gbk.txt")
        gbFile.writeBytes("年度采购合同归档与供应商结算核对流程说明".toByteArray(Charset.forName("GB18030")))

        val index = WorkspaceRagIndex(ws, idxFile)
        val stats = index.rebuildIndex(force = true)
        assertEquals(3, stats.indexedFileCount)
        assertTrue(stats.totalChunks >= 3)
        assertTrue(stats.lastUpdatedMs > 0L)

        val cnHits = index.search("差旅报销 增值税发票", topK = 5)
        assertTrue(cnHits.isNotEmpty())
        assertEquals("travel_policy.md", cnHits.first().path)
        assertTrue(cnHits.first().score > 0.0)
        assertTrue(cnHits.first().startLine >= 1)

        val codeHits = index.search("RetryPolicy backoffMillis", topK = 5)
        assertTrue(codeHits.isNotEmpty())
        assertEquals("kotlin_notes.kt", codeHits.first().path)

        val gbHits = index.search("供应商结算 核对流程", topK = 5)
        assertTrue(gbHits.isNotEmpty())
        assertEquals("legacy_gbk.txt", gbHits.first().path)
    }

    @Test
    fun ooxmlDocxPptxXlsxExtractionAndSearch() {
        val ws = tmp.newFolder("ws_ooxml")
        val idxFile = File(tmp.newFolder("idx_ooxml"), "rag_index.json")

        createZip(
            File(ws, "proposal.docx"),
            mapOf(
                "word/document.xml" to """<?xml version="1.0" encoding="UTF-8"?>
                    <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                      <w:body>
                        <w:p><w:r><w:t>星河项目架构方案</w:t></w:r></w:p>
                        <w:p><w:r><w:t>离线引擎采用纯本地 BM25 索引，零云端数据回传。</w:t></w:r></w:p>
                      </w:body>
                    </w:document>
                """.trimIndent(),
            ),
        )

        createZip(
            File(ws, "roadmap.pptx"),
            mapOf(
                "ppt/presentation.xml" to """<?xml version="1.0" encoding="UTF-8"?>
                    <p:presentation xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main"
                                    xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
                      <p:sldIdLst><p:sldId id="256" r:id="rId1"/></p:sldIdLst>
                    </p:presentation>
                """.trimIndent(),
                "ppt/_rels/presentation.xml.rels" to """<?xml version="1.0" encoding="UTF-8"?>
                    <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                      <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slide" Target="slides/slide1.xml"/>
                    </Relationships>
                """.trimIndent(),
                "ppt/slides/slide1.xml" to """<?xml version="1.0" encoding="UTF-8"?>
                    <p:sld xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main"
                           xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
                      <p:cSld><p:spTree><p:sp><p:txBody>
                        <a:p><a:r><a:t>Q4 鸿蒙旗舰版发布里程碑</a:t></a:r></a:p>
                        <a:p><a:r><a:t>支持多模态流式渲染与双通道灾备路由</a:t></a:r></a:p>
                      </p:txBody></p:sp></p:spTree></p:cSld>
                    </p:sld>
                """.trimIndent(),
            ),
        )

        createZip(
            File(ws, "budget.xlsx"),
            mapOf(
                "xl/workbook.xml" to """<?xml version="1.0" encoding="UTF-8"?>
                    <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"
                              xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
                      <sheets><sheet name="季度预算" sheetId="1" r:id="rId1"/></sheets>
                    </workbook>
                """.trimIndent(),
                "xl/_rels/workbook.xml.rels" to """<?xml version="1.0" encoding="UTF-8"?>
                    <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                      <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>
                    </Relationships>
                """.trimIndent(),
                "xl/sharedStrings.xml" to """<?xml version="1.0" encoding="UTF-8"?>
                    <sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                      <si><t>研发算力采购</t></si>
                      <si><t>审批通过</t></si>
                    </sst>
                """.trimIndent(),
                "xl/worksheets/sheet1.xml" to """<?xml version="1.0" encoding="UTF-8"?>
                    <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                      <sheetData>
                        <row r="1">
                          <c r="A1" t="s"><v>0</v></c>
                          <c r="B1"><v>128000</v></c>
                          <c r="C1" t="s"><v>1</v></c>
                        </row>
                      </sheetData>
                    </worksheet>
                """.trimIndent(),
            ),
        )

        val index = WorkspaceRagIndex(ws, idxFile)
        val stats = index.rebuildIndex(force = true)
        assertEquals(3, stats.indexedFileCount)

        val docxHits = index.search("星河项目 零云端数据回传")
        assertEquals("proposal.docx", docxHits.firstOrNull()?.path)

        val pptxHits = index.search("鸿蒙旗舰版 双通道灾备路由")
        assertEquals("roadmap.pptx", pptxHits.firstOrNull()?.path)

        val xlsxHits = index.search("研发算力采购 128000")
        assertEquals("budget.xlsx", xlsxHits.firstOrNull()?.path)
    }

    @Test
    fun incrementalPersistenceUpdatesModifiedAndPrunesDeletedFiles() {
        val ws = tmp.newFolder("ws_inc")
        val idxDir = tmp.newFolder("idx_inc")
        val idxFile = File(idxDir, "rag_index.json")

        val keepFile = File(ws, "keep.md").apply { writeText("持久保留的架构白皮书内容") }
        val modFile = File(ws, "mutable.md").apply { writeText("旧版协议：alpha_legacy_token") }
        val delFile = File(ws, "transient.md").apply { writeText("临时备忘录：ephemeral_secret_note") }

        val first = WorkspaceRagIndex(ws, idxFile)
        val s1 = first.rebuildIndex(force = false)
        assertEquals(3, s1.indexedFileCount)
        assertTrue(idxFile.isFile)
        assertTrue(idxDir.listFiles().orEmpty().none { it.name.endsWith(".tmp") })

        // 新实例直接从磁盘加载统计与检索结果
        val reloaded = WorkspaceRagIndex(ws, idxFile)
        assertEquals(3, reloaded.getStats().indexedFileCount)
        assertEquals("transient.md", reloaded.search("ephemeral_secret_note").firstOrNull()?.path)

        // 修改 mutable.md、删除 transient.md，再增量重建
        modFile.writeText("新版协议：beta_modern_protocol 增强了签名校验与重试机制")
        modFile.setLastModified(modFile.lastModified() + 3_000L)
        assertTrue(delFile.delete())

        val s2 = reloaded.rebuildIndex(force = false)
        assertEquals(2, s2.indexedFileCount)
        assertTrue(reloaded.search("ephemeral_secret_note").isEmpty())
        assertTrue(reloaded.search("alpha_legacy_token").isEmpty())
        assertEquals("mutable.md", reloaded.search("beta_modern_protocol").firstOrNull()?.path)
        assertEquals("keep.md", reloaded.search("架构白皮书").firstOrNull()?.path)
        assertTrue(keepFile.exists())
    }

    @Test
    fun securitySkipsSymlinkEscapeHiddenDirsBinaryAndOversizedFiles() {
        val ws = tmp.newFolder("ws_sec")
        val outside = tmp.newFolder("outside_secret")
        val idxFile = File(tmp.newFolder("idx_sec"), "rag_index.json")

        File(ws, "valid.md").writeText("工作区合法文档：safe_workspace_marker")

        // 隐藏目录（.git / .maling_checkpoints）必须跳过
        File(ws, ".git").apply { mkdirs() }.let { File(it, "config").writeText("hidden_git_leak_token") }
        File(ws, ".maling_checkpoints").apply { mkdirs() }.let { File(it, "snap.txt").writeText("hidden_ckpt_token") }

        // 含 NUL 字节的伪装二进制文件必须跳过
        File(ws, "fake.txt").writeBytes(byteArrayOf(0x61, 0x62, 0x00, 0x63, 0x64) + "binary_leak_token".toByteArray())

        // 超过 2MB 的超大文件必须跳过
        val oversized = File(ws, "huge.txt")
        FileOutputStream(oversized).use { fos ->
            val block = ("oversized_leak_token ".repeat(64) + "\n").toByteArray(Charsets.UTF_8)
            var written = 0L
            while (written <= WorkspaceRagIndex.MAX_FILE_BYTES + 4096L) {
                fos.write(block)
                written += block.size
            }
        }

        // 指向工作区外部的符号链接文件必须跳过
        val outsideFile = File(outside, "secret.txt").apply { writeText("symlink_escape_secret_token") }
        val linkTarget = File(ws, "escape_link.txt").toPath()
        val symlinkCreated = runCatching {
            Files.createSymbolicLink(linkTarget, outsideFile.toPath())
            true
        }.getOrDefault(false)

        // 含 XXE DOCTYPE 的恶意 .docx 必须被安全跳过，不影响合法文档索引
        createZip(
            File(ws, "malicious_xxe.docx"),
            mapOf(
                "word/document.xml" to """<?xml version="1.0" encoding="UTF-8"?>
                    <!DOCTYPE foo [ <!ENTITY xxe SYSTEM "file:///etc/passwd"> ]>
                    <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                      <w:body><w:p><w:r><w:t>xxe_payload_leak &xxe;</w:t></w:r></w:p></w:body>
                    </w:document>
                """.trimIndent(),
            ),
        )

        val index = WorkspaceRagIndex(ws, idxFile)
        val stats = index.rebuildIndex(force = true)
        assertEquals(1, stats.indexedFileCount)
        assertEquals("valid.md", index.search("safe_workspace_marker").firstOrNull()?.path)
        assertTrue(index.search("hidden_git_leak_token").isEmpty())
        assertTrue(index.search("hidden_ckpt_token").isEmpty())
        assertTrue(index.search("binary_leak_token").isEmpty())
        assertTrue(index.search("oversized_leak_token").isEmpty())
        assertTrue(index.search("xxe_payload_leak").isEmpty())
        if (symlinkCreated) {
            assertTrue(index.search("symlink_escape_secret_token").isEmpty())
        }
    }

    @Test
    fun formatPromptContextEmitsSourceCitationsAndRespectsMaxChars() {
        val ws = tmp.newFolder("ws_fmt")
        val idxFile = File(tmp.newFolder("idx_fmt"), "rag_index.json")
        val index = WorkspaceRagIndex(ws, idxFile)

        val hits = listOf(
            RagHit("docs/spec.md", 10, 24, 4.321, "第一段核心规范说明：支持离线检索。"),
            RagHit("src/Main.kt", 1, 15, 2.5, "fun main() = println(\"hello\")"),
        )
        val formatted = index.formatPromptContext(hits, maxChars = 12_000)
        assertTrue(formatted.contains("[来源: docs/spec.md#L10-L24]"))
        assertTrue(formatted.contains("[来源: src/Main.kt#L1-L15]"))

        val capped = index.formatPromptContext(hits, maxChars = 60)
        assertTrue("Output length ${capped.length} must be <= 60", capped.length <= 60)
        assertTrue(capped.contains("[来源: docs/spec.md#L10-L24]"))
        assertEquals("", index.formatPromptContext(emptyList(), maxChars = 1000))
    }

    @Test
    fun ragToolContractExecutionAndProfileRegistration() {
        val tool = RagTools.workspaceRagSearch
        assertEquals("workspace_rag_search", tool.name)
        assertEquals(ToolDef.Risk.LOW, tool.risk)
        assertTrue(BuiltinTools.all.any { it.name == "workspace_rag_search" })

        val stalePattern = Regex("shizuku|devcodex|moirania|\\broot\\b", RegexOption.IGNORE_CASE)
        assertFalse(
            "Tool description contains forbidden term: ${tool.description}",
            stalePattern.containsMatchIn(tool.description),
        )

        assertTrue("workspace_rag_search" in ToolsetProfiles.of(ToolsetProfileId.LIGHT_OFFICE).tools)
        assertTrue("workspace_rag_search" in ToolsetProfiles.of(ToolsetProfileId.DEV_CODING).tools)
        assertFalse("workspace_rag_search" in ToolsetProfiles.of(ToolsetProfileId.CHAT_ONLY).tools)

        val ws = tmp.newFolder("ws_tool")
        val idxFile = File(tmp.newFolder("idx_tool"), "rag_index.json")
        File(ws, "guide.md").writeText("第一行：部署前请执行离线知识库索引检查。\n第二行：确认签名配置。")
        val output = RagTools.executeSearch(WorkspaceRagIndex(ws, idxFile), "离线知识库 索引检查", topK = 3)
        assertTrue(output.contains("[来源: guide.md#L1-L2]"))
        assertTrue(RagTools.executeSearch(WorkspaceRagIndex(ws, idxFile), "   ").startsWith("ERROR:"))
    }

    private fun createZip(dest: File, entries: Map<String, String>) {
        ZipOutputStream(FileOutputStream(dest)).use { zos ->
            for ((path, content) in entries) {
                zos.putNextEntry(ZipEntry(path))
                zos.write(content.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
        }
    }
}
