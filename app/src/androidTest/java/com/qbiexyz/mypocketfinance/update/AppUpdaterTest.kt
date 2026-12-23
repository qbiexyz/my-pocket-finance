package com.qbiexyz.mypocketfinance.update

import android.content.Intent
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest

@RunWith(AndroidJUnit4::class)
class AppUpdaterTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun actualApkHasMatchingSignerAndCannotInstallSameVersion() {
        val inspector = AndroidApkInspector(context)
        val current = inspector.identity(inspector.installedInfo())
        val ownApk = File(context.applicationInfo.sourceDir)
        assertEquals(current, inspector.identity(inspector.archiveInfo(ownApk)))
        assertTrue(current.signerSha256.isNotEmpty())
        try {
            inspector.verify(ownApk, inspector.installedInfo().versionName.orEmpty())
            fail("Same version must not be installed as an update")
        } catch (error: AppUpdateException) { assertTrue(error.message!!.contains("版本")) }
    }

    @Test fun providerExposesOnlyUpdateCacheWithReadOnlyInstallerGrant() {
        val directory = File(context.cacheDir, "updates").apply { mkdirs() }
        val file = File(directory, "update.apk")
        file.writeText("test fixture only")
        try {
            val intent = AppUpdater.installerIntent(context, file)
            assertEquals(Intent.ACTION_VIEW, intent.action)
            assertEquals("application/vnd.android.package-archive", intent.type)
            assertEquals("content", intent.data!!.scheme)
            assertEquals("${context.packageName}.updates", intent.data!!.authority)
            assertTrue(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
            assertEquals(0, intent.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            assertEquals(intent.data, intent.clipData!!.getItemAt(0).uri)
            assertEquals("test fixture only", context.contentResolver.openInputStream(intent.data!!)!!.bufferedReader().use { it.readText() })
            try {
                FileProvider.getUriForFile(context, "${context.packageName}.updates", File(context.filesDir, "private-ledger.json"))
                fail("Private app files must not be exposed")
            } catch (_: IllegalArgumentException) { }
        } finally { file.delete() }
    }

    @Test fun unknownSourcesSettingsTargetsOnlyThisApp() {
        val intent = AppUpdater.permissionIntent(context)
        assertEquals(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, intent.action)
        assertEquals("package:${context.packageName}", intent.dataString)
    }

    @Test fun installerRejectsUnverifiedFileBeforeLaunchingSystemUi() = runBlocking {
        try {
            AppUpdater(context).install(File(context.cacheDir, "updates/update.apk"))
            fail("An arbitrary file must not open the installer")
        } catch (error: AppUpdateException) { assertTrue(error.message!!.contains("先下載")) }
    }

    @Test fun checksPublicUpdateWithoutBackupCredentialsOrAuthorizationHeaders() = runBlocking {
        val requests = mutableListOf<String>()
        val root = "https://api.github.com${GitHubReleaseClient.ROOT}"
        val transport = UpdateHttpTransport { url, headers ->
            requests += url
            assertNull(headers["Authorization"])
            when (url) {
                root -> UpdateHttpResponse(200,
                    """{"private":false,"full_name":"qbiexyz/my-pocket-finance"}""".byteInputStream())
                "$root/releases/latest" -> UpdateHttpResponse(200,
                    """{"draft":false,"prerelease":false,"tag_name":"v99.0.0","assets":[{"id":123,"name":"MyPocketFinance-99.0.0.apk","state":"uploaded","size":1,"digest":"sha256:${"0".repeat(64)}"}]}""".byteInputStream())
                else -> error("Unexpected update URL")
            }
        }
        assertEquals("99.0.0", AppUpdater(context, transport).check()!!.version)
        assertEquals(listOf(root, "$root/releases/latest"), requests)
    }

    @Test fun downloadRejectsCorruptAndSameVersionApksAndRemovesPartialFiles() = runBlocking {
        val version = AndroidApkInspector(context).installedInfo().versionName.orEmpty()
        val apk = File(context.applicationInfo.sourceDir).readBytes()
        for (bytes in listOf("not an apk".toByteArray(), apk)) {
            val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            val transport = UpdateHttpTransport { url, headers ->
                if (url.endsWith(GitHubReleaseClient.ROOT)) {
                    UpdateHttpResponse(200,
                        """{"private":false,"full_name":"qbiexyz/my-pocket-finance"}""".byteInputStream())
                } else {
                    assertNull(headers["Authorization"])
                    UpdateHttpResponse(200, bytes.inputStream(), bytes.size.toLong())
                }
            }
            val manager = AppUpdater(context, transport)
            try {
                manager.download(AppRelease(version, "", 123,
                    "MyPocketFinance-$version.apk", bytes.size.toLong(), hash, "v$version"))
                fail("Invalid or same-version APK must not be ready for installation")
            } catch (error: AppUpdateException) {
                assertTrue(error.message!!.contains(if (bytes === apk) "版本" else "有效"))
            }
            assertFalse(File(context.cacheDir, "updates/pending.apk").exists())
            assertFalse(File(context.cacheDir, "updates/update.apk").exists())
        }
    }
}
