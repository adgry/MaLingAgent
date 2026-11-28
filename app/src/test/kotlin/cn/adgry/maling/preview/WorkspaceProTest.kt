package cn.adgry.maling.preview

import cn.adgry.maling.data.WorkspaceBatchHelper
import cn.adgry.maling.data.WorkspaceRepo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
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
    fun archiveInspectorBlocksZipSlipTarSlipSymlinksAndBombCaps() {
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

            // Tar-Slip & TAR symlink/hardlink rejection
            val evilTarSlip = File(tmpDir, "slip.tar").apply {
                writeBytes(buildTarBytes(listOf(TarSpec("../escaped.txt", "pwn".toByteArray()))))
            }
            val rTarSlip = ArchiveInspector.extractToDirectory(evilTarSlip, File(tmpDir, "dest3"))
            assertTrue(rTarSlip.exceptionOrNull() is SecurityException)
            assertFalse(sentinel.exists())

            val evilTarLink = File(tmpDir, "link.tar").apply {
                writeBytes(buildTarBytes(listOf(TarSpec("badlink", typeFlag = '2', linkName = "/etc/passwd"))))
            }
            val rTarLink = ArchiveInspector.extractToDirectory(evilTarLink, File(tmpDir, "dest4"))
            assertTrue("TAR symlink must be rejected", rTarLink.exceptionOrNull() is SecurityException)
            val linkPeek = ArchiveInspector.peekTextEntry(evilTarLink, "badlink")
            assertTrue("Peeking TAR symlink must fail with SecurityException", linkPeek.exceptionOrNull() is SecurityException)

            // Entry count cap
            val manyZip = File(tmpDir, "many.zip")
            writeZip(manyZip, (1..8).map { "f$it.txt" to "a".toByteArray() })
            val rCount = ArchiveInspector.extractToDirectory(manyZip, File(tmpDir, "dest5"), maxEntries = 5)
            assertTrue(rCount.exceptionOrNull() is SecurityException)

            // Uncompressed total bytes cap + compression-ratio bomb cap (with partial-file rollback check)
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
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    // ============ 2. StructuredDataPreviewRenderer: JSON & CSV Nonce-CSP Offline HTML ============

    @Test
    fun structuredDataRendererProducesNonceCspZeroUnsafeInlineZeroCdnHtmlForJsonAndCsv() {
        val tmpDir = Files.createTempDirectory("maling_struct_html").toFile()
        try {
            val xssJson = """{"name":"</script><img src=x onerror=alert(1)>","items":[{"score":98.5,"ok":true}]}"""
            val jsonRes1 = StructuredDataPreviewRenderer.renderJsonHtml(xssJson, darkTheme = true).getOrThrow()
            val jsonRes2 = StructuredDataPreviewRenderer.renderJsonHtml(xssJson, darkTheme = false).getOrThrow()

            val cspScriptNonce = Regex("script-src 'nonce-([0-9a-f]{32})'")
            val cspStyleNonce = Regex("style-src 'nonce-([0-9a-f]{32})'")

            // Invalid JSON & oversized JSON fail cleanly
            assertTrue(StructuredDataPreviewRenderer.renderJsonHtml("{bad json", darkTheme = false).isFailure)
            val oversizedJson = """{"pad":"${"a".repeat(1200)}"}"""
            assertTrue(StructuredDataPreviewRenderer.renderJsonHtml(oversizedJson, darkTheme = false, maxBytes = 1024).isFailure)

            // UTF-8 RFC-4180 CSV with XSS cell + GB18030 Chinese CSV
            val csvUtf8 = File(tmpDir, "report.csv").apply {
                writeText(
                    "Name,Score,Note\n\"Alice, A.\",98.5,\"</script><svg/onload=alert(1)>\"\nBob,42,\"Line1\nLine2\"\n",
                    StandardCharsets.UTF_8,
                )
            }
            val csvRes = StructuredDataPreviewRenderer.renderInteractiveCsvHtml(csvUtf8, ',', darkTheme = true).getOrThrow()
            assertTrue(csvRes.summary.contains("2 行"))

            val gb18030 = Charset.forName("GB18030")
            val csvGb = File(tmpDir, "cn_gbk.csv").apply {
                writeBytes("姓名,城市\n张三,深圳\n".toByteArray(gb18030))
            }
            val gbRes = StructuredDataPreviewRenderer.renderInteractiveCsvHtml(csvGb, ',', darkTheme = false).getOrThrow()
            val gbDecodedText = StructuredDataPreviewRenderer.decodeUtf8OrGb18030(csvGb.readBytes())
            assertTrue("GB18030 Chinese text must decode cleanly", gbDecodedText.contains("深圳"))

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
