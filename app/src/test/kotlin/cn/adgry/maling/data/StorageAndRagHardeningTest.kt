package cn.adgry.maling.data

import cn.adgry.maling.preview.DocxToHtmlConverter
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class StorageAndRagHardeningTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun writeZip(target: File, entries: Map<String, String>) {
        ZipOutputStream(target.outputStream().buffered()).use { zos ->
            for ((name, content) in entries) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(content.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
        }
    }

    // ============ 1. SessionRepo staged convergence (#441 P0 #1) ============

    @Test
    fun sessionRepoSaveConvergesOversizedLinearSessionSoGetReloadsIntact() {
        val dir = tmp.newFolder("sessions_budget")
        val smallLimit = 32L * 1024L // 32 KB synthetic budget
        val repo = SessionRepo(dir, maxSessionBytes = smallLimit)

        val msgs = mutableListOf<Message>()
        // 6 early messages with bulky versions snapshots + 18 KB tool results / thinking
        for (i in 0 until 6) {
            msgs.add(
                Message(
                    id = "old_$i",
                    role = "tool",
                    content = "tool summary $i",
                    toolName = "fs_read",
                    toolResult = "R".repeat(18_000),
                    thinking = "T".repeat(6_000),
                    versions = listOf(
                        MessageVersion(content = "V1_" + "x".repeat(4_000)),
                        MessageVersion(content = "V2_" + "y".repeat(4_000)),
                    ),
                    activeVersionIndex = 1,
                ),
            )
        }
        // 20 recent tail messages (must stay intact!)
        for (i in 0 until 20) {
            msgs.add(
                Message(
                    id = "recent_$i",
                    role = if (i % 2 == 0) "user" else "assistant",
                    content = "Recent message #$i stays intact",
                ),
            )
        }

        val session = ChatSession(id = "linear_huge", title = "超长线性会话", messages = msgs)
        repo.save(session, syncToDisk = false)

        val savedFile = File(dir, "linear_huge.json")
        assertTrue("Saved session file must exist", savedFile.isFile)
        assertTrue(
            "Saved session file (${savedFile.length()}B) must be <= $smallLimit B",
            savedFile.length() <= smallLimit,
        )

        val reloaded = repo.get("linear_huge")
        assertNotNull("Converged session must reload cleanly via get()", reloaded)
        assertEquals("超长线性会话", reloaded!!.title)
        assertTrue("Old version snapshots should be pruned", reloaded.messages.first().versions.isEmpty())
        assertEquals("Recent message #19 stays intact", reloaded.messages.last().content)
    }

    // ============ 2. WorkspaceRepo isTextFile (>63B, UTF-8 boundary) & atomic importStream (#441 P1 #6) ============

    @Test
    fun workspaceRepoIsTextFileAcceptsExtensionlessTextRejectsBinaryAndImportStagesAtomically() {
        val wsDir = tmp.newFolder("ws_text_probe")
        val repo = WorkspaceRepo(wsDir)

        // 200-byte extensionless Makefile (previously failed len >= 64L bug!)
        val makefile = File(wsDir, "Makefile").apply {
            writeText("all:\n\techo hello\n" + "# comment line\n".repeat(15), Charsets.UTF_8)
        }
        // 6 KB extensionless README with 3-byte CJK chars straddling the 4096-byte probe boundary
        val readme = File(wsDir, "README").apply {
            writeText("工作区说明文档：支持中文多字节边界检测。\n".repeat(120), Charsets.UTF_8)
        }
        val binary = File(wsDir, "blobdata").apply {
            writeBytes(byteArrayOf(0x7F, 0x45, 0x4C, 0x46, 0x00, 0x01, 0x02, 0x03))
        }

        val entries = repo.list().associateBy { it.name }
        assertTrue("200B extensionless Makefile must be detected as text", repo.isTextFile(entries["Makefile"]!!))
        assertTrue("6KB CJK README must be detected as text", repo.isTextFile(entries["README"]!!))
        assertFalse("Binary file with NUL bytes must NOT be detected as text", repo.isTextFile(entries["blobdata"]!!))
        assertTrue(makefile.length() > 64L && readme.length() > 4096L && binary.length() > 0L)

        // Interrupted importStream leaves zero partial target or leftover .tmp files
        val failingStream = object : InputStream() {
            private var emitted = 0
            override fun read(): Int {
                if (emitted < 16) {
                    emitted++
                    return 'A'.code
                }
                throw IOException("simulated SAF stream drop")
            }
        }
        val importRes = repo.importStream("interrupted.bin", failingStream)
        assertTrue("Interrupted import must fail", importRes.isFailure)
        assertFalse("Target file must not exist after failed import", File(wsDir, "interrupted.bin").exists())
        assertTrue(
            "No leftover .tmp files should remain",
            wsDir.listFiles().orEmpty().none { it.name.endsWith(".tmp") },
        )
    }

    // ============ 3. WorkspaceRagIndex cancellation + XLSX <rPh> skip & <f> formula (#441 P2 #8) ============

    @Test
    fun workspaceRagIndexRespectsCancellationSkipsXlsxRubyAndExtractsFormula() {
        val wsDir = tmp.newFolder("ws_rag_xlsx")
        val indexFile = File(tmp.newFolder("rag_idx"), "index.json")

        val xlsxFile = File(wsDir, "budget.xlsx")
        writeZip(
            xlsxFile,
            mapOf(
                "xl/workbook.xml" to """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"
                              xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
                      <sheets><sheet name="Q1" sheetId="1" r:id="rId1"/></sheets>
                    </workbook>
                """.trimIndent(),
                "xl/_rels/workbook.xml.rels" to """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                      <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>
                    </Relationships>
                """.trimIndent(),
                "xl/sharedStrings.xml" to """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                      <si>
                        <t>东京总部</t>
                        <rPh sb="0" eb="2"><t>RUBY_PHONETIC_NOISE</t></rPh>
                      </si>
                    </sst>
                """.trimIndent(),
                "xl/worksheets/sheet1.xml" to """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                      <sheetData>
                        <row r="1">
                          <c r="A1" t="s"><v>0</v></c>
                          <c r="B1"><f>SUM(C1:C10)</f></c>
                        </row>
                      </sheetData>
                    </worksheet>
                """.trimIndent(),
            ),
        )

        val rag = WorkspaceRagIndex(wsDir, indexFile)

        // Cancelled rebuild must abort cleanly without persisting disk state
        val cancelledStats = rag.rebuildIndex(force = true, isCancelled = { true })
        assertEquals(0, cancelledStats.indexedFileCount)
        assertFalse("Cancelled rebuild must not write index file", indexFile.exists())

        // Normal rebuild indexes main text + formula fallback, skipping <rPh> phonetic ruby
        val okStats = rag.rebuildIndex(force = true, isCancelled = { false })
        assertEquals(1, okStats.indexedFileCount)
        assertTrue(indexFile.isFile)

        val mainHits = rag.search("东京总部")
        assertTrue("Expected hit for main shared string", mainHits.any { it.snippet.contains("东京总部") })

        val rubyHits = rag.search("RUBY_PHONETIC_NOISE")
        assertTrue("Phonetic <rPh> noise must NOT be indexed", rubyHits.isEmpty())

        val formulaHits = rag.search("SUM")
        assertTrue(
            "Expected formula fallback '=SUM(C1:C10)' to be indexed",
            formulaHits.any { it.snippet.contains("=SUM(C1:C10)") },
        )
    }

    // ============ 4. MemoryRepo bounded read (#441 P2 #9) ============

    @Test
    fun memoryRepoBoundsOversizedNoteReadsAndPersistsAtomically() {
        val memDir = tmp.newFolder("mem_bounded")
        val repo = MemoryRepo(memDir)

        val oversized = File(memDir, "huge_note.md")
        oversized.writeText("M".repeat((MemoryRepo.MAX_NOTE_BYTES + 40_000L).toInt()), Charsets.UTF_8)

        val entry = repo.read("huge_note")
        assertNotNull(entry)
        assertTrue("Read content must be truncated with suffix", entry!!.content.contains("已截断"))
        assertTrue(
            "Read content must stay bounded near MAX_NOTE_BYTES",
            entry.content.toByteArray(Charsets.UTF_8).size <= MemoryRepo.MAX_NOTE_BYTES + 128L,
        )

        val listed = repo.list()
        assertEquals(1, listed.size)
        assertTrue(listed.first().content.contains("已截断"))

        val saved = repo.save("clean_note", "hello memory")
        assertTrue(saved.isSuccess)
        assertEquals("hello memory", repo.read("clean_note")?.content)
    }

    // ============ 5. DocxToHtmlConverter AlternateContent/Choice wps:txbx (#432) ============

    @Test
    fun docxToHtmlConverterRendersAlternateContentChoiceWpsTxbxExactlyOnce() {
        val docxFile = File(tmp.newFolder("docx_txbx"), "choice_textbox.docx")
        writeZip(
            docxFile,
            mapOf(
                "word/document.xml" to """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"
                                xmlns:mc="http://schemas.openxmlformats.org/markup-compatibility/2006"
                                xmlns:wps="http://schemas.microsoft.com/office/word/2010/wordprocessingShape"
                                xmlns:v="urn:schemas-microsoft-com:vml">
                      <w:body>
                        <w:p>
                          <mc:AlternateContent>
                            <mc:Choice Requires="wps">
                              <w:r>
                                <wps:txbx>
                                  <w:txbxContent>
                                    <w:p><w:r><w:t>UNIQUE_CHOICE_TEXTBOX</w:t></w:r></w:p>
                                  </w:txbxContent>
                                </wps:txbx>
                              </w:r>
                            </mc:Choice>
                            <mc:Fallback>
                              <w:r>
                                <w:pict>
                                  <v:shape>
                                    <v:textbox>
                                      <w:txbxContent>
                                        <w:p><w:r><w:t>FALLBACK_DUPLICATE_TEXT</w:t></w:r></w:p>
                                      </w:txbxContent>
                                    </v:textbox>
                                  </v:shape>
                                </w:pict>
                              </w:r>
                            </mc:Fallback>
                          </mc:AlternateContent>
                        </w:p>
                      </w:body>
                    </w:document>
                """.trimIndent(),
            ),
        )

        val converted = DocxToHtmlConverter.convert(docxFile, darkTheme = false, amoled = false)
        assertTrue("DOCX conversion must succeed: $converted", converted.isSuccess)
        val html = converted.getOrThrow().html
        val count = Regex("UNIQUE_CHOICE_TEXTBOX").findAll(html).count()
        assertEquals("Choice wps:txbx text must appear exactly once", 1, count)
        assertFalse("mc:Fallback duplicate text must not be rendered", html.contains("FALLBACK_DUPLICATE_TEXT"))
    }

    // ============ 6. Wave 31 (#469 P2 #7): Stage 5 message drop relocates contextBoundaryMsgId ============

    @Test
    fun sessionRepoStageFiveDropRelocatesContextBoundaryAndKeepsSurvivingBoundary() {
        val dir = tmp.newFolder("sessions_boundary")
        val limit = 24L * 1024L
        val repo = SessionRepo(dir, maxSessionBytes = limit)

        fun bigChat(boundary: String): ChatSession {
            val list = (0 until 30).map { i ->
                Message(
                    id = "m$i",
                    role = if (i % 2 == 0) "user" else "assistant",
                    content = "chat-$i-" + "z".repeat(2_000), // non-truncatable content forces Stage 5 drop
                )
            }
            return ChatSession(id = "boundary_$boundary", messages = list, contextBoundaryMsgId = boundary)
        }

        // Boundary on the OLDEST message -> it is dropped -> must relocate to earliest remaining message
        repo.save(bigChat("m0"), syncToDisk = false)
        val reloaded = repo.get("boundary_m0")
        assertNotNull(reloaded)
        assertTrue(File(dir, "boundary_m0.json").length() <= limit)
        assertTrue("oldest messages must be dropped", reloaded!!.messages.first().id != "m0")
        assertEquals(
            "Dropped boundary must move to the earliest remaining message",
            reloaded.messages.first().id,
            reloaded.contextBoundaryMsgId,
        )

        // Boundary on the NEWEST message -> survives untouched
        repo.save(bigChat("m29"), syncToDisk = false)
        val reloaded2 = repo.get("boundary_m29")
        assertNotNull(reloaded2)
        assertEquals("m29", reloaded2!!.contextBoundaryMsgId)
    }

    // ============ 7. Wave 31 (#469 P1 #6): <= 6 full-session JSON encodes ============

    @Test
    fun sessionRepoConvergesFiftyMessageOversizedSessionWithAtMostSixFullEncodes() {
        val dir = tmp.newFolder("sessions_encode_budget")
        val limit = 64L * 1024L
        val repo = SessionRepo(dir, maxSessionBytes = limit)
        val msgs = (0 until 50).map { i ->
            Message(
                id = "e$i",
                role = if (i % 3 == 0) "tool" else "assistant",
                content = "body-$i-" + "c".repeat(1_500),
                toolResult = if (i % 3 == 0) "R".repeat(40_000) else null,
                thinking = "T".repeat(8_000),
                versions = listOf(MessageVersion(content = "v-" + "x".repeat(6_000))),
            )
        }
        val session = ChatSession(id = "enc_budget", messages = msgs)
        val before = repo.fullEncodeCount.get()
        val (converged, bytes) = repo.convergeSessionToBudget(session, limit)
        val encodes = repo.fullEncodeCount.get() - before
        assertTrue("Full encodes must be <= 6, was $encodes", encodes <= 6)
        assertTrue("Converged bytes ${bytes.size} must be <= $limit", bytes.size.toLong() <= limit)
        assertTrue(converged.messages.isNotEmpty())
    }

    // ============ 8. Wave 31 (#469 P2 #11): MemoryRepo.rename is lossless for > 256 KB notes ============

    @Test
    fun memoryRepoRenamePreservesOversizedNoteByteForByte() {
        val memDir = tmp.newFolder("mem_rename_lossless")
        val repo = MemoryRepo(memDir)
        val original = ByteArray(280 * 1024) { ('a'.code + (it % 26)).toByte() }
        File(memDir, "big_old.md").writeBytes(original)

        val res = repo.rename("big_old", "big_new")
        assertTrue("Rename should succeed: $res", res.isSuccess)
        val newFile = File(memDir, "big_new.md")
        assertTrue(newFile.isFile)
        assertFalse(File(memDir, "big_old.md").exists())
        assertEquals(original.size.toLong(), newFile.length())
        assertArrayEquals("Renamed note must be byte-for-byte identical", original, newFile.readBytes())
        assertTrue(memDir.listFiles().orEmpty().none { it.name.endsWith(".tmp") })

        // Case-only rename also lossless
        val res2 = repo.rename("big_new", "Big_New")
        assertTrue(res2.isSuccess)
        assertEquals(original.size.toLong(), File(memDir, "Big_New.md").length())
    }
}
