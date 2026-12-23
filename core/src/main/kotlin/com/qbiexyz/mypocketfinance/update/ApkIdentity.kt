package com.qbiexyz.mypocketfinance.update

data class ApkIdentity(val packageName: String, val versionCode: Long, val signerSha256: Set<String>)

/** Installer checks remain authoritative; these checks reject the wrong artifact before prompting. */
object ApkUpdateValidation {
    fun verify(candidate: ApkIdentity, installed: ApkIdentity) {
        if (candidate.packageName != installed.packageName) throw AppUpdateException("APK 套件不符，無法更新此 App")
        if (candidate.versionCode <= installed.versionCode) throw AppUpdateException("APK 版本未高於目前版本，已停止安裝")
        if (candidate.signerSha256.isEmpty() || candidate.signerSha256 != installed.signerSha256) {
            throw AppUpdateException("APK 簽章與目前 App 不符，已停止安裝")
        }
    }
}
