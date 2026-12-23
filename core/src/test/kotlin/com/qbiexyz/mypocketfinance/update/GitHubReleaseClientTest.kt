package com.qbiexyz.mypocketfinance.update

import kotlinx.serialization.json.*
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import kotlin.test.*

class GitHubReleaseClientTest {
    private val root = "https://api.github.com${GitHubReleaseClient.ROOT}"
    private val apk = ByteArray(1024) { it.toByte() }
    private val sha = MessageDigest.getInstance("SHA-256").digest(apk).joinToString("") { "%02x".format(it) }
    private val release = AppRelease("0.1.2", "更新說明", 123, "MyPocketFinance-0.1.2.apk", apk.size.toLong(), sha, "v0.1.2")

    private fun response(text: String, code: Int = 200) = UpdateHttpResponse(code, text.byteInputStream())
    private fun repository(isPrivate: Boolean = false) = response("""{"private":$isPrivate,"full_name":"qbiexyz/my-pocket-finance"}""")
    private fun metadata(digest: String? = "sha256:$sha", version: String = "0.1.2") = buildJsonObject {
        put("tag_name", "v$version"); put("draft", false); put("prerelease", false); put("body", "更新說明")
        putJsonArray("assets") {
            addJsonObject {
                put("id", 123); put("name", "MyPocketFinance-$version.apk"); put("state", "uploaded"); put("size", apk.size)
                put("digest", digest?.let(::JsonPrimitive) ?: JsonNull)
                put("browser_download_url", "https://untrusted.example/ignored.apk")
            }
            addJsonObject { put("id", 124); put("name", "SHA256SUMS.txt"); put("state", "uploaded") }
        }
    }.toString()

    @Test fun publicRepositoryNeverReceivesCredentialsAndFindsNewerStableVersion() {
        val urls = mutableListOf<String>()
        val client = GitHubReleaseClient(UpdateHttpTransport { url, headers ->
            urls += url
            assertNull(headers["Authorization"])
            if (url == root) repository() else response(metadata())
        })
        assertEquals(release, client.check("0.1.1"))
        assertEquals(listOf(root, "$root/releases/latest"), urls)
        assertNull(client.check("0.1.2"))
        assertNull(client.check("0.2.0"))
        assertTrue(GitHubReleaseClient.isNewer("0.1.10", "0.1.9"))
    }

    @Test fun publicAccessErrorsRateLimitsAndMissingReleaseAreActionableWithoutTokenSetup() {
        for ((status, expected) in mapOf(401 to "無法授權", 403 to "請求上限", 429 to "過於頻繁")) {
            var requests = 0
            val bad = GitHubReleaseClient(UpdateHttpTransport { _, headers ->
                requests++
                assertNull(headers["Authorization"])
                response("secret-response", status)
            })
            val error = assertFailsWith<AppUpdateException> { bad.check("0.1.1") }
            assertTrue(error.message!!.contains(expected))
            assertFalse(error.message!!.contains("token"))
            assertFalse(error.message!!.contains("secret-response"))
            assertEquals(1, requests)
        }
        val noRelease = GitHubReleaseClient(transport = UpdateHttpTransport { url, _ -> if (url == root) repository() else response("", 404) })
        assertNull(noRelease.check("0.1.1"))
    }

    @Test fun missingRepositoryFailsWithoutCredentialFallback() {
        var calls = 0
        val client = GitHubReleaseClient(UpdateHttpTransport { url, headers ->
            calls++
            assertEquals(root, url)
            assertNull(headers["Authorization"])
            response("", 404)
        })
        assertFailsWith<AppUpdateException> { client.check("0.1.1") }
        assertEquals(1, calls)
    }

    @Test fun privateWrongOrUnspecifiedRepositoryAndPrereleaseCannotBeUpdates() {
        for (repo in listOf("""{"private":true,"full_name":"qbiexyz/my-pocket-finance"}""",
            """{"private":false,"full_name":"someone/else"}""",
            """{"full_name":"qbiexyz/my-pocket-finance"}""",
            """{"private":false}""")) {
            val client = GitHubReleaseClient(transport = UpdateHttpTransport { _, _ -> response(repo) })
            assertFailsWith<AppUpdateException> { client.check("0.1.1") }
            assertFailsWith<AppUpdateException> { client.download(release, ByteArrayOutputStream()) }
        }
        val preview = GitHubReleaseClient(transport = UpdateHttpTransport { url, _ ->
            if (url == root) repository() else response(metadata().replace("\"prerelease\":false", "\"prerelease\":true"))
        })
        assertFailsWith<AppUpdateException> { preview.check("0.1.1") }
    }

    @Test fun missingDigestUsesAnonymousChecksumAssetOnly() {
        val urls = mutableListOf<String>()
        val client = GitHubReleaseClient(UpdateHttpTransport { url, headers ->
            urls += url
            assertNull(headers["Authorization"])
            when (url) {
                root -> repository()
                "$root/releases/latest" -> response(metadata(digest = null))
                "$root/releases/assets/124" -> response("$sha  MyPocketFinance-0.1.2.apk\n")
                else -> fail("Unexpected URL")
            }
        })
        assertEquals(release, client.check("0.1.1"))
        assertEquals("$root/releases/assets/124", urls.last())
    }

    @Test fun anonymousRedirectedApkStreamsVerifiedBytesWithoutCredentials() {
        val urls = mutableListOf<String>()
        val client = GitHubReleaseClient(UpdateHttpTransport { url, headers ->
            urls += url
            assertNull(headers["Authorization"])
            when (url) {
                root -> repository()
                "$root/releases/assets/123" -> {
                    assertEquals("application/octet-stream", headers["Accept"])
                    UpdateHttpResponse(302, location = "https://release-assets.githubusercontent.com/fixture?signature=download-ticket")
                }
                else -> {
                    assertNull(headers["Authorization"])
                    UpdateHttpResponse(200, apk.inputStream(), apk.size.toLong())
                }
            }
        })
        val output = ByteArrayOutputStream()
        val progress = mutableListOf<Int>()
        client.download(release, output) { progress += it }
        assertContentEquals(apk, output.toByteArray())
        assertEquals(0, progress.first())
        assertEquals(100, progress.last())
        assertEquals(3, urls.size)
    }

    @Test fun untrustedDowngradeAndUserinfoRedirectsAreNeverRequested() {
        val badLocations = listOf("http://release-assets.githubusercontent.com/file", "https://evil.example/file",
            "https://api.github.com.evil.example/file", "https://token@release-assets.githubusercontent.com/file",
            "https://release-assets.githubusercontent.com:444/file", "https://api.github.com/repos/other/repo/file",
            "$root/../other/releases/assets/123", "$root/releases/%61ssets/123", "$root/releases/assets%2f123")
        for (location in badLocations) {
            var requests = 0
            val client = GitHubReleaseClient(UpdateHttpTransport { url, headers ->
                requests++
                if (url == root) {
                    repository()
                } else UpdateHttpResponse(302, location = location)
            })
            assertFailsWith<AppUpdateException> { client.download(release, ByteArrayOutputStream()) }
            assertEquals(2, requests)
        }
    }

    @Test fun redirectLoopIsBoundedAndAuthorizationNeverReturnsAfterAssetHop() {
        val seen = mutableListOf<Pair<String, String?>>()
        val client = GitHubReleaseClient(UpdateHttpTransport { url, headers ->
            seen += url to headers["Authorization"]
            when (url) {
                root -> repository()
                "$root/releases/assets/123" -> UpdateHttpResponse(302, location = "https://objects.githubusercontent.com/fixture")
                else -> UpdateHttpResponse(302, location = "$root/releases/assets/123")
            }
        })
        assertFailsWith<AppUpdateException> { client.download(release, ByteArrayOutputStream()) }
        assertEquals(5, seen.size)
        assertTrue(seen.all { it.second == null })
    }

    @Test fun wrongDigestTruncationAndOversizedStreamsNeverComplete() {
        val badBodies = listOf(apk.copyOf().also { it[0] = 42 }, apk.copyOf(apk.size - 1), apk + byteArrayOf(0))
        for (body in badBodies) {
            val progress = mutableListOf<Int>()
            val client = GitHubReleaseClient(transport = UpdateHttpTransport { url, _ ->
                if (url == root) repository() else UpdateHttpResponse(200, body.inputStream())
            })
            assertFailsWith<AppUpdateException> { client.download(release, ByteArrayOutputStream()) { progress += it } }
            assertFalse(100 in progress)
        }
    }

    @Test fun apkMustBeForSamePackageHigherCodeAndExactSignerSet() {
        val installed = ApkIdentity("com.qbiexyz.mypocketfinance", 2, setOf("stable-key"))
        val correct = installed.copy(versionCode = 3)
        ApkUpdateValidation.verify(correct, installed)
        for (wrong in listOf(correct.copy(packageName = "wrong.package"), correct.copy(versionCode = 2),
            correct.copy(versionCode = 1), correct.copy(signerSha256 = setOf("other-key")),
            correct.copy(signerSha256 = emptySet()), correct.copy(signerSha256 = setOf("stable-key", "extra-key")))) {
            assertFailsWith<AppUpdateException> { ApkUpdateValidation.verify(wrong, installed) }
        }
    }
}
