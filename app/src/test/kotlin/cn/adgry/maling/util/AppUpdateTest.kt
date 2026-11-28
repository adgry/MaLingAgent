package cn.adgry.maling.util

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class AppUpdateTest {

    @Test
    fun isNewerVersionComparesSemverPrereleaseAndInvalidTags() {
        assertTrue(AppUpdate.isNewerVersion("v1.0.1", "1.0.0"))
        assertFalse(AppUpdate.isNewerVersion("v1.0.0", "1.0.0"))
        assertFalse(AppUpdate.isNewerVersion("v0.9.9", "1.0.0"))
        assertTrue(AppUpdate.isNewerVersion("v1.10.0", "1.2.0"))
        assertTrue(AppUpdate.isNewerVersion("v1.0.1-beta.1", "1.0.0"))
        assertFalse(AppUpdate.isNewerVersion("v1.0.0-beta.1", "1.0.0"))

        // Additional SemVer edge cases
        assertTrue(AppUpdate.isNewerVersion("v1.0.0", "1.0.0-beta.1"))
        assertTrue(AppUpdate.isNewerVersion("v1.0.0-beta.2", "1.0.0-beta.1"))
        assertTrue(AppUpdate.isNewerVersion("v1.0.0-beta.10", "1.0.0-beta.2"))
        assertTrue(AppUpdate.isNewerVersion("V1.0.1+build42", "1.0.0"))

        // Invalid or blank inputs must safely return false
        assertFalse(AppUpdate.isNewerVersion("", "1.0.0"))
        assertFalse(AppUpdate.isNewerVersion("   ", "1.0.0"))
        assertFalse(AppUpdate.isNewerVersion("v", "1.0.0"))
        assertFalse(AppUpdate.isNewerVersion("latest", "1.0.0"))
        assertFalse(AppUpdate.isNewerVersion("v1.a.0", "1.0.0"))
        assertFalse(AppUpdate.isNewerVersion("v1.0.0-", "1.0.0"))
        assertFalse(AppUpdate.isNewerVersion("v1.0.1", ""))
        assertFalse(AppUpdate.isNewerVersion("v1.0.1", "not-a-version"))
    }

    @Test
    fun parseReleaseJsonSelectsArm64ApkMatchingSha256AndHandlesMissingApkSafely() {
        val releaseJson = """
            {
              "tag_name": "v1.0.1",
              "html_url": "https://github.com/adgry/MaLingAgent/releases/tag/v1.0.1",
              "body": "修复若干问题\n优化更新体验",
              "assets": [
                {
                  "name": "MaLingAgent-v1.0.1-armeabi-v7a-release.apk",
                  "size": 123456,
                  "browser_download_url": "https://example.com/armeabi.apk"
                },
                {
                  "name": "MaLingAgent-v1.0.1-armeabi-v7a-release.apk.sha256",
                  "size": 120,
                  "browser_download_url": "https://example.com/armeabi.apk.sha256"
                },
                {
                  "name": "MaLingAgent-v1.0.1-arm64-release.apk",
                  "size": 98765432,
                  "browser_download_url": "https://example.com/arm64.apk"
                },
                {
                  "name": "MaLingAgent-v1.0.1-arm64-release.apk.sha256",
                  "size": 115,
                  "browser_download_url": "https://example.com/arm64.apk.sha256"
                }
              ]
            }
        """.trimIndent()

        val parsed = AppUpdate.parseReleaseJson(releaseJson)
        assertEquals("v1.0.1", parsed.tagName)
        assertEquals("https://example.com/arm64.apk", parsed.apkUrl)
        assertEquals("MaLingAgent-v1.0.1-arm64-release.apk", parsed.apkName)
        assertEquals(98765432L, parsed.apkSizeBytes)
        assertEquals("https://example.com/arm64.apk.sha256", parsed.sha256Url)
        assertEquals("https://github.com/adgry/MaLingAgent/releases/tag/v1.0.1", parsed.htmlUrl)
        assertEquals("修复若干问题\n优化更新体验", parsed.notes)

        val noApkJson = """
            {
              "tag_name": "v1.0.2",
              "html_url": "https://github.com/adgry/MaLingAgent/releases/tag/v1.0.2",
              "body": null,
              "assets": [
                {
                  "name": "checksums.sha256",
                  "size": 64,
                  "browser_download_url": "https://example.com/checksums.sha256"
                }
              ]
            }
        """.trimIndent()

        val noApk = AppUpdate.parseReleaseJson(noApkJson)
        assertEquals("v1.0.2", noApk.tagName)
        assertNull(noApk.apkUrl)
        assertNull(noApk.apkName)
        assertEquals(0L, noApk.apkSizeBytes)
        assertEquals("https://example.com/checksums.sha256", noApk.sha256Url)
        assertEquals("", noApk.notes)
    }

    @Test
    fun parseReleaseJsonDoesNotPairUnrelatedSha256WhenSelectedArm64ApkLacksChecksum() {
        val mixedReleaseJson = """
            {
              "tag_name": "v1.0.1",
              "html_url": "https://github.com/adgry/MaLingAgent/releases/tag/v1.0.1",
              "body": "多架构构建包",
              "assets": [
                {
                  "name": "MaLingAgent-v1.0.1-universal.apk",
                  "size": 110000000,
                  "browser_download_url": "https://example.com/MaLingAgent-v1.0.1-universal.apk"
                },
                {
                  "name": "MaLingAgent-v1.0.1-universal.apk.sha256",
                  "size": 120,
                  "browser_download_url": "https://example.com/MaLingAgent-v1.0.1-universal.apk.sha256"
                },
                {
                  "name": "MaLingAgent-v1.0.1-arm64-release.apk",
                  "size": 98765432,
                  "browser_download_url": "https://example.com/MaLingAgent-v1.0.1-arm64-release.apk"
                }
              ]
            }
        """.trimIndent()

        val parsed = AppUpdate.parseReleaseJson(mixedReleaseJson)
        assertEquals("MaLingAgent-v1.0.1-arm64-release.apk", parsed.apkName)
        assertEquals("https://example.com/MaLingAgent-v1.0.1-arm64-release.apk", parsed.apkUrl)
        assertNull("arm64 APK without its own .sha256 must not pair universal .sha256", parsed.sha256Url)
    }

    @Test
    fun parseSha256TextExtractsLowercaseHexAndRejectsInvalidContent() {
        val upper = "ABCDEF0123456789ABCDEF0123456789ABCDEF0123456789ABCDEF0123456789"
        val lower = upper.lowercase()

        assertEquals(lower, AppUpdate.parseSha256Text("$upper  MaLingAgent-v1.0.1-arm64.apk\n"))
        assertEquals(lower, AppUpdate.parseSha256Text("  $lower  \n"))

        assertNull(AppUpdate.parseSha256Text(""))
        assertNull(AppUpdate.parseSha256Text("   \n  "))
        assertNull(AppUpdate.parseSha256Text("abcdef1234  MaLingAgent-v1.0.1-arm64.apk"))
        assertNull(AppUpdate.parseSha256Text("${lower}0  MaLingAgent-v1.0.1-arm64.apk"))
        assertNull(AppUpdate.parseSha256Text("zzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzz  file.apk"))
        assertNull(AppUpdate.parseSha256Text("<html>404 Not Found</html>"))
    }

    @Test
    fun verifySha256RejectsTamperedFile() {
        val tmpDir = Files.createTempDirectory("maling_app_update_sha").toFile()
        try {
            val file = File(tmpDir, "update.apk")
            val payload = "MaLingAgent-update-apk-content".toByteArray()
            file.writeBytes(payload)
            val expected = sha256Hex(payload)

            assertTrue(AppUpdate.verifySha256(file, expected))
            assertTrue(AppUpdate.verifySha256(file, expected.uppercase()))

            // Tamper downloaded bytes -> verification must fail
            file.writeBytes("MaLingAgent-tampered-apk-content".toByteArray())
            assertFalse(AppUpdate.verifySha256(file, expected))
            assertFalse(AppUpdate.verifySha256(File(tmpDir, "missing.apk"), expected))
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun checkLatestHandlesHeadersStatusesAndNetworkErrorsGracefully() = runTest {
        var lastAccept: String? = null
        var lastUserAgent: String? = null
        var statusToReturn = 200
        var bodyToReturn = """
            {
              "tag_name": "v1.0.1",
              "html_url": "https://github.com/adgry/MaLingAgent/releases/tag/v1.0.1",
              "body": "新版本",
              "assets": []
            }
        """.trimIndent()

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/releases/latest") { exchange ->
            lastAccept = exchange.requestHeaders.getFirst("Accept")
            lastUserAgent = exchange.requestHeaders.getFirst("User-Agent")
            val bytes = bodyToReturn.toByteArray(Charsets.UTF_8)
            exchange.sendResponseHeaders(statusToReturn, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val url = "http://127.0.0.1:${server.address.port}/releases/latest"

            val available = AppUpdate.checkLatestFromUrl(url, currentVersion = "1.0.0")
            assertTrue(available is AppUpdate.CheckResult.Available)
            assertEquals("v1.0.1", (available as AppUpdate.CheckResult.Available).info.tagName)
            assertEquals("application/vnd.github+json", lastAccept)
            assertEquals("${AppConfig.USER_AGENT_PREFIX}/1.0.0", lastUserAgent)

            val upToDate = AppUpdate.checkLatestFromUrl(url, currentVersion = "1.0.1")
            assertEquals(AppUpdate.CheckResult.UpToDate, upToDate)

            statusToReturn = 404
            bodyToReturn = """{"message":"Not Found"}"""
            val notFound = AppUpdate.checkLatestFromUrl(url, currentVersion = "1.0.0")
            assertTrue(notFound is AppUpdate.CheckResult.Error)
            assertEquals("暂未发布可用版本", (notFound as AppUpdate.CheckResult.Error).message)

            statusToReturn = 403
            bodyToReturn = """{"message":"API rate limit exceeded"}"""
            val rateLimited = AppUpdate.checkLatestFromUrl(url, currentVersion = "1.0.0")
            assertTrue(rateLimited is AppUpdate.CheckResult.Error)
            assertTrue((rateLimited as AppUpdate.CheckResult.Error).message.contains("频率受限"))

            statusToReturn = 500
            bodyToReturn = "internal error"
            val serverError = AppUpdate.checkLatestFromUrl(url, currentVersion = "1.0.0")
            assertTrue(serverError is AppUpdate.CheckResult.Error)
            assertTrue((serverError as AppUpdate.CheckResult.Error).message.contains("500"))
        } finally {
            server.stop(0)
        }

        // Unresponsive server -> SocketTimeoutException must map cleanly to CheckResult.Error
        val silentServer = ServerSocket(0)
        val timeoutClient = OkHttpClient.Builder()
            .connectTimeout(500, TimeUnit.MILLISECONDS)
            .readTimeout(200, TimeUnit.MILLISECONDS)
            .build()
        try {
            val timeoutErr = AppUpdate.checkLatestFromUrl(
                apiUrl = "http://127.0.0.1:${silentServer.localPort}/releases/latest",
                currentVersion = "1.0.0",
                client = timeoutClient,
            )
            assertTrue(timeoutErr is AppUpdate.CheckResult.Error)
            assertTrue((timeoutErr as AppUpdate.CheckResult.Error).message.contains("超时"))
        } finally {
            silentServer.close()
        }

        // Closed port -> must return CheckResult.Error without throwing
        val closedPort = ServerSocket(0).use { it.localPort }
        val networkErr = AppUpdate.checkLatestFromUrl("http://127.0.0.1:$closedPort/releases/latest", currentVersion = "1.0.0")
        assertTrue(networkErr is AppUpdate.CheckResult.Error)
        assertTrue((networkErr as AppUpdate.CheckResult.Error).message.isNotBlank())

        // OkHttp callTimeout throws InterruptedIOException("timeout") -> must map to friendly timeout message
        val slowBodyServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        slowBodyServer.createContext("/releases/latest") { exchange ->
            Thread.sleep(600)
            val bytes = """{"tag_name":"v1.0.1"}""".toByteArray()
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        slowBodyServer.start()
        val callTimeoutClient = OkHttpClient.Builder()
            .connectTimeout(2, TimeUnit.SECONDS)
            .readTimeout(2, TimeUnit.SECONDS)
            .callTimeout(150, TimeUnit.MILLISECONDS)
            .build()
        try {
            val callTimeoutErr = AppUpdate.checkLatestFromUrl(
                apiUrl = "http://127.0.0.1:${slowBodyServer.address.port}/releases/latest",
                currentVersion = "1.0.0",
                client = callTimeoutClient,
            )
            assertTrue(callTimeoutErr is AppUpdate.CheckResult.Error)
            val msg = (callTimeoutErr as AppUpdate.CheckResult.Error).message
            assertTrue("Expected friendly timeout message containing 超时, got: $msg", msg.contains("超时"))
        } finally {
            slowBodyServer.stop(0)
        }
    }

    @Test
    fun downloadApkVerifiesSha256SanitizesFilenameAndDeletesCorruptFiles() = runTest {
        val apkBytes = ByteArray(64 * 1024) { (it % 251).toByte() }
        val validSha = sha256Hex(apkBytes)
        var servedShaText = "$validSha  MaLingAgent-v1.0.1-arm64.apk\n"

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/apk") { exchange ->
            exchange.sendResponseHeaders(200, apkBytes.size.toLong())
            exchange.responseBody.use { it.write(apkBytes) }
        }
        server.createContext("/apk.sha256") { exchange ->
            val bytes = servedShaText.toByteArray(Charsets.UTF_8)
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()

        val tmpDir = Files.createTempDirectory("maling_download_test").toFile()
        val updatesDir = File(tmpDir, "updates")
        try {
            val baseUrl = "http://127.0.0.1:${server.address.port}"
            val info = AppUpdate.ReleaseInfo(
                tagName = "v1.0.1",
                apkUrl = "$baseUrl/apk",
                apkName = "../../evil/MaLingAgent-v1.0.1-arm64.apk",
                apkSizeBytes = apkBytes.size.toLong(),
                sha256Url = "$baseUrl/apk.sha256",
                htmlUrl = "https://github.com/adgry/MaLingAgent/releases/tag/v1.0.1",
                notes = "notes",
            )

            val progressValues = mutableListOf<Int>()
            val okResult = AppUpdate.downloadApkToDir(updatesDir, info) { p -> progressValues.add(p) }
            assertTrue("Expected download success, got: ${okResult.exceptionOrNull()}", okResult.isSuccess)
            val downloaded = okResult.getOrNull()!!
            assertTrue(downloaded.exists())
            assertEquals(updatesDir.canonicalFile, downloaded.parentFile?.canonicalFile)
            assertFalse(downloaded.name.contains(".."))
            assertFalse(downloaded.name.contains("/"))
            assertEquals("MaLingAgent-v1.0.1-arm64.apk", downloaded.name)
            assertEquals(100, progressValues.lastOrNull())

            // Corrupt SHA-256 mismatch -> must fail AND delete corrupt/temp APK files immediately
            downloaded.delete()
            servedShaText = "${"0".repeat(64)}  MaLingAgent-v1.0.1-arm64.apk\n"
            val badShaResult = AppUpdate.downloadApkToDir(updatesDir, info) {}
            assertTrue("Expected failure on SHA-256 mismatch", badShaResult.isFailure)
            assertNotNull(badShaResult.exceptionOrNull()?.message)
            assertEquals(
                "Corrupt/temp APK files must be deleted after SHA-256 failure",
                emptyList<String>(),
                updatesDir.listFiles()?.map { it.name } ?: emptyList<String>(),
            )

            // Missing apkUrl -> clean Result.failure
            val missingUrlResult = AppUpdate.downloadApkToDir(updatesDir, info.copy(apkUrl = null)) {}
            assertTrue(missingUrlResult.isFailure)

            // Read timeout during stream download -> clean Result.failure with 超时 message and zero leftover .part/.apk
            val stallServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
            stallServer.createContext("/stall.apk") { exchange ->
                exchange.sendResponseHeaders(200, 1024L)
                exchange.responseBody.write(byteArrayOf(1, 2, 3, 4))
                exchange.responseBody.flush()
                Thread.sleep(600)
                runCatching { exchange.responseBody.close() }
            }
            stallServer.start()
            val shortDownloadClient = OkHttpClient.Builder()
                .connectTimeout(1, TimeUnit.SECONDS)
                .readTimeout(150, TimeUnit.MILLISECONDS)
                .build()
            try {
                val timeoutDownload = AppUpdate.downloadApkToDir(
                    updatesDir = updatesDir,
                    info = info.copy(apkUrl = "http://127.0.0.1:${stallServer.address.port}/stall.apk", sha256Url = null),
                    client = shortDownloadClient,
                ) {}
                assertTrue(timeoutDownload.isFailure)
                assertTrue(
                    "Expected timeout message, got: ${timeoutDownload.exceptionOrNull()?.message}",
                    timeoutDownload.exceptionOrNull()?.message?.contains("超时") == true,
                )
                assertEquals(
                    "Temp/partial APK files must be deleted after download timeout",
                    emptyList<String>(),
                    updatesDir.listFiles()?.map { it.name } ?: emptyList<String>(),
                )
            } finally {
                stallServer.stop(0)
            }
        } finally {
            server.stop(0)
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun cancellingDownloadDoesNotDeleteReplacementDownloadsTempOrApkFile() = runBlocking {
        val apkBytes = ByteArray(64 * 1024) { (it % 251).toByte() }
        val validSha = sha256Hex(apkBytes)
        val tmpDir = Files.createTempDirectory("maling_download_race_test").toFile()
        val updatesDir = File(tmpDir, "updates")

        val firstStarted = CountDownLatch(1)
        val secondStarted = CountDownLatch(1)
        val releaseSlow = CountDownLatch(1)
        val releaseSecond = CountDownLatch(1)
        val raceExecutor = Executors.newCachedThreadPool()
        val raceServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        raceServer.executor = raceExecutor
        raceServer.createContext("/slow.apk") { exchange ->
            exchange.sendResponseHeaders(200, 0L)
            exchange.responseBody.write(byteArrayOf(1, 2, 3, 4))
            exchange.responseBody.flush()
            firstStarted.countDown()
            releaseSlow.await(5, TimeUnit.SECONDS)
            runCatching { exchange.close() }
        }
        raceServer.createContext("/fast.apk") { exchange ->
            exchange.sendResponseHeaders(200, 0L)
            exchange.responseBody.write(apkBytes, 0, 16)
            exchange.responseBody.flush()
            secondStarted.countDown()
            releaseSecond.await(5, TimeUnit.SECONDS)
            exchange.responseBody.use { it.write(apkBytes, 16, apkBytes.size - 16) }
        }
        raceServer.createContext("/fast.apk.sha256") { exchange ->
            val bytes = "$validSha  MaLingAgent-v1.0.1-arm64.apk\n".toByteArray(Charsets.UTF_8)
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        raceServer.start()

        val testClient = OkHttpClient.Builder()
            .connectTimeout(2, TimeUnit.SECONDS)
            .readTimeout(2, TimeUnit.SECONDS)
            .build()
        try {
            val raceBase = "http://127.0.0.1:${raceServer.address.port}"
            val baseInfo = AppUpdate.ReleaseInfo(
                tagName = "v1.0.1",
                apkUrl = "$raceBase/slow.apk",
                apkName = "MaLingAgent-v1.0.1-arm64.apk",
                apkSizeBytes = apkBytes.size.toLong(),
                sha256Url = null,
                htmlUrl = "https://github.com/adgry/MaLingAgent/releases/tag/v1.0.1",
                notes = "notes",
            )
            val job1 = launch(Dispatchers.IO) {
                AppUpdate.downloadApkToDir(updatesDir = updatesDir, info = baseInfo, client = testClient) {}
            }
            assertTrue("First download did not start in time", firstStarted.await(5, TimeUnit.SECONDS))

            var replacementFile: File? = null
            val job2 = launch(Dispatchers.IO) {
                val res2 = AppUpdate.downloadApkToDir(
                    updatesDir = updatesDir,
                    info = baseInfo.copy(apkUrl = "$raceBase/fast.apk", sha256Url = "$raceBase/fast.apk.sha256"),
                    client = testClient,
                ) {}
                assertTrue("Replacement download failed: ${res2.exceptionOrNull()}", res2.isSuccess)
                replacementFile = res2.getOrNull()
            }
            assertTrue("Second download did not start in time", secondStarted.await(5, TimeUnit.SECONDS))

            job1.cancel()
            releaseSlow.countDown()
            job1.join()

            releaseSecond.countDown()
            job2.join()

            assertNotNull(replacementFile)
            assertTrue("Replacement APK must remain intact after previous job cancellation", replacementFile!!.isFile)
        } finally {
            releaseSlow.countDown()
            releaseSecond.countDown()
            raceServer.stop(0)
            raceExecutor.shutdownNow()
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun cancellingStalledDownloadPromptlyAbortsViaCallCancelAndDoesNotDeleteLaterApk() = runBlocking {
        val job2ApkBytes = ByteArray(48 * 1024) { ((it * 7) % 251).toByte() }
        val job2Sha = sha256Hex(job2ApkBytes)
        val tmpDir = Files.createTempDirectory("maling_reverse_interleave_test").toFile()
        val updatesDir = File(tmpDir, "updates")

        val stalledStarted = CountDownLatch(1)
        val releaseStalledServer = CountDownLatch(1)
        val executor = Executors.newCachedThreadPool()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = executor
        server.createContext("/stalled.apk") { exchange ->
            exchange.sendResponseHeaders(200, 1024L * 1024L)
            exchange.responseBody.write(byteArrayOf(0x50, 0x4B, 0x03, 0x04))
            exchange.responseBody.flush()
            stalledStarted.countDown()
            // Keep stream blocked long past test assertion timeout; only OkHttp Call.cancel() can break this promptly
            releaseStalledServer.await(20, TimeUnit.SECONDS)
            runCatching { exchange.close() }
        }
        server.createContext("/ok.apk") { exchange ->
            exchange.sendResponseHeaders(200, job2ApkBytes.size.toLong())
            exchange.responseBody.use { it.write(job2ApkBytes) }
        }
        server.createContext("/ok.apk.sha256") { exchange ->
            val bytes = "$job2Sha  MaLingAgent-v1.0.1-arm64.apk\n".toByteArray(Charsets.UTF_8)
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()

        val longReadTimeoutClient = OkHttpClient.Builder()
            .connectTimeout(2, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            val info = AppUpdate.ReleaseInfo(
                tagName = "v1.0.1",
                apkUrl = "$base/stalled.apk",
                apkName = "MaLingAgent-v1.0.1-arm64.apk",
                apkSizeBytes = job2ApkBytes.size.toLong(),
                sha256Url = null,
                htmlUrl = "https://github.com/adgry/MaLingAgent/releases/tag/v1.0.1",
                notes = "notes",
            )

            // Phase 1: Start job1 against stalled server, cancel job1 (must interrupt promptly via call.cancel()),
            // launch job2 to completion, wait for job1 unwinding, verify destFile exists with job2's exact bytes.
            val job1 = launch(Dispatchers.IO) {
                AppUpdate.downloadApkToDir(updatesDir = updatesDir, info = info, client = longReadTimeoutClient) {}
            }
            assertTrue("Stalled download did not start in time", stalledStarted.await(5, TimeUnit.SECONDS))

            job1.cancel()
            var destFile: File? = null
            val job2 = launch(Dispatchers.IO) {
                val res2 = AppUpdate.downloadApkToDir(
                    updatesDir = updatesDir,
                    info = info.copy(apkUrl = "$base/ok.apk", sha256Url = "$base/ok.apk.sha256"),
                    client = longReadTimeoutClient,
                ) {}
                assertTrue("job2 download failed: ${res2.exceptionOrNull()}", res2.isSuccess)
                destFile = res2.getOrNull()
            }
            job2.join()

            // Must finish unwinding promptly without waiting for 15s readTimeout or 20s server block
            withTimeout(2_000L) {
                job1.join()
            }
            assertNotNull(destFile)
            assertTrue("destFile must remain present after cancelled job1 unwinds", destFile!!.isFile)
            assertArrayEquals("destFile bytes must match job2 APK", job2ApkBytes, destFile!!.readBytes())

            // Phase 2: Worst-case reverse interleaving where job2 creates destFile BEFORE job1 is cancelled & unwinds
            val stalledStarted2 = CountDownLatch(1)
            server.removeContext("/stalled.apk")
            server.createContext("/stalled.apk") { exchange ->
                exchange.sendResponseHeaders(200, 1024L * 1024L)
                exchange.responseBody.write(byteArrayOf(0x50, 0x4B, 0x03, 0x04))
                exchange.responseBody.flush()
                stalledStarted2.countDown()
                releaseStalledServer.await(20, TimeUnit.SECONDS)
                runCatching { exchange.close() }
            }
            val job1Late = launch(Dispatchers.IO) {
                AppUpdate.downloadApkToDir(updatesDir = updatesDir, info = info, client = longReadTimeoutClient) {}
            }
            assertTrue("Second stalled download did not start", stalledStarted2.await(5, TimeUnit.SECONDS))
            val res2Late = AppUpdate.downloadApkToDir(
                updatesDir = updatesDir,
                info = info.copy(apkUrl = "$base/ok.apk", sha256Url = "$base/ok.apk.sha256"),
                client = longReadTimeoutClient,
            ) {}
            assertTrue("Late job2 failed: ${res2Late.exceptionOrNull()}", res2Late.isSuccess)
            val lateDest = res2Late.getOrNull()!!
            assertTrue(lateDest.isFile)

            job1Late.cancel()
            withTimeout(2_000L) {
                job1Late.join()
            }
            assertTrue("Late unwinding of job1 must never delete job2's destFile", lateDest.isFile)
            assertArrayEquals(job2ApkBytes, lateDest.readBytes())
        } finally {
            releaseStalledServer.countDown()
            server.stop(0)
            executor.shutdownNow()
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun publicDownloadApkRejectsNonHttpsUrls() = runTest {
        val unsafeField = sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe")
        unsafeField.isAccessible = true
        val unsafe = unsafeField.get(null) as sun.misc.Unsafe
        val dummyContext = unsafe.allocateInstance(android.content.ContextWrapper::class.java) as android.content.Context

        val httpApkResult = AppUpdate.downloadApk(
            context = dummyContext,
            info = AppUpdate.ReleaseInfo(
                tagName = "v1.0.1",
                apkUrl = "http://example.com/MaLingAgent-v1.0.1-arm64.apk",
                apkName = "MaLingAgent-v1.0.1-arm64.apk",
                apkSizeBytes = 1024L,
                sha256Url = "https://example.com/MaLingAgent-v1.0.1-arm64.apk.sha256",
                htmlUrl = "https://github.com/adgry/MaLingAgent/releases/tag/v1.0.1",
                notes = "",
            ),
        ) {}
        assertTrue(httpApkResult.isFailure)
        assertTrue(
            "Expected HTTPS rejection message, got: ${httpApkResult.exceptionOrNull()?.message}",
            httpApkResult.exceptionOrNull()?.message?.contains("仅支持通过 HTTPS 下载安装包") == true,
        )

        val httpShaResult = AppUpdate.downloadApk(
            context = dummyContext,
            info = AppUpdate.ReleaseInfo(
                tagName = "v1.0.1",
                apkUrl = "https://example.com/MaLingAgent-v1.0.1-arm64.apk",
                apkName = "MaLingAgent-v1.0.1-arm64.apk",
                apkSizeBytes = 1024L,
                sha256Url = "http://example.com/MaLingAgent-v1.0.1-arm64.apk.sha256",
                htmlUrl = "https://github.com/adgry/MaLingAgent/releases/tag/v1.0.1",
                notes = "",
            ),
        ) {}
        assertTrue(httpShaResult.isFailure)
        assertTrue(
            "Expected HTTPS rejection message for http sha256Url, got: ${httpShaResult.exceptionOrNull()?.message}",
            httpShaResult.exceptionOrNull()?.message?.contains("仅支持通过 HTTPS 下载安装包") == true,
        )
    }

    @Test
    fun downloadCandidatesAddsGitHubMirrorsOnlyForGithubUrls() {
        assertEquals(
            listOf("https://gh-proxy.com/", "https://ghfast.top/", "https://gh-proxy.org/"),
            AppConfig.UPDATE_MIRROR_PREFIXES,
        )
        assertFalse(AppConfig.UPDATE_MIRROR_PREFIXES.any { it.contains("ghproxy.net") })

        val githubUrl = "https://github.com/adgry/MaLingAgent/releases/download/v1.1.1/MaLingAgent-v1.1.1-arm64-release.apk"
        val candidates = AppUpdate.downloadCandidates(githubUrl)
        assertEquals(AppConfig.UPDATE_MIRROR_PREFIXES.size + 1, candidates.size)
        assertEquals(githubUrl, candidates.first())
        assertTrue(candidates.drop(1).all { it.startsWith("https://") && it.contains("github.com/adgry/MaLingAgent") })

        val directOnly = AppUpdate.downloadCandidates(githubUrl, AppUpdate.UpdateConfig(sourceMode = "direct"))
        assertEquals(listOf(githubUrl), directOnly)

        val withCustom = AppUpdate.downloadCandidates(
            githubUrl,
            AppUpdate.UpdateConfig(customMirrorUrl = "https://custom.mirror.example"),
        )
        assertEquals("https://custom.mirror.example/$githubUrl", withCustom[1])

        val other = AppUpdate.downloadCandidates("https://example.com/a.apk")
        assertEquals(1, other.size)
        assertEquals("https://example.com/a.apk", other.first())
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
