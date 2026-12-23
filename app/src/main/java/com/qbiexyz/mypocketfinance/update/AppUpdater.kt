package com.qbiexyz.mypocketfinance.update

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

enum class InstallAction { OPENED_INSTALLER, NEEDS_PERMISSION }

class AppUpdater(
    context: Context,
    private val transport: UpdateHttpTransport = GitHubUpdateTransport()
) {
    private val context = context.applicationContext
    private val inspector = AndroidApkInspector(this.context)
    private val directory get() = File(context.cacheDir, "updates")
    private var verified: Pair<File, AppRelease>? = null
    val currentVersion: String get() = inspector.installedInfo().versionName.orEmpty()

    suspend fun check(): AppRelease? = guarded {
        runInterruptible(Dispatchers.IO) { GitHubReleaseClient(transport).check(currentVersion) }
    }

    suspend fun download(release: AppRelease, onProgress: (Int) -> Unit = {}): File = guarded {
        runInterruptible(Dispatchers.IO) {
            verified = null
            if (!directory.isDirectory && !directory.mkdirs()) throw AppUpdateException("無法建立更新暫存空間")
            if (directory.usableSpace < release.size + 10 * 1024 * 1024) {
                throw AppUpdateException("手機可用空間不足，請清出空間後再下載")
            }
            // Android's archive parser expects an .apk suffix even before installation.
            val partial = File(directory, "pending.apk")
            val apk = File(directory, "update.apk")
            partial.delete()
            apk.delete()
            try {
                partial.outputStream().use { GitHubReleaseClient(transport).download(release, it, onProgress) }
                inspector.verify(partial, release.version)
                if (!partial.renameTo(apk)) throw AppUpdateException("無法保存更新 APK，請重新下載")
                verified = apk to release
                apk
            } finally { partial.delete() }
        }
    }

    /** Returns after opening the system UI; permission approval never implies approval to install. */
    suspend fun install(file: File): InstallAction = guarded {
        withContext(Dispatchers.IO) {
            val cached = verified ?: throw AppUpdateException("請先下載並驗證更新 APK")
            if (file.canonicalFile != File(directory, "update.apk").canonicalFile ||
                file.canonicalFile != cached.first.canonicalFile || !file.isFile || file.length() != cached.second.size) {
                throw AppUpdateException("更新暫存檔案已失效，請重新下載")
            }
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count == -1) break
                    digest.update(buffer, 0, count)
                }
            }
            if (!MessageDigest.isEqual(digest.digest(), GitHubReleaseClient.hexBytes(cached.second.sha256))) {
                verified = null
                file.delete()
                throw AppUpdateException("更新 APK 校驗失敗，請重新下載")
            }
            inspector.verify(file, cached.second.version)
        }
        withContext(Dispatchers.Main) {
            if (!context.packageManager.canRequestPackageInstalls()) {
                context.startActivity(permissionIntent(context))
                InstallAction.NEEDS_PERMISSION
            } else {
                context.startActivity(installerIntent(context, file))
                InstallAction.OPENED_INSTALLER
            }
        }
    }

    private suspend fun <T> guarded(block: suspend () -> T): T = try { block() }
    catch (error: CancellationException) { throw error }
    catch (error: AppUpdateException) { throw error }
    catch (_: java.net.SocketTimeoutException) { throw AppUpdateException("GitHub 連線逾時，請稍後重試") }
    catch (_: java.io.IOException) { throw AppUpdateException("更新連線或檔案存取失敗，請檢查網路與手機空間後重試") }
    catch (_: android.content.ActivityNotFoundException) { throw AppUpdateException("找不到系統安裝畫面，請在 GitHub 下載 APK 後手動安裝") }
    catch (_: Exception) { throw AppUpdateException("無法完成更新，請重新檢查更新或在 GitHub 下載 APK") }

    companion object {
        internal fun permissionIntent(context: Context) = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        internal fun installerIntent(context: Context, file: File): Intent {
            val expected = File(context.cacheDir, "updates/update.apk").canonicalFile
            if (file.canonicalFile != expected) throw AppUpdateException("更新 APK 路徑不正確")
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", file)
            return Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                clipData = ClipData.newRawUri("MyPocketFinance update", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
    }
}

internal class AndroidApkInspector(private val context: Context) {
    @Suppress("DEPRECATION")
    private val signatureFlags: Int get() = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES

    @Suppress("DEPRECATION")
    fun installedInfo(): PackageInfo = context.packageManager.getPackageInfo(context.packageName, signatureFlags)

    @Suppress("DEPRECATION")
    fun archiveInfo(file: File): PackageInfo = context.packageManager.getPackageArchiveInfo(file.absolutePath, signatureFlags)
        ?: throw AppUpdateException("下載的檔案不是有效的 Android APK")

    fun verify(file: File, expectedVersion: String) {
        val candidate = archiveInfo(file)
        if (candidate.versionName != expectedVersion) throw AppUpdateException("APK 版本與 GitHub 發布資訊不符")
        ApkUpdateValidation.verify(identity(candidate), identity(installedInfo()))
    }

    @Suppress("DEPRECATION")
    fun identity(info: PackageInfo): ApkIdentity {
        val signers = if (Build.VERSION.SDK_INT >= 28) info.signingInfo?.apkContentsSigners else info.signatures
        val hashes = signers.orEmpty().map { signature ->
            MessageDigest.getInstance("SHA-256").digest(signature.toByteArray()).joinToString("") { "%02x".format(it) }
        }.toSet()
        val version = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
        return ApkIdentity(info.packageName, version, hashes)
    }
}
