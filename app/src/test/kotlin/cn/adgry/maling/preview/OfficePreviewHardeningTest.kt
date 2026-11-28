package cn.adgry.maling.preview

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class OfficePreviewHardeningTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun writeZip(name: String, entries: Map<String, String>): File {
        val file = File(tempFolder.root, name)
        ZipOutputStream(FileOutputStream(file)).use { zos ->
            for ((path, content) in entries) {
                zos.putNextEntry(ZipEntry(path))
                zos.write(content.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
        }
        return file
    }

    @Test
    fun officeXmlUtils_sharedMobileCss_emitsClaudeParchmentCharcoalAndAmoledTokens() {
        val lightCss = OfficeXmlUtils.sharedMobileCss(darkTheme = false, amoled = false)
        assertTrue(lightCss.contains("#FAF9F5"))
        assertTrue(lightCss.contains("#FFFFFF"))
        assertTrue(lightCss.contains("#E5E1D6"))
        assertTrue(lightCss.contains("#B85635"))
        assertTrue(lightCss.contains("#141413"))
        assertTrue(lightCss.contains("line-height: 1.72"))
        assertTrue(lightCss.contains("Georgia"))

        val darkCss = OfficeXmlUtils.sharedMobileCss(darkTheme = true, amoled = false)
        assertTrue(darkCss.contains("#262624"))
        assertTrue(darkCss.contains("#2F2E2B"))
        assertTrue(darkCss.contains("#3E3D3A"))
        assertTrue(darkCss.contains("#D97757"))
        assertTrue(darkCss.contains("#ECEBE6"))

        val amoledCss = OfficeXmlUtils.sharedMobileCss(darkTheme = true, amoled = true)
        assertTrue(amoledCss.contains("#000000"))
        assertTrue(amoledCss.contains("#121210"))
        assertTrue(amoledCss.contains("#292826"))
        assertTrue(amoledCss.contains("#D97757"))
    }

    @Test
    fun xlsx_fullColumnMergeOomGuard_boundsRowsAndMarksTruncated() {
        val xlsx = writeZip(
            "sparse_merge.xlsx",
            mapOf(
                "xl/workbook.xml" to """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"
                              xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
                      <sheets>
                        <sheet name="Sparse" sheetId="1" r:id="rId1"/>
                      </sheets>
                    </workbook>
                """.trimIndent(),
                "xl/_rels/workbook.xml.rels" to """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                      <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>
                    </Relationships>
                """.trimIndent(),
                "xl/worksheets/sheet1.xml" to """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                      <sheetData>
                        <row r="1"><c r="A1" t="inlineStr"><is><t>Header</t></is></c><c r="B1" t="inlineStr"><is><t>Value</t></is></c></row>
                        <row r="2"><c r="B2"><v>42</v></c></row>
                        <row r="3"><c r="B3"><v>99</v></c></row>
                      </sheetData>
                      <mergeCells count="1">
                        <mergeCell ref="A1:A1048576"/>
                      </mergeCells>
                    </worksheet>
                """.trimIndent(),
            ),
        )

        val converted = SpreadsheetToHtmlConverter.convertXlsx(xlsx, darkTheme = true, amoled = true).getOrThrow()
        assertTrue("Sparse full-column merge should mark truncated", converted.truncated)
        val rowTagCount = Regex("<tr[ >]").findAll(converted.html).count()
        assertTrue("Row count must be clamped near populated bounds (was $rowTagCount)", rowTagCount <= 30)
        assertTrue(converted.html.contains("Header"))
        assertTrue(converted.html.contains("99"))
        assertTrue(converted.html.contains("#000000"))
    }

    @Test
    fun xlsx_formulaFallbackDateRegexStickyPaneAndSearchToolbar() {
        val xlsx = writeZip(
            "formula_and_dates.xlsx",
            mapOf(
                "xl/workbook.xml" to """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"
                              xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
                      <sheets>
                        <sheet name="Budget" sheetId="1" r:id="rId1"/>
                      </sheets>
                    </workbook>
                """.trimIndent(),
                "xl/_rels/workbook.xml.rels" to """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                      <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>
                    </Relationships>
                """.trimIndent(),
                "xl/styles.xml" to """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                      <numFmts count="3">
                        <numFmt numFmtId="164" formatCode="#,##0|0"/>
                        <numFmt numFmtId="165" formatCode="yyyy年m月d日"/>
                        <numFmt numFmtId="166" formatCode="m/d"/>
                      </numFmts>
                      <cellXfs count="4">
                        <xf numFmtId="0"/>
                        <xf numFmtId="164"/>
                        <xf numFmtId="165"/>
                        <xf numFmtId="166"/>
                      </cellXfs>
                    </styleSheet>
                """.trimIndent(),
                "xl/worksheets/sheet1.xml" to """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                      <sheetData>
                        <row r="1">
                          <c r="A1" t="inlineStr"><is><t>Item</t></is></c>
                          <c r="B1" t="inlineStr"><is><t>Formula</t></is></c>
                          <c r="C1" t="inlineStr"><is><t>PipeNum</t></is></c>
                          <c r="D1" t="inlineStr"><is><t>CnDate</t></is></c>
                          <c r="E1" t="inlineStr"><is><t>ShortDate</t></is></c>
                        </row>
                        <row r="2">
                          <c r="A2" t="inlineStr"><is><t>Total</t></is></c>
                          <c r="B2"><f>A2*B2</f></c>
                          <c r="C2" s="1"><v>44927</v></c>
                          <c r="D2" s="2"><v>44927</v></c>
                          <c r="E2" s="3"><v>45292</v></c>
                        </row>
                      </sheetData>
                    </worksheet>
                """.trimIndent(),
            ),
        )

        val converted = SpreadsheetToHtmlConverter.convertXlsx(xlsx, darkTheme = false).getOrThrow()
        val html = converted.html
        assertTrue("Formula without <v> must fall back to =A2*B2", html.contains("=A2*B2"))
        assertTrue("Non-date format containing '|' must remain plain number 44927", html.contains("<td>44927</td>"))
        assertTrue("Chinese date format must render ISO date 2023-01-01", html.contains("<td>2023-01-01</td>"))
        assertTrue("Short m/d date format must render ISO date 2024-01-01", html.contains("<td>2024-01-01</td>"))
        assertTrue(html.contains("max-height: calc(100vh - 110px)"))
        assertTrue(html.contains("th.row-num"))
        assertTrue(html.contains("sheet-search-input"))
        assertTrue(html.contains(".sheet-panel .table-wrap { margin: 0; overflow-x: auto; }"))
    }

    @Test
    fun docx_rendersTextBoxContentOnceTitleStyleAndAmoled() {
        val docx = writeZip(
            "resume_textbox.docx",
            mapOf(
                "word/styles.xml" to """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <w:styles xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                      <w:style w:type="paragraph" w:styleId="CustomTitleId">
                        <w:name w:val="Title"/>
                      </w:style>
                    </w:styles>
                """.trimIndent(),
                "word/document.xml" to """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"
                                xmlns:mc="http://schemas.openxmlformats.org/markup-compatibility/2006"
                                xmlns:wps="http://schemas.microsoft.com/office/word/2010/wordprocessingShape"
                                xmlns:v="urn:schemas-microsoft-com:vml">
                      <w:body>
                        <w:p>
                          <w:pPr><w:pStyle w:val="CustomTitleId"/></w:pPr>
                          <w:r><w:t>个人履历封面</w:t></w:r>
                        </w:p>
                        <w:p>
                          <w:r>
                            <w:drawing>
                              <mc:AlternateContent>
                                <mc:Choice Requires="wps">
                                  <wps:txbx>
                                    <w:txbxContent>
                                      <w:p><w:r><w:t>文本框核心亮点</w:t></w:r></w:p>
                                    </w:txbxContent>
                                  </wps:txbx>
                                </mc:Choice>
                                <mc:Fallback>
                                  <v:textbox>
                                    <w:txbxContent>
                                      <w:p><w:r><w:t>文本框核心亮点</w:t></w:r></w:p>
                                    </w:txbxContent>
                                  </v:textbox>
                                </mc:Fallback>
                              </mc:AlternateContent>
                            </w:drawing>
                          </w:r>
                        </w:p>
                      </w:body>
                    </w:document>
                """.trimIndent(),
            ),
        )

        val converted = DocxToHtmlConverter.convert(docx, darkTheme = true, amoled = true).getOrThrow()
        val html = converted.html
        assertTrue("Custom style with name='Title' must render as <h1>", html.contains("<h1>个人履历封面</h1>"))
        assertTrue("Text box wrapper must be emitted", html.contains("class=\"doc-textbox\""))
        assertEquals(
            "mc:Choice + mc:Fallback text box must render exactly once",
            1,
            Regex("文本框核心亮点").findAll(html).count(),
        )
        assertTrue(html.contains("#000000"))
        assertFalse(html.contains("<script", ignoreCase = true))
    }

    @Test
    fun pptx_supportsBooleanBoldItalicHyperlinksAndSlideTocAnchors() {
        val pptx = writeZip(
            "deck_hardened.pptx",
            mapOf(
                "ppt/presentation.xml" to """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <p:presentation xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main"
                                    xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
                      <p:sldIdLst>
                        <p:sldId id="256" r:id="rId1"/>
                        <p:sldId id="257" r:id="rId2"/>
                      </p:sldIdLst>
                      <p:sldSz cx="12192000" cy="6858000"/>
                    </p:presentation>
                """.trimIndent(),
                "ppt/_rels/presentation.xml.rels" to """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                      <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slide" Target="slides/slide1.xml"/>
                      <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slide" Target="slides/slide2.xml"/>
                    </Relationships>
                """.trimIndent(),
                "ppt/slides/_rels/slide1.xml.rels" to """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                      <Relationship Id="rLinkSafe" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/hyperlink" Target="https://example.com/docs" TargetMode="External"/>
                      <Relationship Id="rLinkBad" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/hyperlink" Target="javascript:alert(1)" TargetMode="External"/>
                    </Relationships>
                """.trimIndent(),
                "ppt/slides/slide1.xml" to """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <p:sld xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main"
                           xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"
                           xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
                      <p:cSld><p:spTree>
                        <p:sp>
                          <p:nvSpPr><p:nvPr><p:ph type="title"/></p:nvPr></p:nvSpPr>
                          <p:txBody><a:p><a:r><a:t>架构总览</a:t></a:r></a:p></p:txBody>
                        </p:sp>
                        <p:sp>
                          <p:nvSpPr><p:nvPr/></p:nvSpPr>
                          <p:txBody>
                            <a:p>
                              <a:r>
                                <a:rPr b="true" i="true"><a:hlinkClick r:id="rLinkSafe"/></a:rPr>
                                <a:t>官方文档</a:t>
                              </a:r>
                              <a:r>
                                <a:rPr><a:hlinkClick r:id="rLinkBad"/></a:rPr>
                                <a:t>危险链接</a:t>
                              </a:r>
                            </a:p>
                          </p:txBody>
                        </p:sp>
                      </p:spTree></p:cSld>
                    </p:sld>
                """.trimIndent(),
                "ppt/slides/slide2.xml" to """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <p:sld xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main"
                           xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
                      <p:cSld><p:spTree>
                        <p:sp>
                          <p:nvSpPr><p:nvPr><p:ph type="title"/></p:nvPr></p:nvSpPr>
                          <p:txBody><a:p><a:r><a:t>路线图</a:t></a:r></a:p></p:txBody>
                        </p:sp>
                      </p:spTree></p:cSld>
                    </p:sld>
                """.trimIndent(),
            ),
        )

        val converted = PptxToHtmlConverter.convert(pptx, darkTheme = true, amoled = false).getOrThrow()
        val html = converted.html
        assertTrue(html.contains("<strong>"))
        assertTrue(html.contains("<em>"))
        assertTrue(html.contains("<a href=\"https://example.com/docs\">"))
        assertFalse("javascript: hyperlink must be stripped", html.contains("javascript:alert"))
        assertTrue(html.contains("危险链接"))
        assertTrue(html.contains("<nav class=\"slide-toc\""))
        assertTrue(html.contains("href=\"#slide-1\""))
        assertTrue(html.contains("id=\"slide-1\""))
        assertTrue(html.contains("1 · 架构总览"))
        assertTrue(html.contains("href=\"#slide-2\""))
        assertTrue(html.contains("id=\"slide-2\""))
        assertTrue(html.contains("2 · 路线图"))
        assertTrue(html.contains("aspect-ratio: 16 / 9"))
        assertTrue(html.contains("#262624"))
        assertFalse("PPTX must contain zero script tags", html.contains("<script", ignoreCase = true))
    }
}
