package com.qbiexyz.mypocketfinance.backup

/** Identifiers belong to a single connection. The server's revision can exceed a signed Long. */
data class CloudFile(
    val id: Long,
    val name: String,
    val size: Long,
    val revision: String,
    val modified: Long
)

/** Bound to one OAuth account and one folder. All operations use unescaped leaf names. */
interface CloudDrive {
    fun validate()
    fun list(): List<CloudFile>
    fun upload(name: String, bytes: ByteArray): CloudFile
    fun rename(file: CloudFile, name: String, replace: CloudFile? = null): CloudFile
    fun download(file: CloudFile, maxBytes: Int): ByteArray
    fun delete(file: CloudFile)
}

class CloudException(
    message: String,
    val retryable: Boolean = false,
    val reconnect: Boolean = false,
    val httpCode: Int? = null
) : java.io.IOException(message)

/** Diagnostics must not contain file names, raw URLs, account identifiers or response text. */
enum class CloudStage(val label: String) {
    DIRECTORY("檢查資料夾"), LIST("讀取版本"), UPLOAD("上傳暫存檔"),
    VERIFY_TEMP("讀回暫存檔"), MOVE("移至正式檔名"), VERIFY_FINAL("驗證正式檔"),
    CONFIRM("核對雲端版本"), DOWNLOAD("下載備份"), CLEANUP("清理檔案")
}

data class CloudEvent(
    val stage: CloudStage,
    val elapsedMs: Long,
    val httpCode: Int?,
    val running: Boolean,
    val attempt: Int
)
