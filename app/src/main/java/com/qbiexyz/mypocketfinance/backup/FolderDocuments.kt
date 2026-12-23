package com.qbiexyz.mypocketfinance.backup

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import java.io.ByteArrayOutputStream

/** All paths for replacement are resolved relative to the user-selected tree. */
internal interface FolderDocuments {
    fun select(tree: Uri): String
    fun release(tree: Uri)
    fun find(tree: Uri, name: String): Uri?
    fun create(tree: Uri, name: String): Uri
    fun rename(file: Uri, name: String): Uri
    fun delete(file: Uri)
    fun write(file: Uri, data: ByteArray)
    fun read(file: Uri): ByteArray
}

internal class SafFolderDocuments(private val resolver: ContentResolver) : FolderDocuments {
    private val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

    override fun select(tree: Uri): String {
        require(tree.scheme == ContentResolver.SCHEME_CONTENT && DocumentsContract.isTreeUri(tree))
        resolver.takePersistableUriPermission(tree, flags)
        val root = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val columns = arrayOf(Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_FLAGS)
        return checkNotNull(resolver.query(root, columns, null, null, null)).use {
            check(it.moveToFirst() && it.getString(1) == Document.MIME_TYPE_DIR)
            if (it.getInt(2) and Document.FLAG_DIR_SUPPORTS_CREATE == 0)
                throw FolderBackupException("此資料夾無法新增檔案，請選擇其他手機資料夾")
            it.getString(0)?.takeIf(String::isNotBlank) ?: "手機資料夾"
        }
    }

    override fun release(tree: Uri) {
        if (resolver.persistedUriPermissions.any { it.uri == tree }) {
            resolver.releasePersistableUriPermission(tree, flags)
        }
    }

    override fun find(tree: Uri, name: String): Uri? {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME)
        return checkNotNull(resolver.query(children, columns, null, null, null)).use { rows ->
            check(!rows.extras.getBoolean(DocumentsContract.EXTRA_LOADING))
            var result: Uri? = null
            while (rows.moveToNext()) {
                val label = rows.getString(1) ?: continue
                if (!label.equals(name, ignoreCase = true)) continue
                if (result != null || label != name)
                    throw FolderBackupException("資料夾有重複或相似檔名，請選擇其他資料夾")
                result = DocumentsContract.buildDocumentUriUsingTree(tree, rows.getString(0))
            }
            result
        }
    }

    override fun create(tree: Uri, name: String): Uri {
        val root = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        return checkNotNull(DocumentsContract.createDocument(resolver, root, "application/zip", name))
    }

    override fun rename(file: Uri, name: String): Uri =
        checkNotNull(DocumentsContract.renameDocument(resolver, file, name))

    override fun delete(file: Uri) {
        check(DocumentsContract.deleteDocument(resolver, file))
    }

    override fun write(file: Uri, data: ByteArray) {
        checkNotNull(resolver.openOutputStream(file, "wt")).use { it.write(data) }
    }

    override fun read(file: Uri): ByteArray {
        require(file.scheme == ContentResolver.SCHEME_CONTENT)
        return checkNotNull(resolver.openInputStream(file)).use { input ->
            val bytes = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                if (n == 0 || bytes.size() + n > LedgerZip.MAX_BYTES)
                    throw FolderBackupException("無法讀取 ZIP 或檔案超過備份大小上限")
                bytes.write(buffer, 0, n)
            }
            bytes.toByteArray()
        }
    }
}
