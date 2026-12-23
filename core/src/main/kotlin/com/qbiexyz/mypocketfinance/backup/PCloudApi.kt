package com.qbiexyz.mypocketfinance.backup

import kotlinx.serialization.json.*
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * The OAuth app folder is folder 0. A custom backup location may only be one direct child.
 * A fresh listing resolves the selected directory before each operation. Never accept an
 * unverified file ID from a saved receipt, the restore picker or another account.
 */
class PCloudApi internal constructor(
    private val session: PCloudSession,
    private val folder: String,
    private val wire: PCloudWire
) : CloudDrive {
    constructor(
        session: PCloudSession,
        folder: String = "",
        checkActive: () -> Unit = {},
        onEvent: (CloudEvent) -> Unit = {}
    ) : this(session, folder, PCloudWire(session, checkActive, onEvent))

    init { if (folder.isNotEmpty()) checkName(folder) }

    override fun validate() {
        val account = wire.json(CloudStage.CONFIRM, "userinfo").number("userid")
        if (account != session.userId)
            throw CloudException("pCloud 帳號與授權結果不符，請重新連線", reconnect = true)
    }

    override fun list(): List<CloudFile> = directory()?.files?.values?.toList().orEmpty()

    override fun upload(name: String, bytes: ByteArray): CloudFile {
        checkName(name)
        if (bytes.size !in 1..MAX_SIZE) throw CloudException("上傳檔案大小不正確")
        val target = directory(create = true) ?: malformedCloudResponse()
        target.expect(name, null)
        val response = wire.json(
            CloudStage.UPLOAD, "uploadfile", "folderid" to target.id.toString(),
            "nopartial" to "1", "renameifexists" to "1", file = name to bytes
        )
        val metadata = response.entries("metadata").singleOrNull() as? JsonObject ?: malformedCloudResponse()
        val uploaded = metadata.toFile(target.id)
        if (uploaded.name != name) changed()
        if (uploaded.size != bytes.size.toLong()) malformedCloudResponse()
        return uploaded
    }

    override fun rename(file: CloudFile, name: String, replace: CloudFile?): CloudFile {
        checkName(name)
        if (name.equals(file.name, ignoreCase = true)) changed()
        val target = directory() ?: changed()
        target.expect(file.name, file)
        // renamefile replaces atomically but has no compare-and-swap argument.
        target.expect(name, replace)
        val updated = wire.json(
            CloudStage.MOVE, "renamefile", "fileid" to file.id.toString(), "toname" to name
        ).metadata().toFile(target.id)
        if (updated.name != name || updated.size != file.size || updated.revision != file.revision)
            throw CloudException("pCloud 更新結果待確認，請重試以核對檔案", retryable = true)
        return updated
    }

    override fun delete(file: CloudFile) {
        val target = directory() ?: return
        if (target.files[file.name] == null) return
        target.expect(file.name, file)
        val result = wire.json(CloudStage.CLEANUP, "deletefile", "fileid" to file.id.toString()).metadata()
        if (result.number("fileid") != file.id || result["isdeleted"] != JsonPrimitive(true))
            malformedCloudResponse()
    }

    override fun download(file: CloudFile, maxBytes: Int): ByteArray {
        if (file.size !in 1L..minOf(MAX_SIZE, maxBytes).toLong()) throw CloudException("雲端檔案大小不正確或超過上限")
        (directory() ?: changed()).expect(file.name, file)
        var previousHost: String? = null
        for (attempt in 1..2) {
            val url = link(file.id, previousHost)
            previousHost = url.host
            try {
                return wire.fetch(url, file.size.toInt(), attempt)
            } catch (e: CloudException) {
                // Signed links can expire, including when the network switches mid-transfer.
                // Only these CDN errors use another link and, if necessary, getzip.
                if (e.httpCode !in listOf(401, 403, 404, 410)) {
                    if (attempt == 1 && e.retryable && e.httpCode != 429) continue
                    throw e
                }
            }
        }
        try {
            return wire.archive(file)
        } catch (error: CloudException) {
            if (!error.reconnect && error.httpCode != 403) throw error
            // An optional endpoint can be denied while the OAuth grant is still valid.
            validate()
            throw CloudException("pCloud 下載連結暫時無法使用，請切換網路或稍後重試", retryable = true)
        }
    }

    private fun link(id: Long, previousHost: String?): HttpUrl {
        val response = wire.json(
            CloudStage.DOWNLOAD, "getfilelink", "fileid" to id.toString(), "skipfilename" to "1"
        )
        val hosts = response.entries("hosts").mapNotNull {
            (it as? JsonPrimitive)?.content?.lowercase()?.takeIf(CDN::matches)
        }
        val host = hosts.firstOrNull { it != previousHost } ?: hosts.firstOrNull() ?: malformedCloudResponse()
        val path = response.field("path")
        if (!path.startsWith('/') || path.startsWith("//") || '\\' in path || '#' in path || path.any { it.code < 32 })
            malformedCloudResponse()
        val url = "https://$host$path".toHttpUrlOrNull() ?: malformedCloudResponse()
        if (url.host != host || url.port != 443 || url.username.isNotEmpty() || url.password.isNotEmpty())
            malformedCloudResponse()
        return url
    }

    private class Directory(val id: Long, val files: Map<String, CloudFile>, val folders: Set<String>) {
        fun expect(name: String, expected: CloudFile?) {
            checkName(name)
            if (files[name] != expected || folders.any { it.equals(name, ignoreCase = true) } ||
                files.keys.any { it != name && it.equals(name, ignoreCase = true) }) changed()
        }
    }

    private fun directory(create: Boolean = false): Directory? {
        val root = children(0)
        val folderId = if (folder.isEmpty()) 0L else {
            val candidates = root.filter { it.field("name").equals(folder, ignoreCase = true) }
            if (candidates.size > 1) changed()
            val child = candidates.singleOrNull() ?: if (create) {
                wire.json(
                    CloudStage.DIRECTORY, "createfolderifnotexists", "folderid" to "0", "name" to folder
                ).metadata()
            } else return null
            if (child.field("name") != folder || !child.directory() || child.number("folderid") <= 0L) changed()
            child.number("folderid")
        }
        val files = linkedMapOf<String, CloudFile>()
        val folders = mutableSetOf<String>()
        val items = if (folderId == 0L) root else children(folderId)
        for (item in items) {
            val name = item.field("name")
            if (item.directory()) folders.add(name)
            else if (files.put(name, item.toFile(folderId)) != null) changed()
        }
        return Directory(folderId, files, folders)
    }

    private fun children(id: Long): List<JsonObject> {
        val meta = wire.json(CloudStage.LIST, "listfolder", "folderid" to id.toString()).metadata()
        if (!meta.directory() || (id != 0L && meta.number("folderid") != id)) malformedCloudResponse()
        return meta.entries("contents").map { it as? JsonObject ?: malformedCloudResponse() }
    }

    private fun JsonObject.metadata() = this["metadata"] as? JsonObject ?: malformedCloudResponse()

    private fun JsonObject.directory(): Boolean = (this["isfolder"] as? JsonPrimitive)?.booleanOrNull
        ?: malformedCloudResponse()

    private fun JsonObject.toFile(parent: Long): CloudFile {
        if (this.directory() || (parent != 0L && number("parentfolderid") != parent)) malformedCloudResponse()
        val hash = (this["hash"] as? JsonPrimitive)?.content ?: malformedCloudResponse()
        val item = CloudFile(number("fileid"), field("name"), number("size"), hash, number("modified"))
        if (item.id <= 0 || item.size < 0 || item.modified < 0 || hash.toULongOrNull() == null)
            malformedCloudResponse()
        return item
    }

    private companion object {
        const val MAX_SIZE = 32 * 1024 * 1024
        val CDN = Regex("""(?:[a-z0-9-]{1,63}\.)+pcloud\.(?:com|link)""")

        fun checkName(name: String) {
            if (name.isBlank() || name != name.trim() || name == "." || name == ".." ||
                name.toByteArray().size > 255 || name.any { it == '/' || it == '\\' || it.isISOControl() })
                throw CloudException("請使用單一資料夾名稱或檔名")
        }

        fun changed(): Nothing = throw CloudException("雲端檔案已變更或有同名項目，請重新讀取版本")
    }
}
