package cn.adgry.maling.preview

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.xml.sax.SAXException
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class OfficePreviewConvertersTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val tinyPngBytes: ByteArray = Base64.getDecoder().decode(
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+a8bQAAAAASUVORK5CYII=",
    )

    private fun writeZip(name: String, entries: Map<String, ByteArray>): File {
        val file = tempFolder.newFile(name)
        ZipOutputStream(file.outputStream()).use { zos ->
            for ((path, data) in entries) {
                zos.putNextEntry(ZipEntry(path))
                zos.write(data)
                zos.closeEntry()
            }
        }
        return file
    }

    private fun utf8(text: String): ByteArray = text.toByteArray(StandardCharsets.UTF_8)

    @Test
    fun classifyRoutesAllFileTypesCorrectlyIncludingHtmlNotCode() {
        assertEquals(FilePreviewType.HTML, FilePreviewClassifier.classify(File("demo.html")))
        assertEquals(FilePreviewType.HTML, FilePreviewClassifier.classify(File("INDEX.HTM")))
        assertEquals(FilePreviewType.SVG, FilePreviewClassifier.classify(File("chart.svg")))
        assertFalse(FilePreviewClassifier.classify(File("demo.html")) == FilePreviewType.CODE)
        assertFalse(FilePreviewClassifier.classify(File("chart.svg")) == FilePreviewType.CODE)

        assertEquals(FilePreviewType.MARKDOWN, FilePreviewClassifier.classify(File("notes.md")))
        assertEquals(FilePreviewType.MARKDOWN, FilePreviewClassifier.classify(File("doc.markdown")))

        assertEquals(FilePreviewType.DOCX, FilePreviewClassifier.classify(File("report.docx")))
        assertEquals(FilePreviewType.XLSX, FilePreviewClassifier.classify(File("budget.xlsx")))
        assertEquals(FilePreviewType.CSV, FilePreviewClassifier.classify(File("table.csv")))
        assertEquals(FilePreviewType.CSV, FilePreviewClassifier.classify(File("table.tsv")))
        assertEquals(FilePreviewType.PPTX, FilePreviewClassifier.classify(File("deck.pptx")))
        assertEquals(FilePreviewType.PDF, FilePreviewClassifier.classify(File("spec.pdf")))

        for (ext in listOf("png", "jpg", "jpeg", "webp", "gif", "bmp")) {
            assertEquals(FilePreviewType.IMAGE, FilePreviewClassifier.classify(File("img.$ext")))
        }

        assertEquals(FilePreviewType.DIFF, FilePreviewClassifier.classify(File("changes.diff")))
        assertEquals(FilePreviewType.DIFF, FilePreviewClassifier.classify(File("fix.patch")))
        assertEquals(
            FilePreviewType.DIFF,
            FilePreviewClassifier.classify(
                File("output.txt"),
                sampleText = "--- a/Main.kt\n+++ b/Main.kt\n@@ -1,2 +1,3 @@\n+val x = 1\n",
            ),
        )

        for (ext in listOf("kt", "java", "py", "js", "ts", "json", "xml", "css", "sh")) {
            assertEquals(FilePreviewType.CODE, FilePreviewClassifier.classify(File("src.$ext")))
        }

        for (ext in listOf("txt", "log", "conf", "properties")) {
            assertEquals(FilePreviewType.PLAIN_TEXT, FilePreviewClassifier.classify(File("file.$ext")))
        }
        assertEquals(
            FilePreviewType.PLAIN_TEXT,
            FilePreviewClassifier.classify(File("README.custom"), sampleText = "Hello plain text"),
        )

        assertEquals(FilePreviewType.LEGACY_OFFICE, FilePreviewClassifier.classify(File("old.doc")))
        assertEquals(FilePreviewType.LEGACY_OFFICE, FilePreviewClassifier.classify(File("old.xls")))
        assertEquals(FilePreviewType.LEGACY_OFFICE, FilePreviewClassifier.classify(File("old.ppt")))

        assertEquals(FilePreviewType.ARCHIVE, FilePreviewClassifier.classify(File("app.apk")))
        assertEquals(FilePreviewType.ARCHIVE, FilePreviewClassifier.classify(File("bundle.zip")))
        assertEquals(FilePreviewType.ARCHIVE, FilePreviewClassifier.classify(File("backup.tar.gz")))
        assertEquals(FilePreviewType.ARCHIVE, FilePreviewClassifier.classify(File("pkg.tgz")))
        assertEquals(FilePreviewType.ARCHIVE, FilePreviewClassifier.classify(File("lib.jar")))
        assertEquals(FilePreviewType.ARCHIVE, FilePreviewClassifier.classify(File("data.tar")))
        assertEquals("TAR.GZ", FilePreviewClassifier.badgeLabel(FilePreviewType.ARCHIVE, "gz"))
        assertEquals("ZIP", FilePreviewClassifier.badgeLabel(FilePreviewType.ARCHIVE, "zip"))

        assertEquals(FilePreviewType.BINARY, FilePreviewClassifier.classify(File("tool.exe")))
        assertEquals(
            FilePreviewType.BINARY,
            FilePreviewClassifier.classify(File("blob.dat"), sampleText = "ABC\u0000DEF"),
        )
    }

    @Test
    fun mimeTypeBadgeLabelAndSourceToggleFollowContract() {
        assertEquals("text/html", FilePreviewClassifier.mimeTypeFor(File("page.html")))
        assertEquals("image/svg+xml", FilePreviewClassifier.mimeTypeFor(File("icon.svg")))
        assertEquals("text/markdown", FilePreviewClassifier.mimeTypeFor(File("readme.md")))
        assertEquals(
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            FilePreviewClassifier.mimeTypeFor(File("a.docx")),
        )
        assertEquals(
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            FilePreviewClassifier.mimeTypeFor(File("a.xlsx")),
        )
        assertEquals(
            "application/vnd.openxmlformats-officedocument.presentationml.presentation",
            FilePreviewClassifier.mimeTypeFor(File("a.pptx")),
        )
        assertEquals("text/csv", FilePreviewClassifier.mimeTypeFor(File("a.csv")))
        assertEquals("text/tab-separated-values", FilePreviewClassifier.mimeTypeFor(File("a.tsv")))
        assertEquals("application/pdf", FilePreviewClassifier.mimeTypeFor(File("a.pdf")))
        assertEquals("image/png", FilePreviewClassifier.mimeTypeFor(File("a.png")))
        assertEquals("text/css", FilePreviewClassifier.mimeTypeFor(File("a.css")))
        assertEquals("application/javascript", FilePreviewClassifier.mimeTypeFor(File("a.js")))
        assertEquals("application/json", FilePreviewClassifier.mimeTypeFor(File("a.json")))

        assertTrue(FilePreviewClassifier.supportsSourceToggle(FilePreviewType.HTML))
        assertTrue(FilePreviewClassifier.supportsSourceToggle(FilePreviewType.SVG))
        assertTrue(FilePreviewClassifier.supportsSourceToggle(FilePreviewType.MARKDOWN))
        assertTrue(FilePreviewClassifier.supportsSourceToggle(FilePreviewType.CSV))
        for (type in FilePreviewType.entries) {
            if (type !in setOf(FilePreviewType.HTML, FilePreviewType.SVG, FilePreviewType.MARKDOWN, FilePreviewType.CSV)) {
                assertFalse("Unexpected source toggle for $type", FilePreviewClassifier.supportsSourceToggle(type))
            }
        }

        assertEquals("HTML", FilePreviewClassifier.badgeLabel(FilePreviewType.HTML, "html"))
        assertEquals("SVG", FilePreviewClassifier.badgeLabel(FilePreviewType.SVG, "svg"))
        assertEquals("DOCX", FilePreviewClassifier.badgeLabel(FilePreviewType.DOCX, "docx"))
        assertEquals("XLSX", FilePreviewClassifier.badgeLabel(FilePreviewType.XLSX, "xlsx"))
        assertEquals("PPTX", FilePreviewClassifier.badgeLabel(FilePreviewType.PPTX, "pptx"))
    }

    @Test
    fun officeXmlUtilsBlocksXxeAndZipTraversalAndEnforcesSizeLimits() {
        val xxePayload = utf8(
            """<?xml version="1.0" encoding="UTF-8"?>
               <!DOCTYPE foo [<!ENTITY xxe SYSTEM "file:///etc/passwd">]>
               <root>&xxe;</root>
            """.trimIndent(),
        )
        assertTrue(OfficeXmlUtils.hasDtdOrEntityInProlog(xxePayload))
        assertThrows(SAXException::class.java) {
            OfficeXmlUtils.parseXml(xxePayload)
        }

        val zipFile = writeZip(
            "limits.zip",
            mapOf(
                "small.txt" to utf8("ok"),
                "big.txt" to ByteArray(2048) { 'A'.code.toByte() },
            ),
        )
        ZipFile(zipFile).use { zip ->
            assertNotNull(OfficeXmlUtils.safeReadEntryBytes(zip, "small.txt", 1024))
            assertNull(OfficeXmlUtils.safeReadEntryBytes(zip, "../etc/passwd", 1024))
            assertNull(OfficeXmlUtils.safeReadEntryBytes(zip, "word/../../etc/passwd", 1024))
            assertNull(OfficeXmlUtils.safeReadEntryBytes(zip, "big.txt", 512))
        }

        val dataUri = OfficeXmlUtils.imageDataUri("word/media/pic.png", tinyPngBytes)
        assertNotNull(dataUri)
        assertTrue(dataUri!!.startsWith("data:image/png;base64,"))
        assertNull(OfficeXmlUtils.imageDataUri("word/media/too_big.png", ByteArray(4 * 1024 * 1024 + 1)))
        assertNull(OfficeXmlUtils.imageDataUri("word/media/vector.emf", byteArrayOf(1, 2, 3)))

        val escaped = OfficeXmlUtils.escapeHtml("""<script>alert("x&y")</script>'""")
        assertFalse(escaped.contains("<script>"))
        assertTrue(escaped.contains("&lt;script&gt;"))
        assertTrue(escaped.contains("&amp;"))
        assertTrue(escaped.contains("&quot;"))
    }

    @Test
    fun docxConverterRendersHeadingsStylesListsMergedTableImageAndEscapesXss() {
        val documentXml = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"
                        xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"
                        xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
                        xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"
                        xmlns:pic="http://schemas.openxmlformats.org/drawingml/2006/picture">
              <w:body>
                <w:p>
                  <w:pPr><w:pStyle w:val="Heading1"/><w:jc w:val="center"/></w:pPr>
                  <w:r><w:t>项目总览</w:t></w:r>
                </w:p>
                <w:p>
                  <w:pPr><w:pStyle w:val="标题 2"/></w:pPr>
                  <w:r>
                    <w:rPr><w:b/><w:i/><w:u w:val="single"/><w:strike/><w:color w:val="FF3366"/><w:sz w:val="32"/></w:rPr>
                    <w:t>重点样式文本</w:t>
                  </w:r>
                </w:p>
                <w:p>
                  <w:pPr><w:numPr><w:ilvl w:val="0"/><w:numId w:val="1"/></w:numPr></w:pPr>
                  <w:r><w:t>无序列表项A</w:t></w:r>
                </w:p>
                <w:p>
                  <w:pPr><w:numPr><w:ilvl w:val="0"/><w:numId w:val="2"/></w:numPr></w:pPr>
                  <w:r><w:t>有序列表项1</w:t></w:r>
                </w:p>
                <w:tbl>
                  <w:tr>
                    <w:tc><w:tcPr><w:gridSpan w:val="2"/></w:tcPr><w:p><w:r><w:t>横向合并表头</w:t></w:r></w:p></w:tc>
                    <w:tc><w:tcPr><w:vMerge w:val="restart"/></w:tcPr><w:p><w:r><w:t>纵向合并列</w:t></w:r></w:p></w:tc>
                  </w:tr>
                  <w:tr>
                    <w:tc><w:p><w:r><w:t>左格</w:t></w:r></w:p></w:tc>
                    <w:tc><w:p><w:r><w:t>右格</w:t></w:r></w:p></w:tc>
                    <w:tc><w:tcPr><w:vMerge/></w:tcPr><w:p/></w:tc>
                  </w:tr>
                </w:tbl>
                <w:p>
                  <w:r>
                    <w:drawing>
                      <wp:inline>
                        <a:graphic>
                          <a:graphicData>
                            <pic:pic>
                              <pic:blipFill><a:blip r:embed="rIdImg1"/></pic:blipFill>
                            </pic:pic>
                          </a:graphicData>
                        </a:graphic>
                      </wp:inline>
                    </w:drawing>
                  </w:r>
                </w:p>
                <w:p>
                  <w:r><w:t>&lt;script&gt;alert(1)&lt;/script&gt;&lt;img src=x onerror=alert(2)&gt;</w:t></w:r>
                </w:p>
              </w:body>
            </w:document>
        """.trimIndent()

        val relsXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
              <Relationship Id="rIdImg1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/image" Target="media/tiny.png"/>
            </Relationships>
        """.trimIndent()

        val numberingXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <w:numbering xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
              <w:abstractNum w:abstractNumId="10">
                <w:lvl w:ilvl="0"><w:numFmt w:val="bullet"/></w:lvl>
              </w:abstractNum>
              <w:abstractNum w:abstractNumId="20">
                <w:lvl w:ilvl="0"><w:numFmt w:val="decimal"/></w:lvl>
              </w:abstractNum>
              <w:num w:numId="1"><w:abstractNumId w:val="10"/></w:num>
              <w:num w:numId="2"><w:abstractNumId w:val="20"/></w:num>
            </w:numbering>
        """.trimIndent()

        val docx = writeZip(
            "sample.docx",
            mapOf(
                "word/document.xml" to utf8(documentXml),
                "word/_rels/document.xml.rels" to utf8(relsXml),
                "word/numbering.xml" to utf8(numberingXml),
                "word/media/tiny.png" to tinyPngBytes,
            ),
        )

        val res = DocxToHtmlConverter.convert(docx, darkTheme = false)
        assertTrue(res.isSuccess)
        val converted = res.getOrThrow()
        assertFalse(converted.truncated)
        val html = converted.html
        assertTrue(html.contains("<h1"))
        assertTrue(html.contains("项目总览"))
        assertTrue(html.contains("<h2"))
        assertTrue(html.contains("text-align:center"))
        assertTrue(html.contains("FF3366", ignoreCase = true))
        assertTrue(html.contains("16pt") || html.contains("16.0pt"))
        assertTrue(html.contains("<ul>"))
        assertTrue(html.contains("<ol>"))
        assertTrue(html.contains("无序列表项A"))
        assertTrue(html.contains("有序列表项1"))
        assertTrue(html.contains("colspan=\"2\""))
        assertTrue(html.contains("rowspan=\"2\""))
        assertTrue(html.contains("data:image/png;base64,"))
        assertTrue(html.contains("&lt;script&gt;alert(1)&lt;/script&gt;"))
        assertFalse("DOCX static HTML must contain zero script tags", html.contains("<script", ignoreCase = true))
    }

    @Test
    fun docxConverterRejectsXxePayloadAndHandlesCorruptZipSafely() {
        val xxeDocx = writeZip(
            "xxe.docx",
            mapOf(
                "word/document.xml" to utf8(
                    """<?xml version="1.0"?>
                       <!DOCTYPE foo [<!ENTITY xxe SYSTEM "file:///etc/passwd">]>
                       <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                         <w:body><w:p><w:r><w:t>&xxe;</w:t></w:r></w:p></w:body>
                       </w:document>
                    """.trimIndent(),
                ),
            ),
        )
        val xxeResult = DocxToHtmlConverter.convert(xxeDocx)
        assertTrue("XXE DOCX must be rejected", xxeResult.isFailure)
        assertTrue(xxeResult.exceptionOrNull()?.message?.isNotBlank() == true)

        val corrupt = tempFolder.newFile("corrupt.docx").apply { writeBytes(byteArrayOf(1, 2, 3, 4, 5)) }
        val corruptRes = DocxToHtmlConverter.convert(corrupt)
        assertTrue(corruptRes.isFailure)
        val errMsg = corruptRes.exceptionOrNull()?.message.orEmpty()
        assertTrue(errMsg.any { it.code in 0x4E00..0x9FFF })

        val corruptXlsx = tempFolder.newFile("corrupt.xlsx").apply { writeBytes(byteArrayOf(1, 2, 3, 4, 5)) }
        val corruptXlsxRes = SpreadsheetToHtmlConverter.convertXlsx(corruptXlsx)
        assertTrue(corruptXlsxRes.isFailure)
        val xlsxErrMsg = corruptXlsxRes.exceptionOrNull()?.message.orEmpty()
        assertTrue(xlsxErrMsg.any { it.code in 0x4E00..0x9FFF })
    }

    @Test
    fun xlsxConverterRendersSheetsOrderSharedRichStringsDatesMergesAndTabScript() {
        val workbookXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"
                      xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
              <sheets>
                <sheet name="财务汇总" sheetId="1" r:id="rIdSheet1"/>
                <sheet name="明细表" sheetId="2" r:id="rIdSheet2"/>
              </sheets>
            </workbook>
        """.trimIndent()

        val relsXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
              <Relationship Id="rIdSheet1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>
              <Relationship Id="rIdSheet2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="/xl/worksheets/sheet2.xml"/>
            </Relationships>
        """.trimIndent()

        val sharedStringsXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" count="3" uniqueCount="3">
              <si><t>标题合并</t></si>
              <si><r><t>富文本</t></r><r><t>拼接</t></r></si>
              <si><t>&lt;script&gt;alert('xss')&lt;/script&gt;</t></si>
            </sst>
        """.trimIndent()

        val stylesXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
              <numFmts count="1">
                <numFmt numFmtId="164" formatCode="yyyy-mm-dd"/>
              </numFmts>
              <cellXfs count="3">
                <xf numFmtId="0"/>
                <xf numFmtId="14"/>
                <xf numFmtId="164"/>
              </cellXfs>
            </styleSheet>
        """.trimIndent()

        val sheet1Xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
              <sheetData>
                <row r="1">
                  <c r="A1" t="s"><v>0</v></c>
                </row>
                <row r="2">
                  <c r="A2" t="s"><v>1</v></c>
                  <c r="B2" s="1"><v>44927</v></c>
                  <c r="C2" t="inlineStr"><is><t>内联文本</t></is></c>
                  <c r="D2" t="s"><v>2</v></c>
                </row>
                <row r="3">
                  <c r="A3" t="b"><v>1</v></c>
                  <c r="B3" s="2"><v>45292</v></c>
                  <c r="C3"><f>1+2</f><v>3</v></c>
                </row>
              </sheetData>
              <mergeCells count="1">
                <mergeCell ref="A1:B1"/>
              </mergeCells>
            </worksheet>
        """.trimIndent()

        val sheet2Xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
              <sheetData>
                <row r="1">
                  <c r="A1" t="inlineStr"><is><t>第二表内容</t></is></c>
                </row>
              </sheetData>
            </worksheet>
        """.trimIndent()

        val xlsx = writeZip(
            "budget.xlsx",
            mapOf(
                "xl/workbook.xml" to utf8(workbookXml),
                "xl/_rels/workbook.xml.rels" to utf8(relsXml),
                "xl/sharedStrings.xml" to utf8(sharedStringsXml),
                "xl/styles.xml" to utf8(stylesXml),
                "xl/worksheets/sheet1.xml" to utf8(sheet1Xml),
                "xl/worksheets/sheet2.xml" to utf8(sheet2Xml),
            ),
        )

        val res = SpreadsheetToHtmlConverter.convertXlsx(xlsx, darkTheme = true)
        assertTrue(res.isSuccess)
        val html = res.getOrThrow().html
        assertFalse(res.getOrThrow().truncated)
        val idx1 = html.indexOf("财务汇总")
        val idx2 = html.indexOf("明细表")
        assertTrue(idx1 >= 0 && idx2 > idx1)
        assertTrue(html.contains("标题合并"))
        assertTrue(html.contains("colspan=\"2\""))
        assertTrue(html.contains("富文本拼接"))
        assertTrue(html.contains("2023-01-01"))
        assertTrue(html.contains("2024-01-01"))
        assertTrue(html.contains("内联文本"))
        assertTrue(html.contains("TRUE"))
        assertTrue(html.contains("第二表内容"))
        assertTrue(html.contains("&lt;script&gt;alert(&#39;xss&#39;)&lt;/script&gt;") || html.contains("&lt;script&gt;"))
        assertFalse(html.contains("<script>alert"))
        assertTrue(html.contains("<script>"))
    }

    @Test
    fun csvConverterHandlesRfc4180QuotesNewlinesBomTsvAndRowLimitTruncation() {
        val csvContent = "\uFEFF" +
            "Name,Note,Payload\r\n" +
            "\"Alice, Bob\",\"He said \"\"Hello\"\"\nNext line\",\"<script>evil()</script>\"\r\n" +
            "Carol,Plain,42"
        val csvFile = tempFolder.newFile("data.csv").apply { writeText(csvContent, StandardCharsets.UTF_8) }

        val res = SpreadsheetToHtmlConverter.convertCsv(csvFile, darkTheme = false)
        assertTrue(res.isSuccess)
        val converted = res.getOrThrow()
        assertFalse(converted.truncated)
        val html = converted.html
        assertTrue(html.contains(".sheet-panel .table-wrap { margin: 0; overflow-x: auto; }"))
        assertFalse(html.contains("max-height: calc(100vh - 76px)"))
        assertTrue(html.contains("Alice, Bob"))
        assertTrue(html.contains("He said &quot;Hello&quot;"))
        assertTrue(html.contains("Next line"))
        assertTrue(html.contains("&lt;script&gt;evil()&lt;/script&gt;"))
        assertFalse(html.contains("<script", ignoreCase = true))

        val missingCsv = SpreadsheetToHtmlConverter.convertCsv(File(tempFolder.root, "missing.csv"))
        assertTrue(missingCsv.isFailure)
        assertEquals("无法打开表格文件：文件不存在", missingCsv.exceptionOrNull()?.message)

        val tsvFile = tempFolder.newFile("data.tsv").apply { writeText("ColA\tColB\n10\t20", StandardCharsets.UTF_8) }
        val tsvRes = SpreadsheetToHtmlConverter.convertCsv(tsvFile, delimiter = '\t')
        assertTrue(tsvRes.isSuccess)
        assertTrue(tsvRes.getOrThrow().html.contains("ColA"))
        assertTrue(tsvRes.getOrThrow().html.contains("ColB"))

        val bigCsv = tempFolder.newFile("big.csv")
        bigCsv.bufferedWriter(StandardCharsets.UTF_8).use { writer ->
            writer.write("id,value\n")
            for (i in 1..5050) {
                writer.write("$i,row_$i\n")
            }
        }
        val bigRes = SpreadsheetToHtmlConverter.convertCsv(bigCsv)
        assertTrue(bigRes.isSuccess)
        val bigConverted = bigRes.getOrThrow()
        assertTrue(bigConverted.truncated)
        assertTrue(bigConverted.html.contains("截断"))
        assertFalse(bigConverted.html.contains("row_5049"))
    }

    @Test
    fun pptxConverterRendersSlidesAspectRatioOrderTablesImagesAndSpeakerNotes() {
        val presentationXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <p:presentation xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main"
                            xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
              <p:sldIdLst>
                <p:sldId id="256" r:id="rIdFirst"/>
                <p:sldId id="257" r:id="rIdSecond"/>
              </p:sldIdLst>
              <p:sldSz cx="12192000" cy="6858000"/>
            </p:presentation>
        """.trimIndent()

        val presRelsXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
              <Relationship Id="rIdSecond" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slide" Target="slides/slide1.xml"/>
              <Relationship Id="rIdFirst" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slide" Target="slides/slide2.xml"/>
            </Relationships>
        """.trimIndent()

        val slide2Xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <p:sld xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main"
                   xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"
                   xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
              <p:cSld>
                <p:spTree>
                  <p:sp>
                    <p:nvSpPr><p:cNvPr id="2" name="Title"/><p:cNvSpPr/><p:nvPr><p:ph type="title"/></p:nvPr></p:nvSpPr>
                    <p:txBody><a:p><a:r><a:t>首页标题 &lt;script&gt;pwn()&lt;/script&gt;</a:t></a:r></a:p></p:txBody>
                  </p:sp>
                  <p:sp>
                    <p:nvSpPr><p:cNvPr id="3" name="Body"/><p:cNvSpPr/><p:nvPr><p:ph type="body"/></p:nvPr></p:nvSpPr>
                    <p:txBody>
                      <a:p><a:pPr><a:buChar char="•"/></a:pPr><a:r><a:t>要点一</a:t></a:r></a:p>
                    </p:txBody>
                  </p:sp>
                  <p:pic>
                    <p:blipFill><a:blip r:embed="rIdPic"/></p:blipFill>
                  </p:pic>
                  <p:graphicFrame>
                    <a:graphic>
                      <a:graphicData>
                        <a:tbl>
                          <a:tr>
                            <a:tc gridSpan="2"><a:txBody><a:p><a:r><a:t>跨列演示表</a:t></a:r></a:p></a:txBody></a:tc>
                            <a:tc hMerge="1"><a:txBody><a:p/></a:txBody></a:tc>
                          </a:tr>
                        </a:tbl>
                      </a:graphicData>
                    </a:graphic>
                  </p:graphicFrame>
                </p:spTree>
              </p:cSld>
            </p:sld>
        """.trimIndent()

        val slide2RelsXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
              <Relationship Id="rIdPic" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/image" Target="../media/pic.png"/>
              <Relationship Id="rIdNotes" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/notesSlide" Target="../notesSlides/notesSlide1.xml"/>
            </Relationships>
        """.trimIndent()

        val notesSlideXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <p:notes xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main"
                     xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
              <p:cSld>
                <p:spTree>
                  <p:sp>
                    <p:nvSpPr><p:cNvPr id="2" name="Notes"/><p:cNvSpPr/><p:nvPr><p:ph type="body"/></p:nvPr></p:nvSpPr>
                    <p:txBody><a:p><a:r><a:t>讲者备注内容 &lt;img src=x onerror=alert(1)&gt;</a:t></a:r></a:p></p:txBody>
                  </p:sp>
                </p:spTree>
              </p:cSld>
            </p:notes>
        """.trimIndent()

        val slide1Xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <p:sld xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main"
                   xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
              <p:cSld>
                <p:spTree>
                  <p:sp>
                    <p:nvSpPr><p:cNvPr id="2" name="Title"/><p:cNvSpPr/><p:nvPr><p:ph type="title"/></p:nvPr></p:nvSpPr>
                    <p:txBody><a:p><a:r><a:t>第二页标题</a:t></a:r></a:p></p:txBody>
                  </p:sp>
                </p:spTree>
              </p:cSld>
            </p:sld>
        """.trimIndent()

        val pptx = writeZip(
            "deck.pptx",
            mapOf(
                "ppt/presentation.xml" to utf8(presentationXml),
                "ppt/_rels/presentation.xml.rels" to utf8(presRelsXml),
                "ppt/slides/slide1.xml" to utf8(slide1Xml),
                "ppt/slides/slide2.xml" to utf8(slide2Xml),
                "ppt/slides/_rels/slide2.xml.rels" to utf8(slide2RelsXml),
                "ppt/notesSlides/notesSlide1.xml" to utf8(notesSlideXml),
                "ppt/media/pic.png" to tinyPngBytes,
            ),
        )

        val res = PptxToHtmlConverter.convert(pptx, darkTheme = false)
        assertTrue(res.isSuccess)
        val converted = res.getOrThrow()
        assertFalse(converted.truncated)
        val html = converted.html
        assertTrue(html.contains("aspect-ratio"))
        assertTrue(html.contains("1 / 2"))
        assertTrue(html.contains("2 / 2"))
        // Verify slide order respects sldIdLst (rIdFirst -> slide2 before rIdSecond -> slide1)
        val firstTitlePos = html.indexOf("首页标题")
        val secondTitlePos = html.indexOf("第二页标题")
        assertTrue(firstTitlePos >= 0 && secondTitlePos > firstTitlePos)
        assertTrue(html.contains("要点一"))
        assertTrue(html.contains("<li>"))
        assertTrue(html.contains("colspan=\"2\""))
        assertTrue(html.contains("data:image/png;base64,"))
        assertTrue(html.contains("<details"))
        assertTrue(html.contains("讲者备注内容"))
        assertTrue(html.contains("&lt;script&gt;pwn()&lt;/script&gt;"))
        assertFalse("PPTX static HTML must contain zero script tags", html.contains("<script", ignoreCase = true))

        val corrupt = tempFolder.newFile("corrupt.pptx").apply { writeText("not a zip") }
        assertTrue(PptxToHtmlConverter.convert(corrupt).isFailure)
    }

    @Test
    fun xlsxHandlesSingleRowMergedHeaderAndSheetCountLimitTruncation() {
        val sheetsXml = (1..35).joinToString("") { idx ->
            """<sheet name="S$idx" sheetId="$idx" r:id="rId$idx"/>"""
        }
        val relsXml = (1..35).joinToString("") { idx ->
            """<Relationship Id="rId$idx" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>"""
        }
        val singleRowSheet = """
            <?xml version="1.0" encoding="UTF-8"?>
            <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
              <sheetData>
                <row r="1">
                  <c r="A1" t="inlineStr"><is><t>单行跨三列</t></is></c>
                </row>
              </sheetData>
              <mergeCells count="1"><mergeCell ref="A1:C1"/></mergeCells>
            </worksheet>
        """.trimIndent()
        val xlsx = writeZip(
            "many_sheets.xlsx",
            mapOf(
                "xl/workbook.xml" to utf8(
                    """<?xml version="1.0" encoding="UTF-8"?>
                       <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"
                                 xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
                         <sheets>$sheetsXml</sheets>
                       </workbook>
                    """.trimIndent(),
                ),
                "xl/_rels/workbook.xml.rels" to utf8(
                    """<?xml version="1.0" encoding="UTF-8"?>
                       <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">$relsXml</Relationships>
                    """.trimIndent(),
                ),
                "xl/worksheets/sheet1.xml" to utf8(singleRowSheet),
            ),
        )
        val res = SpreadsheetToHtmlConverter.convertXlsx(xlsx)
        assertTrue(res.isSuccess)
        val converted = res.getOrThrow()
        assertTrue(converted.truncated)
        assertTrue(converted.html.contains("colspan=\"3\""))
        assertTrue(converted.html.contains("data-sheet=\"29\""))
        assertFalse(converted.html.contains("data-sheet=\"30\""))
        assertTrue(converted.html.contains("截断"))
    }

    @Test
    fun pptxEnforces120SlideLimitAndDocxEnforcesImageLimitAndUtf16Xxe() {
        val sldIds = (1..125).joinToString("") { idx ->
            """<p:sldId id="${255 + idx}" r:id="rId$idx"/>"""
        }
        val presRels = (1..125).joinToString("") { idx ->
            """<Relationship Id="rId$idx" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slide" Target="slides/slide1.xml"/>"""
        }
        val pptx = writeZip(
            "long_deck.pptx",
            mapOf(
                "ppt/presentation.xml" to utf8(
                    """<?xml version="1.0" encoding="UTF-8"?>
                       <p:presentation xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main"
                                       xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
                         <p:sldIdLst>$sldIds</p:sldIdLst>
                         <p:sldSz cx="9144000" cy="6858000"/>
                       </p:presentation>
                    """.trimIndent(),
                ),
                "ppt/_rels/presentation.xml.rels" to utf8(
                    """<?xml version="1.0" encoding="UTF-8"?>
                       <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">$presRels</Relationships>
                    """.trimIndent(),
                ),
                "ppt/slides/slide1.xml" to utf8(
                    """<?xml version="1.0" encoding="UTF-8"?>
                       <p:sld xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main"
                              xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
                         <p:cSld><p:spTree><p:sp>
                           <p:nvSpPr><p:cNvPr id="2" name="T"/><p:cNvSpPr/><p:nvPr><p:ph type="title"/></p:nvPr></p:nvSpPr>
                           <p:txBody><a:p><a:r><a:t>页内容</a:t></a:r></a:p></p:txBody>
                         </p:sp></p:spTree></p:cSld>
                       </p:sld>
                    """.trimIndent(),
                ),
            ),
        )
        val pptRes = PptxToHtmlConverter.convert(pptx)
        assertTrue(pptRes.isSuccess)
        val pptConverted = pptRes.getOrThrow()
        assertTrue(pptConverted.truncated)
        assertTrue(pptConverted.html.contains("4 / 3"))
        assertTrue(pptConverted.html.contains("120 / 120"))
        assertFalse(pptConverted.html.contains("121 /"))

        val bigImgDocx = writeZip(
            "big_img.docx",
            mapOf(
                "word/document.xml" to utf8(
                    """<?xml version="1.0" encoding="UTF-8"?>
                       <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"
                                   xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"
                                   xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
                         <w:body><w:p><w:r><w:drawing><a:blip r:embed="rIdBig"/></w:drawing></w:r></w:p></w:body>
                       </w:document>
                    """.trimIndent(),
                ),
                "word/_rels/document.xml.rels" to utf8(
                    """<?xml version="1.0" encoding="UTF-8"?>
                       <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                         <Relationship Id="rIdBig" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/image" Target="media/huge.png"/>
                       </Relationships>
                    """.trimIndent(),
                ),
                "word/media/huge.png" to ByteArray(4 * 1024 * 1024 + 10),
            ),
        )
        val imgRes = DocxToHtmlConverter.convert(bigImgDocx)
        assertTrue(imgRes.isSuccess)
        assertTrue(imgRes.getOrThrow().truncated)
        assertFalse(imgRes.getOrThrow().html.contains("data:image/png"))

        val utf16Xxe = ByteArrayOutputStream().apply {
            write(byteArrayOf(0xFE.toByte(), 0xFF.toByte()))
            write(
                """<?xml version="1.0" encoding="UTF-16"?>
                   <!DOCTYPE foo [<!ENTITY xxe SYSTEM "file:///etc/passwd">]>
                   <root>&xxe;</root>
                """.trimIndent().toByteArray(StandardCharsets.UTF_16BE),
            )
        }.toByteArray()
        assertTrue(OfficeXmlUtils.hasDtdOrEntityInProlog(utf16Xxe))
        assertThrows(SAXException::class.java) {
            OfficeXmlUtils.parseXml(utf16Xxe)
        }
    }

    @Test
    fun prologXxeGuardDetectsBomlessUtf16Utf32LargeCommentAndUnclosedProlog() {
        val xxeXml = """<?xml version="1.0"?><!DOCTYPE foo [<!ENTITY xxe SYSTEM "file:///etc/passwd">]><root>&xxe;</root>"""

        val bomlessBe = xxeXml.toByteArray(StandardCharsets.UTF_16BE)
        assertTrue("BOMless UTF-16BE XXE must be detected in prolog", OfficeXmlUtils.hasDtdOrEntityInProlog(bomlessBe))
        assertThrows(SAXException::class.java) { OfficeXmlUtils.parseXml(bomlessBe) }

        val bomlessLe = xxeXml.toByteArray(StandardCharsets.UTF_16LE)
        assertTrue("BOMless UTF-16LE XXE must be detected in prolog", OfficeXmlUtils.hasDtdOrEntityInProlog(bomlessLe))
        assertThrows(SAXException::class.java) { OfficeXmlUtils.parseXml(bomlessLe) }

        val bomlessUtf32Be = xxeXml.toByteArray(Charset.forName("UTF-32BE"))
        assertTrue("BOMless UTF-32BE XXE must be detected in prolog", OfficeXmlUtils.hasDtdOrEntityInProlog(bomlessUtf32Be))
        assertThrows(SAXException::class.java) { OfficeXmlUtils.parseXml(bomlessUtf32Be) }

        val bomlessUtf32Le = xxeXml.toByteArray(Charset.forName("UTF-32LE"))
        assertTrue("BOMless UTF-32LE XXE must be detected in prolog", OfficeXmlUtils.hasDtdOrEntityInProlog(bomlessUtf32Le))
        assertThrows(SAXException::class.java) { OfficeXmlUtils.parseXml(bomlessUtf32Le) }

        val largeCommentXxe = utf8(
            "<?xml version=\"1.0\"?><!--" + "x".repeat(70_000) + "--><!DOCTYPE foo [<!ENTITY xxe SYSTEM \"file:///etc/passwd\">]><root/>",
        )
        assertTrue("XXE after >64KB prolog comment must be detected", OfficeXmlUtils.hasDtdOrEntityInProlog(largeCommentXxe))
        assertThrows(SAXException::class.java) { OfficeXmlUtils.parseXml(largeCommentXxe) }

        val unclosedComment = utf8("<?xml version=\"1.0\"?><!-- unclosed comment <root/>")
        assertTrue("Unclosed prolog comment must be rejected", OfficeXmlUtils.hasDtdOrEntityInProlog(unclosedComment))

        val cleanLargeComment = utf8(
            "<?xml version=\"1.0\"?><!--" + "y".repeat(70_000) + "--><root>safe</root>",
        )
        assertFalse("Safe XML after >64KB prolog comment must be allowed", OfficeXmlUtils.hasDtdOrEntityInProlog(cleanLargeComment))
    }

    @Test
    fun docxTableHaltsWithoutPhantomRowsAtBlockLimitAndSkipsCellShadingInDarkTheme() {
        val rowsXml = StringBuilder()
        for (i in 1..5_005) {
            rowsXml.append("<w:tr><w:tc><w:p><w:r><w:t>行_$i</w:t></w:r></w:p></w:tc><w:tc><w:p><w:r><w:t>值_$i</w:t></w:r></w:p></w:tc></w:tr>")
        }
        val hugeTableDocx = writeZip(
            "huge_table.docx",
            mapOf(
                "word/document.xml" to utf8(
                    """<?xml version="1.0" encoding="UTF-8"?>
                       <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                         <w:body><w:tbl>$rowsXml</w:tbl></w:body>
                       </w:document>
                    """.trimIndent(),
                ),
            ),
        )
        val hugeRes = DocxToHtmlConverter.convert(hugeTableDocx)
        assertTrue(hugeRes.isSuccess)
        val hugeConverted = hugeRes.getOrThrow()
        assertTrue(hugeConverted.truncated)
        assertFalse("Must not emit phantom &nbsp; cells for truncated trailing rows", hugeConverted.html.contains("<td>&nbsp;</td>"))
        assertFalse(hugeConverted.html.contains("行_5005"))

        val emptyCellRows = "<w:tr><w:tc/></w:tr>".repeat(10_500)
        val emptyTableDocx = writeZip(
            "empty_huge_table.docx",
            mapOf(
                "word/document.xml" to utf8(
                    """<?xml version="1.0" encoding="UTF-8"?>
                       <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                         <w:body><w:tbl>$emptyCellRows</w:tbl></w:body>
                       </w:document>
                    """.trimIndent(),
                ),
            ),
        )
        val emptyRes = DocxToHtmlConverter.convert(emptyTableDocx)
        assertTrue(emptyRes.isSuccess)
        assertTrue("Empty <w:tc/> table exceeding MAX_BODY_BLOCKS must truncate", emptyRes.getOrThrow().truncated)

        val shadedDocx = writeZip(
            "shaded_table.docx",
            mapOf(
                "word/document.xml" to utf8(
                    """<?xml version="1.0" encoding="UTF-8"?>
                       <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                         <w:body>
                           <w:tbl>
                             <w:tr>
                               <w:tc>
                                 <w:tcPr><w:shd w:val="clear" w:fill="FFF2CC"/></w:tcPr>
                                 <w:p><w:r><w:t>浅黄底色单元格</w:t></w:r></w:p>
                               </w:tc>
                             </w:tr>
                           </w:tbl>
                         </w:body>
                       </w:document>
                    """.trimIndent(),
                ),
            ),
        )
        val lightRes = DocxToHtmlConverter.convert(shadedDocx, darkTheme = false).getOrThrow()
        assertTrue(lightRes.html.contains("background-color:#FFF2CC"))

        val darkRes = DocxToHtmlConverter.convert(shadedDocx, darkTheme = true).getOrThrow()
        assertFalse("Dark theme must not render light pastel cell fill behind light text", darkRes.html.contains("FFF2CC", ignoreCase = true))
    }

    @Test
    fun xlsxAndPptxResolveNonRRelationshipPrefixesSuchAsNs0Id() {
        val xlsxNs0 = writeZip(
            "ns0_sheet.xlsx",
            mapOf(
                "xl/workbook.xml" to utf8(
                    """<?xml version="1.0" encoding="UTF-8"?>
                       <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"
                                 xmlns:ns0="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
                         <sheets>
                           <sheet name="自定义前缀表" id="99" sheetId="1" ns0:id="rIdSheetOnly"/>
                         </sheets>
                       </workbook>
                    """.trimIndent(),
                ),
                "xl/_rels/workbook.xml.rels" to utf8(
                    """<?xml version="1.0" encoding="UTF-8"?>
                       <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                         <Relationship Id="rIdSheetOnly" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>
                       </Relationships>
                    """.trimIndent(),
                ),
                "xl/worksheets/sheet1.xml" to utf8(
                    """<?xml version="1.0" encoding="UTF-8"?>
                       <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                         <sheetData><row r="1"><c r="A1" t="inlineStr"><is><t>ns0解析成功</t></is></c></row></sheetData>
                       </worksheet>
                    """.trimIndent(),
                ),
            ),
        )
        val xlsxRes = SpreadsheetToHtmlConverter.convertXlsx(xlsxNs0)
        assertTrue(xlsxRes.isSuccess)
        assertTrue(xlsxRes.getOrThrow().html.contains("ns0解析成功"))

        val pptxNs0 = writeZip(
            "ns0_deck.pptx",
            mapOf(
                "ppt/presentation.xml" to utf8(
                    """<?xml version="1.0" encoding="UTF-8"?>
                       <p:presentation xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main"
                                       xmlns:ns0="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
                         <p:sldIdLst>
                           <p:sldId id="256" ns0:id="rIdSlideOnly"/>
                         </p:sldIdLst>
                         <p:sldSz cx="12192000" cy="6858000"/>
                       </p:presentation>
                    """.trimIndent(),
                ),
                "ppt/_rels/presentation.xml.rels" to utf8(
                    """<?xml version="1.0" encoding="UTF-8"?>
                       <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                         <Relationship Id="rIdSlideOnly" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slide" Target="slides/slide1.xml"/>
                       </Relationships>
                    """.trimIndent(),
                ),
                "ppt/slides/slide1.xml" to utf8(
                    """<?xml version="1.0" encoding="UTF-8"?>
                       <p:sld xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main"
                              xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
                         <p:cSld><p:spTree><p:sp>
                           <p:nvSpPr><p:cNvPr id="2" name="Title"/><p:cNvSpPr/><p:nvPr><p:ph type="title"/></p:nvPr></p:nvSpPr>
                           <p:txBody><a:p><a:r><a:t>PPT自定义前缀成功</a:t></a:r></a:p></p:txBody>
                         </p:sp></p:spTree></p:cSld>
                       </p:sld>
                    """.trimIndent(),
                ),
            ),
        )
        val pptxRes = PptxToHtmlConverter.convert(pptxNs0)
        assertTrue(pptxRes.isSuccess)
        assertTrue(pptxRes.getOrThrow().html.contains("PPT自定义前缀成功"))
    }
}
