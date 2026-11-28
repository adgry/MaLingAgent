package cn.adgry.maling.preview

import cn.adgry.maling.data.WorkspaceBatchHelper
import cn.adgry.maling.data.WorkspaceRepo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class WorkspaceProTest {

    // ============ Test Helpers ============

    private fun writeZip(file: File, entries: List<Pair<String, ByteArray>>) {
        ZipOutputStream(file.outputStream()).use { zos ->
            for ((name, bytes) in entries) {
                zos.putNextEntry(ZipEntry(name))
                if (!name.endsWith("/")) {
                    zos.write(bytes)
                }
                zos.closeEntry()
            }
        }
    }

    private data class TarSpec(
        val name: String,
        val data: ByteArray = ByteArray(0),
        val typeFlag: Char = '0',
        val linkName: String = "",
    )

    private fun buildPaxRecord(key: String, value: String): ByteArray {
        val body = " $key=$value\n".toByteArray(StandardCharsets.UTF_8)
        var totalLen = body.size + 1
        while (true) {
            val digits = totalLen.toString().length
            val candidate = digits + body.size
            if (candidate == totalLen) break
            totalLen = candidate
        }
        val prefix = totalLen.toString().toByteArray(StandardCharsets.US_ASCII)
        return prefix + body
    }

    private fun buildTarBytes(entries: List<TarSpec>): ByteArray {
        val out = ByteArrayOutputStream()
        for (spec in entries) {
            val header = ByteArray(512)
            fun putAscii(off: Int, len: Int, text: String) {
                val b = text.toByteArray(StandardCharsets.UTF_8)
                System.arraycopy(b, 0, header, off, minOf(b.size, len))
            }
            fun putOctal(off: Int, len: Int, value: Long) {
                val s = value.toString(8).padStart(len - 1, '0')
                putAscii(off, len - 1, s)
                header[off + len - 1] = 0
            }
            putAscii(0, 100, spec.name)
            putOctal(100, 8, if (spec.typeFlag == '5') 493L else 420L)
            putOctal(108, 8, 0L)
            putOctal(116, 8, 0L)
            putOctal(124, 12, spec.data.size.toLong())
            putOctal(136, 12, 1700000000L)
            for (i in 148 until 156) header[i] = ' '.code.toByte()
            header[156] = spec.typeFlag.code.toByte()
            if (spec.linkName.isNotEmpty()) putAscii(157, 100, spec.linkName)
            putAscii(257, 6, "ustar\u0000")
            putAscii(263, 2, "00")
            var chksum = 0L
            for (b in header) chksum += (b.toInt() and 0xFF)
            putOctal(148, 7, chksum)
            header[155] = ' '.code.toByte()
            out.write(header)
            if (spec.data.isNotEmpty()) {
                out.write(spec.data)
                val rem = spec.data.size % 512
                if (rem != 0) out.write(ByteArray(512 - rem))
            }
        }
        out.write(ByteArray(1024)) // EOF two zero blocks
        return out.toByteArray()
    }

    // ============ 1. ArchiveInspector: ZIP, TAR, TAR.GZ List / Peek / Extract ============

    @Test
    fun archiveInspectorListsPeeksAndExtractsZipTarAndTarGzCleanly() {
        val tmpDir = Files.createTempDirectory("maling_arch_ok").toFile()
        try {
            val wsRoot = File(tmpDir, "workspace").apply { mkdirs() }

            // 1. ZIP
            val zipFile = File(tmpDir, "bundle.zip")
            writeZip(
                zipFile,
                listOf(
                    "docs/" to ByteArray(0),
                    "docs/readme.md" to "# 你好 MaLingAgent\nLine 2".toByteArray(StandardCharsets.UTF_8),
                    "assets/icon.bin" to byteArrayOf(0x89.toByte(), 0x50, 0x00, 0x01, 0x02),
                ),
            )
            val zipList = ArchiveInspector.listEntries(zipFile).getOrThrow()
            assertEquals(ArchiveKind.ZIP, zipList.kind)
            assertEquals(3, zipList.entries.size)
            assertTrue("ZipFile central directory must report real uncompressed size", zipList.totalUncompressedBytes > 0L)

            val peekText = ArchiveInspector.peekTextEntry(zipFile, "docs/readme.md").getOrThrow()
            assertFalse(peekText.isBinary)
            assertEquals("# 你好 MaLingAgent\nLine 2", peekText.text)

            val peekBin = ArchiveInspector.peekTextEntry(zipFile, "assets/icon.bin").getOrThrow()
            assertTrue("Binary entry must be flagged isBinary", peekBin.isBinary)

            val extractedZip = ArchiveInspector.extractToWorkspaceSubdir(zipFile, wsRoot).getOrThrow()
            assertEquals("bundle_extracted", extractedZip.relativeDirName)
            assertEquals(2, extractedZip.extractedFiles)
            assertEquals(
                "# 你好 MaLingAgent\nLine 2",
                File(extractedZip.outputDir, "docs/readme.md").readText(StandardCharsets.UTF_8),
            )

            // 2. TAR & TAR.GZ
            val tarBytes = buildTarBytes(
                listOf(
                    TarSpec("src/", typeFlag = '5'),
                    TarSpec("src/hello.py", "print('中文tar')\n".toByteArray(StandardCharsets.UTF_8)),
                ),
            )
            val tarFile = File(tmpDir, "pkg.tar").apply { writeBytes(tarBytes) }
            val tgzFile = File(tmpDir, "pkg.tar.gz").apply {
                GZIPOutputStream(outputStream()).use { it.write(tarBytes) }
            }

            for ((arch, expectedKind) in listOf(tarFile to ArchiveKind.TAR, tgzFile to ArchiveKind.TAR_GZ)) {
                val listing = ArchiveInspector.listEntries(arch).getOrThrow()
                assertEquals(expectedKind, listing.kind)
                assertEquals(2, listing.entries.size)
                val peek = ArchiveInspector.peekTextEntry(arch, "src/hello.py").getOrThrow()
                assertEquals("print('中文tar')\n", peek.text)

                val outDir = File(tmpDir, "out_${expectedKind.name}")
                val ext = ArchiveInspector.extractToDirectory(arch, outDir).getOrThrow()
                assertEquals(1, ext.extractedFiles)
                assertEquals("print('中文tar')\n", File(outDir, "src/hello.py").readText(StandardCharsets.UTF_8))
            }
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun archiveInspectorParsesUtf8CjkPaxHeadersInTarAndTarGz() {
        val tmpDir = Files.createTempDirectory("maling_arch_pax").toFile()
        try {
            val payload = "2026年度财务摘要：营收增长 35%\n".toByteArray(StandardCharsets.UTF_8)
            val paxBytes = buildPaxRecord("uname", "中文开发者") +
                buildPaxRecord("path", "年度报告/财务汇总_2026.txt") +
                buildPaxRecord("size", payload.size.toString()) +
                buildPaxRecord("mtime", "1700000000.5")

            // Direct byte-offset PAX parser check
            val parsedPax = ArchiveInspector.parsePaxAttributes(paxBytes)
            assertEquals("中文开发者", parsedPax["uname"])
            assertEquals("年度报告/财务汇总_2026.txt", parsedPax["path"])
            assertEquals(payload.size.toString(), parsedPax["size"])

            // End-to-end TAR and TAR.GZ with CJK PAX + subsequent GNU 'L' longname (must not inherit PAX size!)
            val longNameTarget = "sub/extra_long_after_pax.txt"
            val longNamePayload = "ok-after-pax".toByteArray(StandardCharsets.UTF_8)
            val tarBytes = buildTarBytes(
                listOf(
                    TarSpec("PaxHeaders.0/fallback", data = paxBytes, typeFlag = 'x'),
                    TarSpec("fallback_ascii.txt", data = payload, typeFlag = '0'),
                    TarSpec("PaxHeaders.0/sizeonly", data = buildPaxRecord("size", longNamePayload.size.toString()), typeFlag = 'x'),
                    TarSpec("././@LongLink", data = (longNameTarget + "\u0000").toByteArray(StandardCharsets.UTF_8), typeFlag = 'L'),
                    TarSpec("truncated_name", data = longNamePayload, typeFlag = '0'),
                ),
            )
            val tarFile = File(tmpDir, "cn_pax.tar").apply { writeBytes(tarBytes) }
            val tgzFile = File(tmpDir, "cn_pax.tar.gz").apply {
                GZIPOutputStream(outputStream()).use { it.write(tarBytes) }
            }

            for (arch in listOf(tarFile, tgzFile)) {
                val listing = ArchiveInspector.listEntries(arch).getOrThrow()
                val names = listing.entries.map { it.name }.toSet()
                assertTrue("CJK PAX path must be listed cleanly: $names", "年度报告/财务汇总_2026.txt" in names)
                assertTrue("GNU 'L' after PAX must keep intact name: $names", longNameTarget in names)

                val peek = ArchiveInspector.peekTextEntry(arch, "年度报告/财务汇总_2026.txt").getOrThrow()
                assertEquals("2026年度财务摘要：营收增长 35%\n", peek.text)

                val outDir = File(tmpDir, "ext_${arch.name}")
                val ext = ArchiveInspector.extractToDirectory(arch, outDir).getOrThrow()
                assertEquals(2, ext.extractedFiles)
                assertEquals(
                    "2026年度财务摘要：营收增长 35%\n",
                    File(outDir, "年度报告/财务汇总_2026.txt").readText(StandardCharsets.UTF_8),
                )
                assertEquals("ok-after-pax", File(outDir, longNameTarget).readText(StandardCharsets.UTF_8))
            }
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun archiveInspectorBlocksZipSlipTarSlipSymlinksSpecialTypesBase256OverflowAndBombCaps() {
        val tmpDir = Files.createTempDirectory("maling_arch_sec").toFile()
        try {
            val sentinel = File(tmpDir, "escaped.txt")

            // Zip-Slip relative & absolute
            val evilZip1 = File(tmpDir, "slip1.zip")
            writeZip(evilZip1, listOf("../../escaped.txt" to "pwn".toByteArray()))
            val r1 = ArchiveInspector.extractToDirectory(evilZip1, File(tmpDir, "dest1"))
            assertTrue(r1.isFailure)
            assertTrue(r1.exceptionOrNull() is SecurityException)
            assertFalse(sentinel.exists())

            val evilZip2 = File(tmpDir, "slip2.zip")
            writeZip(evilZip2, listOf("/etc/passwd" to "pwn".toByteArray()))
            assertTrue(ArchiveInspector.extractToDirectory(evilZip2, File(tmpDir, "dest2")).exceptionOrNull() is SecurityException)

            // Partial dir-entry rollback into a PRE-EXISTING directory (#131 P2 #10)
            val preExistingDir = File(tmpDir, "pre_existing_dir").apply { mkdirs() }
            val dirThenSlipZip = File(tmpDir, "dir_then_slip.zip")
            writeZip(
                dirThenSlipZip,
                listOf(
                    "a/b/c/" to ByteArray(0),
                    "../../escaped.txt" to "pwn".toByteArray(),
                ),
            )
            val rDirRollback = ArchiveInspector.extractToDirectory(dirThenSlipZip, preExistingDir)
            assertTrue(rDirRollback.exceptionOrNull() is SecurityException)
            assertFalse("Intermediate created parent dirs must be rolled back", File(preExistingDir, "a").exists())

            // Tar-Slip & TAR symlink/hardlink & special typeFlag rejection ('3', '4', '6', 'S')
            val evilTarSlip = File(tmpDir, "slip.tar").apply {
                writeBytes(buildTarBytes(listOf(TarSpec("../escaped.txt", "pwn".toByteArray()))))
            }
            val rTarSlip = ArchiveInspector.extractToDirectory(evilTarSlip, File(tmpDir, "dest3"))
            assertTrue(rTarSlip.exceptionOrNull() is SecurityException)
            assertFalse(sentinel.exists())

            val evilTarLink = File(tmpDir, "link.tar").apply {
                writeBytes(buildTarBytes(listOf(TarSpec("badlink", typeFlag = '2', linkName = "/etc/passwd"))))
            }
            assertTrue("TAR symlink must be rejected", ArchiveInspector.extractToDirectory(evilTarLink, File(tmpDir, "dest4")).exceptionOrNull() is SecurityException)
            assertTrue("Peeking TAR symlink must fail with SecurityException", ArchiveInspector.peekTextEntry(evilTarLink, "badlink").exceptionOrNull() is SecurityException)

            for (specialFlag in listOf('3', '4', '6', 'S')) {
                val specialTar = File(tmpDir, "special_$specialFlag.tar").apply {
                    writeBytes(buildTarBytes(listOf(TarSpec("dev_$specialFlag", "x".toByteArray(), typeFlag = specialFlag))))
                }
                assertTrue(
                    "TAR special typeFlag '$specialFlag' must be rejected on extract",
                    ArchiveInspector.extractToDirectory(specialTar, File(tmpDir, "dest_sp_$specialFlag")).exceptionOrNull() is SecurityException,
                )
                assertTrue(
                    "TAR special typeFlag '$specialFlag' must be rejected on peek",
                    ArchiveInspector.peekTextEntry(specialTar, "dev_$specialFlag").exceptionOrNull() is SecurityException,
                )
            }

            // Base-256 validation (valid positive, negative 0xFF, >63-bit overflow)
            val validB256 = ByteArray(12).apply {
                this[0] = 0x80.toByte()
                this[10] = 0x01
                this[11] = 0x00
            }
            assertEquals(256L, ArchiveInspector.parseTarOctalOrBase256(validB256, 0, 12))

            val negB256 = ByteArray(12) { 0xFF.toByte() }
            try {
                ArchiveInspector.parseTarOctalOrBase256(negB256, 0, 12)
                fail("Negative base-256 must throw SecurityException")
            } catch (_: SecurityException) {
                // expected
            }

            val overflowB256 = ByteArray(12).apply {
                this[0] = 0x80.toByte()
                this[1] = 0x01
            }
            try {
                ArchiveInspector.parseTarOctalOrBase256(overflowB256, 0, 12)
                fail("Overflowing base-256 must throw SecurityException")
            } catch (_: SecurityException) {
                // expected
            }

            // Entry count cap
            val manyZip = File(tmpDir, "many.zip")
            writeZip(manyZip, (1..8).map { "f$it.txt" to "a".toByteArray() })
            val rCount = ArchiveInspector.extractToDirectory(manyZip, File(tmpDir, "dest5"), maxEntries = 5)
            assertTrue(rCount.exceptionOrNull() is SecurityException)

            // ZIP byte cap + ratio bomb cap + rollback
            val bombZip = File(tmpDir, "bomb.zip")
            writeZip(bombZip, listOf("zeros.txt" to ByteArray(300 * 1024) { 'A'.code.toByte() }))
            val existingDest = File(tmpDir, "dest6").apply { mkdirs() }
            val rBytes = ArchiveInspector.extractToDirectory(bombZip, existingDest, maxUncompressedBytes = 8192L)
            assertTrue(rBytes.exceptionOrNull() is SecurityException)
            assertFalse("Partial bomb file must be rolled back even when targetDir existed", File(existingDest, "zeros.txt").exists())

            val rRatio = ArchiveInspector.extractToDirectory(
                bombZip,
                File(tmpDir, "dest7"),
                maxUncompressedBytes = 10L * 1024L * 1024L,
                maxCompressionRatio = 10.0,
            )
            assertTrue("High compression ratio bomb must be rejected", rRatio.exceptionOrNull() is SecurityException)

            // TAR.GZ bomb caps across listEntries AND peekTextEntry (#131 P0 #2)
            val bigTarBytes = buildTarBytes(listOf(TarSpec("zeros.bin", ByteArray(512 * 1024) { 'A'.code.toByte() })))
            val tgzBomb = File(tmpDir, "bomb.tar.gz").apply {
                GZIPOutputStream(outputStream()).use { it.write(bigTarBytes) }
            }
            val rListBomb = ArchiveInspector.listEntries(tgzBomb, maxCompressionRatio = 10.0)
            assertTrue("TAR.GZ listEntries must block gzip ratio bomb", rListBomb.exceptionOrNull() is SecurityException)
            val rPeekBomb = ArchiveInspector.peekTextEntry(tgzBomb, "missing.txt", maxCompressionRatio = 10.0)
            assertTrue("TAR.GZ peekTextEntry must block gzip ratio bomb", rPeekBomb.exceptionOrNull() is SecurityException)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    // ============ 2. StructuredDataPreviewRenderer: JSON & CSV Nonce-CSP Offline HTML ============

    @Test
    fun structuredDataRendererProducesNonceCspZeroUnsafeInlineZeroCdnHtmlWithWave9Hardening() {
        val tmpDir = Files.createTempDirectory("maling_struct_html").toFile()
        try {
            val xssJson = """{"database":{"host":"127.0.0.1"},"name":"</script><img src=x onerror=alert(1)>","items":[{"score":98.5,"ok":true}]}"""
            val jsonRes1 = StructuredDataPreviewRenderer.renderJsonHtml(xssJson, darkTheme = true).getOrThrow()
            val jsonRes2 = StructuredDataPreviewRenderer.renderJsonHtml(xssJson, darkTheme = false).getOrThrow()

            val cspScriptNonce = Regex("script-src 'nonce-([0-9a-f]{32})'")
            val cspStyleNonce = Regex("style-src 'nonce-([0-9a-f]{32})'")

            // Verify Wave 9 JSON features (lazy build, depth cap, ancestorMatched, verified offscreen copy)
            assertTrue(jsonRes1.html.contains("MAX_DEPTH = 48"))
            assertTrue(jsonRes1.html.contains("ensureChildrenBuilt"))
            assertTrue(jsonRes1.html.contains("ancestorMatched"))
            assertTrue(jsonRes1.html.contains("offscreen-copy"))
            assertTrue(jsonRes1.html.contains("（复制失败）"))

            // Invalid JSON & oversized JSON fail cleanly
            assertTrue(StructuredDataPreviewRenderer.renderJsonHtml("{bad json", darkTheme = false).isFailure)
            val oversizedJson = """{"pad":"${"a".repeat(1200)}"}"""
            assertTrue(StructuredDataPreviewRenderer.renderJsonHtml(oversizedJson, darkTheme = false, maxBytes = 1024).isFailure)

            // UTF-8 RFC-4180 CSV with XSS cell + negative currency + long model ID
            val csvUtf8 = File(tmpDir, "report.csv").apply {
                writeText(
                    "Model,Delta,Note\n\"deepseek-v4-1-flash-1017\",-\$12.50,\"</script><svg/onload=alert(1)>\"\nBob,-¥100,\"Line1\nLine2\"\n",
                    StandardCharsets.UTF_8,
                )
            }
            val csvRes = StructuredDataPreviewRenderer.renderInteractiveCsvHtml(csvUtf8, ',', darkTheme = true).getOrThrow()
            assertTrue(csvRes.summary.contains("2 行"))
            assertTrue(csvRes.html.contains("PAGE_SIZE = 200"))
            assertTrue(csvRes.html.contains("setTimeout"))
            assertTrue(csvRes.html.contains("white-space: nowrap"))
            assertTrue(csvRes.html.contains("^(-?)[\\x24¥€£+]"))

            // GB18030 CSV whose Chinese characters start AFTER 64 KB (#131 P1 #5)
            val gb18030 = Charset.forName("GB18030")
            val asciiPrefix = "col1,col2\n" + "row_ascii,12345\n".repeat(4_500) // > 70 KB ASCII
            val lateGbBytes = (asciiPrefix + "深圳,财务报表\n").toByteArray(gb18030)
            assertTrue(lateGbBytes.size > 64 * 1024)
            val lateDecoded = StructuredDataPreviewRenderer.decodeUtf8OrGb18030(lateGbBytes)
            assertTrue("GB18030 text starting after 64 KB must decode without mojibake", lateDecoded.contains("深圳,财务报表"))

            // Truncated UTF-8 mid-CJK-char trims cleanly without mis-falling back to GB18030
            val utf8Full = "标题,内容\n测试,深圳成功".toByteArray(StandardCharsets.UTF_8)
            val cutMidChar = utf8Full.copyOf(utf8Full.size - 1) // drops last byte of '功' (3-byte UTF-8)
            val trimmedUtf8 = StructuredDataPreviewRenderer.decodeUtf8OrGb18030(cutMidChar, cutMidChar.size, truncatedAtEnd = true)
            assertTrue("Truncated UTF-8 must keep clean UTF-8 prefix", trimmedUtf8.contains("深圳成"))

            val csvGb = File(tmpDir, "cn_gbk.csv").apply { writeBytes(lateGbBytes) }
            val gbRes = StructuredDataPreviewRenderer.renderInteractiveCsvHtml(csvGb, ',', darkTheme = false).getOrThrow()

            for (doc in listOf(jsonRes1.html, jsonRes2.html, csvRes.html, gbRes.html)) {
                assertFalse("Must have ZERO 'unsafe-inline'", doc.contains("'unsafe-inline'", ignoreCase = true))
                assertFalse("Must have ZERO http:// links", doc.contains("http://", ignoreCase = true))
                assertFalse("Must have ZERO https:// links", doc.contains("https://", ignoreCase = true))
                assertFalse("Raw </script><img or </script><svg breakout must never appear", doc.contains("</script><img") || doc.contains("</script><svg"))
                val sm = cspScriptNonce.find(doc)
                val stm = cspStyleNonce.find(doc)
                assertNotNull("Must have script-src nonce", sm)
                assertNotNull("Must have style-src nonce", stm)
                val nonce = sm!!.groupValues[1]
                assertEquals(nonce, stm!!.groupValues[1])
                assertTrue(doc.contains("<script nonce=\"$nonce\">"))
                assertTrue(doc.contains("<style nonce=\"$nonce\">"))
                assertTrue(doc.contains("<script id=\"ml-data-b64\" type=\"application/octet-stream\">"))
            }

            val n1 = cspScriptNonce.find(jsonRes1.html)!!.groupValues[1]
            val n2 = cspScriptNonce.find(jsonRes2.html)!!.groupValues[1]
            assertFalse("Nonces must be random per render", n1 == n2)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    // ============ 3. WorkspaceBatchHelper: Safe Batch Delete & Atomic ZIP Pack ============

    @Test
    fun workspaceBatchHelperSafelyDeletesSelectionAndPacksZipWithoutRootOrSymlinks() {
        val tmpDir = Files.createTempDirectory("maling_ws_batch").toFile()
        try {
            val wsRoot = File(tmpDir, "workspace").apply { mkdirs() }
            val outsideFile = File(tmpDir, "outside.txt").apply { writeText("keep") }
            val shareOutDir = File(tmpDir, "preview_share")
            val repo = WorkspaceRepo(wsRoot)

            repo.writeTextFile("a.txt", "alpha").getOrThrow()
            repo.writeTextFile("dir/b.txt", "beta").getOrThrow()
            repo.writeTextFile("dir/nested/c.md", "gamma中文").getOrThrow()
            runCatching {
                Files.createSymbolicLink(File(wsRoot, "evil_link.txt").toPath(), outsideFile.toPath())
            }

            // Case-collision entry naming must preserve both distinct files (#131 P1 #6)
            val used = HashSet<String>()
            assertEquals("README.md", WorkspaceBatchHelper.allocateUniqueEntryName("README.md", used))
            assertEquals("readme_2.md", WorkspaceBatchHelper.allocateUniqueEntryName("readme.md", used))

            // On case-sensitive filesystems (Android ext4/f2fs / Linux), verify both files survive in ZIP
            val caseDir = File(wsRoot, "case_test").apply { mkdirs() }
            File(caseDir, "README.md").writeText("UPPER")
            val lower = File(caseDir, "readme.md")
            if (!lower.exists()) {
                lower.writeText("lower")
                val casePack = WorkspaceBatchHelper.packSelectionToZip(
                    repo = repo,
                    relPaths = setOf("case_test"),
                    outDir = shareOutDir,
                    archiveName = "case_pair.zip",
                ).getOrThrow()
                assertEquals(2, casePack.fileCount)
                ZipFile(casePack.zipFile).use { zf ->
                    val names = zf.entries().asSequence().map { it.name }.toSet()
                    assertEquals(2, names.size)
                }
            }
            caseDir.deleteRecursively()

            // Pack selected file + directory + symlink (symlink & traversal must be ignored)
            val packRes = WorkspaceBatchHelper.packSelectionToZip(
                repo = repo,
                relPaths = setOf("a.txt", "dir", "evil_link.txt", "../outside.txt"),
                outDir = shareOutDir,
                archiveName = "selected.zip",
            ).getOrThrow()
            assertEquals(3, packRes.fileCount)
            assertTrue(packRes.zipFile.isFile)
            val leftovers = shareOutDir.listFiles { f -> f.name.endsWith(".tmp") || f.name.endsWith(".bak") } ?: emptyArray()
            assertEquals(0, leftovers.size)

            ZipFile(packRes.zipFile).use { zf ->
                val names = zf.entries().asSequence().map { it.name }.toSet()
                assertEquals(setOf("a.txt", "dir/b.txt", "dir/nested/c.md"), names)
                val gamma = zf.getInputStream(zf.getEntry("dir/nested/c.md")).readBytes().toString(StandardCharsets.UTF_8)
                assertEquals("gamma中文", gamma)
            }

            // Pack byte cap enforcement
            val overCap = WorkspaceBatchHelper.packSelectionToZip(
                repo = repo,
                relPaths = setOf("a.txt", "dir"),
                outDir = shareOutDir,
                maxTotalBytes = 10L, // clamped to 1024; test with bigger file instead
            )
            assertTrue(overCap.isSuccess)
            repo.writeTextFile("big.txt", "x".repeat(4096)).getOrThrow()
            val overCapBig = WorkspaceBatchHelper.packSelectionToZip(
                repo = repo,
                relPaths = setOf("big.txt"),
                outDir = shareOutDir,
                maxTotalBytes = 2048L,
            )
            assertTrue("Over-cap pack must fail with SecurityException", overCapBig.exceptionOrNull() is SecurityException)

            // Batch delete blocks root/traversal while deleting valid selections cleanly
            val delRes = WorkspaceBatchHelper.batchDelete(
                repo = repo,
                relPaths = setOf("", ".", "/", "../outside.txt", "dir", "dir/b.txt", "a.txt"),
            )
            assertTrue(wsRoot.isDirectory)
            assertTrue("Outside file must survive", outsideFile.isFile)
            assertFalse(File(wsRoot, "a.txt").exists())
            assertFalse(File(wsRoot, "dir").exists())
            assertTrue(File(wsRoot, "big.txt").isFile)
            assertTrue(delRes.deletedPaths.containsAll(listOf("a.txt", "dir", "dir/b.txt")))
            assertTrue(delRes.failedPaths.containsAll(listOf("", ".", "/", "../outside.txt")))
        } finally {
            tmpDir.deleteRecursively()
        }
    }
}
