package com.qbiexyz.mypocketfinance.backup

import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CancellationException
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.*

class PCloudApiTest {
    private val session = PCloudSession(42, 2, "synthetic-grant")
    private val item = CloudFile(11, "帳本.zip", 4L, "13292279957849159146", 326)
    private val bytes = byteArrayOf(1, 2, 3, 4)
    private val folder = """{"isfolder":true,"folderid":5,"parentfolderid":0,"name":"my finance"}"""
    private val link = """{"result":0,"hosts":["a.pcloud.com","b.pcloud.link"],"path":"/temporary/path"}"""
    private val account = """{"result":0,"userid":42}"""
    private val sent = mutableListOf<Request>()
    private val events = mutableListOf<CloudEvent>()

    private fun directory(id: Long = 0, vararg entries: String) =
        """{"result":0,"metadata":{"isfolder":true,"folderid":$id,"contents":[${entries.joinToString(",")}]}}"""
    private fun meta(file: CloudFile = item, parent: Long = 0) =
        """{"name":"${file.name}","isfolder":false,"fileid":${file.id},"size":${file.size},"hash":${file.revision},"parentfolderid":$parent,"modified":${file.modified}}"""
    private fun Request.fields() = Buffer().also { body!!.writeTo(it) }.readUtf8()
    private val Request.methodName get() = url.encodedPath.substringAfterLast('/')

    /** Each reply is consumed in order. The fake request executor cannot make network calls. */
    private fun drive(vararg replies: Any, subfolder: String = "", check: () -> Unit = {}): CloudDrive {
        val queue = ArrayDeque(replies.toList())
        return PCloudApi(session, subfolder, PCloudWire(session, check, events::add) { request ->
            sent.add(request)
            assertTrue(request.url.isHttps)
            assertEquals("close", request.header("Connection"))
            if (request.method == "GET") {
                assertNull(request.header("Authorization"))
            } else {
                assertEquals("eapi.pcloud.com", request.url.host)
                assertEquals("Bearer ${session.token}", request.header("Authorization"))
                assertTrue(request.url.query == null)
            }
            val reply = queue.removeFirst()
            if (reply is IOException) throw reply
            val body = when (reply) {
                is ByteArray -> reply
                is String -> reply.toByteArray()
                else -> byteArrayOf()
            }
            Response.Builder().request(request).code(reply as? Int ?: 200).message("")
                .protocol(Protocol.HTTP_1_1).body(body.toResponseBody()).build()
        })
    }

    @Test fun resolvesOnlyConfiguredChildAndCreatesItOnlyWhenWriting() {
        val root = directory(0, meta())
        val api = drive(account, root, root, """{"result":0,"metadata":$folder}""", directory(5),
            """{"result":0,"metadata":[${meta(item, 5)}]}""", subfolder = "my finance")
        api.validate()
        assertTrue(api.list().isEmpty())
        assertEquals(item, api.upload(item.name, bytes))
        assertEquals(listOf("userinfo", "listfolder", "listfolder", "createfolderifnotexists", "listfolder", "uploadfile"),
            sent.map { it.methodName })
        assertTrue(sent[3].fields().contains("folderid=0&name=my%20finance"))
        assertTrue(sent[4].fields().contains("folderid=5"))
        assertTrue(sent[5].body!!.isOneShot())
        val fields = sent[5].fields()
        for (part in listOf("nopartial", "renameifexists", "folderid", item.name, "timestamp")) assertContains(fields, part)
        assertEquals(2 * sent.size, events.size)
        assertFalse(events.toString().contains(item.name))
        assertFalse(events.toString().contains(session.token))
    }

    @Test fun noFolderTraversalOrMutationFromForgedReceiptsOrAmbiguousNames() {
        for (path in listOf("..", "/other", "a/b", "a\\b", "a\nb", "a ", ".")) {
            assertFailsWith<CloudException> { drive(subfolder = path) }
            assertFailsWith<CloudException> { drive().upload(path, bytes) }
        }
        val root = directory(0, folder, meta())
        val foreign = directory(5, meta(item, 9))
        assertFailsWith<CloudException> { drive(root, foreign, subfolder = "my finance").list() }
        assertFailsWith<CloudException> { drive(root, directory(5), subfolder = "my finance").download(item, 10) }
        assertFailsWith<CloudException> { drive(root).delete(item.copy(revision = "1")) }
        assertFailsWith<CloudException> { drive(root).rename(item.copy(id = 99L), "new") }
        assertFailsWith<CloudException> { drive(root).upload("帳本.ZIP", bytes) }
        assertFailsWith<CloudException> { drive(root).rename(item, "my finance") }
        assertTrue(sent.all { it.methodName == "listfolder" })
    }

    @Test fun explicitReplaceRequiresOriginalIdentityAndDeleteUsesFreshListing() {
        val old = item.copy(id = 17, name = "previous.zip")
        val target = item.copy(name = old.name)
        val root = directory(0, meta(), meta(old))
        assertFailsWith<CloudException> { drive(root).rename(item, target.name) }
        assertFailsWith<CloudException> { drive(root).rename(item, target.name, old.copy(modified = 8)) }
        val api = drive(root, """{"result":0,"metadata":${meta(target)}}""",
            directory(0, meta(target)), """{"result":0,"metadata":{"fileid":11,"isdeleted":true}}""")
        assertEquals(target, api.rename(item, target.name, old))
        api.delete(target)
        assertEquals(1, sent.count { it.methodName == "renamefile" })
        assertEquals(1, sent.count { it.methodName == "deletefile" })
        assertTrue(sent.last().fields().contains("fileid=11"))
    }

    @Test fun consecutiveListingsAndUploadDoNotReuseAStaleConnection() {
        val root = directory(0, folder)
        val empty = directory(5)
        val uploaded = """{"result":0,"metadata":[${meta(item, 5)}]}"""
        val api = drive(root, empty, root, empty, uploaded, subfolder = "my finance")
        assertTrue(api.list().isEmpty())
        assertEquals(item, api.upload(item.name, bytes))
        assertEquals(List(4) { "listfolder" } + "uploadfile", sent.map { it.methodName })
        assertTrue(sent.last().body!!.isOneShot())
        assertTrue(events.filter { it.running }.all { it.attempt == 1 })
    }

    @Test fun aLostWriteNeverReplaysAndTransientReadsHaveOneRetry() {
        val lost = IOException("connection lost: ${session.token}")
        val failure = assertFailsWith<CloudException> { drive(503, directory(), lost).upload(item.name, bytes) }
        assertTrue(failure.retryable)
        assertNull(failure.cause)
        assertFalse(failure.toString().contains(session.token))
        assertEquals(listOf("listfolder", "listfolder", "uploadfile"), sent.map { it.methodName })
        assertEquals(listOf(1, 2, 1), events.filter { it.running }.map { it.attempt })
        val denied = assertFailsWith<CloudException> { drive("""{"result":2000}""").validate() }
        assertTrue(denied.reconnect)
        val wrong = assertFailsWith<CloudException> { drive("""{"result":0,"userid":3}""").validate() }
        assertTrue(wrong.reconnect)
        val space = assertFailsWith<CloudException> { drive(directory(), """{"result":2008}""").upload(item.name, bytes) }
        assertFalse(space.retryable)
        assertFalse(space.reconnect)
        val previous = sent.size
        assertFailsWith<CancellationException> { drive(check = { throw CancellationException() }).list() }
        assertEquals(previous, sent.size)
    }

    @Test fun downloadRefreshesLinkWithoutSendingAccessTokenAndChecksSize() {
        val root = directory(0, meta())
        assertContentEquals(bytes, drive(root, link, 410, link, bytes).download(item, 4))
        assertEquals(listOf("a.pcloud.com", "b.pcloud.link"), sent.filter { it.method == "GET" }.map { it.url.host })
        assertFailsWith<CloudException> { drive().download(item, 3) }
        assertFailsWith<CloudException> { drive(root, link, bytes + 1).download(item, 4) }
        assertFailsWith<CloudException> { drive(root, link, byteArrayOf(1)).download(item, 4) }
        assertFailsWith<CloudException> { drive(root, link.replace("pcloud.", "pcloud.fake.")).download(item, 4) }
        assertFailsWith<CloudException> { drive(root, link.replace("/temporary", "//example.test")).download(item, 4) }
        assertFailsWith<CloudException> { drive(root, link, 302).download(item, 4) }
    }

    @Test fun fallbackReadsExactlyOneFileAndConfirmsLoginBeforeRequestingReconnect() {
        val root = directory(0, meta())
        val outer = archive()
        assertContentEquals(bytes, drive(root, link, 410, link, 410, outer).download(item, 4))
        assertEquals("getzip", sent.last().methodName)
        assertEquals("fileids=11", sent.last().fields())
        val valid = assertFailsWith<CloudException> {
            drive(root, link, 403, link, 410, 401, account).download(item, 4)
        }
        assertFalse(valid.reconnect)
        assertTrue(valid.retryable)
        val revoked = assertFailsWith<CloudException> {
            drive(root, link, 403, link, 410, 403, 401).download(item, 4)
        }
        assertTrue(revoked.reconnect)
    }

    @Test fun detectsBadCrcUnsafeMembersAndTruncationIncludingStoredDataDescriptors() {
        val stored = storedDescriptor()
        assertContentEquals(bytes, unpackCloudFile(stored, item) {})
        assertContentEquals(bytes, unpackCloudFile(archive(), item) {})
        for (bad in listOf(stored.copyOf().apply { this[30 + item.name.toByteArray().size]++ },
            archive(extra = true), archive("../sibling"), stored.dropLast(1).toByteArray(), byteArrayOf())) {
            assertFailsWith<CloudException> { unpackCloudFile(bad, item) {} }
        }
    }

    private fun archive(name: String = item.name, extra: Boolean = false, stored: Boolean = false): ByteArray {
        val result = ByteArrayOutputStream()
        ZipOutputStream(result).use { zip ->
            zip.putNextEntry(ZipEntry(name).apply {
                if (stored) {
                    method = ZipEntry.STORED
                    size = item.size
                    compressedSize = item.size
                    crc = CRC32().apply { update(bytes) }.value
                }
            })
            zip.write(bytes)
            zip.closeEntry()
            if (extra) zip.putNextEntry(ZipEntry("unexpected"))
        }
        return result.toByteArray()
    }

    private fun storedDescriptor(): ByteArray {
        val source = archive(stored = true)
        val input = ByteBuffer.wrap(source).order(ByteOrder.LITTLE_ENDIAN)
        val index = input.getInt(source.size - 6)
        val output = ByteBuffer.allocate(source.size + 16).order(ByteOrder.LITTLE_ENDIAN)
        output.put(source, 0, index).putInt(0x08074b50).put(source, 14, 12)
            .put(source, index, source.size - index)
        output.putInt(output.capacity() - 6, index + 16)
        output.putShort(6, (input.getShort(6).toInt() or 8).toShort())
        output.putShort(index + 24, output.getShort(6))
        for (offset in listOf(14, 18, 22)) output.putInt(offset, 0)
        return output.array()
    }
}
