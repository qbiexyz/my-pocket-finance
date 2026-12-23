package com.qbiexyz.mypocketfinance.backup

import com.qbiexyz.mypocketfinance.core.*
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.time.Instant
import java.util.Base64
import java.util.UUID
import java.util.zip.DeflaterOutputStream
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import kotlin.test.*
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString

class BackupCryptoTest {
    private val password = "離線可復原的長密碼-2026".toCharArray()

    @Test fun readsIndependentV1FixtureWithoutRewritingItsContents() {
        // Synthetic fixture generated separately with the V1 layout and Node's crypto library.
        val v1 = Base64.getDecoder().decode(
            "TVBGQktVUDEAAAABAAknwAAAADjxVRkca+8XDSdZLwF9ITNMnrO2sDaZhYoS1o15B93kzCYDZwD866Q5" +
                "PETCfjbmoiidRwLJ98ItfpOxsD0dLFsmTNNaiU/W/fyNTJiZ2dMzQunE0/f7Ub8NddTokbIZPgKfzgui"
        )
        val secret = "sample-pass-v1".toCharArray()
        val plain = BackupCrypto.decrypt(v1, secret)
        assertEquals("""{"schemaVersion":10,"exportedAt":"2026-01-01T00:00:00Z"}""", plain.decodeToString())
        assertTrue(Ledger.validate(LedgerJson.format.decodeFromString<LedgerSnapshot>(plain.decodeToString())).isEmpty())
        v1[v1.lastIndex] = (v1.last().toInt() xor 1).toByte()
        assertFailsWith<InvalidBackupException> { BackupCrypto.decrypt(v1, secret) }
    }

    @Test fun v2RoundTripsSyntheticLedgerAndMeasuresEncodedSizes() {
        val start = Instant.parse("2025-01-01T00:00:00Z")
        val snapshot = LedgerSnapshot(
            exportedAt = "2026-01-01T00:00:00Z",
            accounts = listOf(Account("cash", "合成帳戶", AccountKind.CASH)),
            categories = listOf(Category("meal", "合成分類", "餐飲")),
            transactions = List(2_000) { index ->
                val time = start.plusSeconds(index * 15_000L).toString()
                Transaction(UUID.nameUUIDFromBytes("sample-$index".toByteArray()).toString(),
                    time.take(10), TransactionType.EXPENSE, "測試餐飲 ${index % 17}", 100L + index * 23L % 40_000,
                    fromAccountId = "cash", categoryId = "meal", createdAt = time, updatedAt = time)
            }
        )
        assertTrue(Ledger.validate(snapshot).isEmpty())
        val plain = LedgerJson.format.encodeToString(snapshot).toByteArray()
        val v1Bytes = plain.size + BackupCrypto.HEADER_BYTES + 16
        val started = System.nanoTime()
        val v2 = BackupCrypto.encrypt(plain, password)
        val encoded = System.nanoTime()
        val restored = BackupCrypto.decrypt(v2, password)
        val decoded = System.nanoTime()
        assertEquals(2, ByteBuffer.wrap(v2).getInt(8))
        assertTrue(v2.size < v1Bytes)
        assertContentEquals(plain, restored)
        assertEquals(snapshot, LedgerJson.format.decodeFromString<LedgerSnapshot>(restored.decodeToString()))
        println("Synthetic MPF rows=2000 v1Bytes=$v1Bytes v2Bytes=${v2.size} " +
            "encodeMs=${(encoded - started) / 1_000_000} decodeMs=${(decoded - encoded) / 1_000_000}")
    }

    @Test fun v2AcceptsEmptyAndMaximumIncompressiblePayloads() {
        val max = kotlin.random.Random(123).nextBytes(BackupCrypto.MAX_PLAINTEXT_BYTES)
        for (plain in listOf(byteArrayOf(), max)) {
            val encrypted = BackupCrypto.encrypt(plain, password)
            assertTrue(encrypted.size <= BackupCrypto.MAX_ENCRYPTED_BYTES)
            assertContentEquals(plain, BackupCrypto.decrypt(encrypted, password))
        }
    }

    @Test fun v2RejectsAuthenticatedBadLengthsIncompleteAndExtraStreams() {
        val buffer = ByteArrayOutputStream()
        DeflaterOutputStream(buffer).use { it.write(ByteArray(4096)) }
        val stream = buffer.toByteArray()
        // Authenticate the malformed payloads so each exercise reaches the bounded decoder.
        val random = SecureRandom()
        val salt = ByteArray(16).also(random::nextBytes)
        val key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(PBEKeySpec(password, salt, 600_000, 256)).encoded
        fun reject(length: Int, bytes: ByteArray = stream) {
            val nonce = ByteArray(12).also(random::nextBytes)
            val header = ByteBuffer.allocate(48).put("MPFBKUP1".toByteArray()).putInt(2)
                .putInt(600_000).putInt(4 + bytes.size).put(salt).put(nonce).array()
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
            cipher.updateAAD(header)
            val file = header + cipher.doFinal(ByteBuffer.allocate(4).putInt(length).array() + bytes)
            assertFailsWith<InvalidBackupException> { BackupCrypto.decrypt(file, password) }
        }
        reject(-1)
        reject(BackupCrypto.MAX_PLAINTEXT_BYTES + 1)
        reject(4095)
        reject(4097)
        reject(4096, stream.copyOf(stream.size - 1))
        reject(4096, stream + stream)
        reject(4096, ByteArray(stream.size))
    }

    @Test fun portableRoundTripUsesIndependentRandomness() {
        val plain = "{\"帳戶\":\"銀行\",\"餘額\":123456}".toByteArray()
        val first = BackupCrypto.encrypt(plain, password)
        val second = BackupCrypto.encrypt(plain, password)
        assertFalse(first.contentEquals(second))
        assertContentEquals(plain, BackupCrypto.decrypt(first, password.copyOf()))
        assertContentEquals(plain, BackupCrypto.decrypt(second, password.copyOf()))
    }

    @Test fun wrongPasswordAndTamperedPayloadAreRejected() {
        val original = BackupCrypto.encrypt(byteArrayOf(1, 2, 3), password)
        assertFailsWith<InvalidBackupException> { BackupCrypto.decrypt(original, "wrong-password".toCharArray()) }
        val tampered = original.copyOf().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() }
        assertFailsWith<InvalidBackupException> { BackupCrypto.decrypt(tampered, password) }
        // The salt and nonce form part of the authenticated metadata.
        val changedSalt = original.copyOf().also { it[20] = (it[20].toInt() xor 1).toByte() }
        assertFailsWith<InvalidBackupException> { BackupCrypto.decrypt(changedSalt, password) }
        val relabeled = original.copyOf().also { ByteBuffer.wrap(it).putInt(8, 1) }
        assertFailsWith<InvalidBackupException> { BackupCrypto.decrypt(relabeled, password) }
    }

    @Test fun hostileMetadataAndTruncationAreRejectedBeforeKdf() {
        val encrypted = BackupCrypto.encrypt(byteArrayOf(5), password)
        listOf(8 to 3, 12 to Int.MAX_VALUE, 16 to Int.MAX_VALUE, 16 to -1).forEach { (offset, value) ->
            val changed = encrypted.copyOf().also { ByteBuffer.wrap(it).putInt(offset, value) }
            assertFailsWith<InvalidBackupException> { BackupCrypto.decrypt(changed, password) }
        }
        assertFailsWith<InvalidBackupException> { BackupCrypto.decrypt(encrypted.copyOf(encrypted.size - 1), password) }
        assertFailsWith<InvalidBackupException> { BackupCrypto.decrypt(ByteArray(1), password) }
    }

    @Test fun oversizedInputAndEmptyPasswordAreRejected() {
        assertFailsWith<IllegalArgumentException> { BackupCrypto.encrypt(ByteArray(BackupCrypto.MAX_PLAINTEXT_BYTES + 1), password) }
        assertFailsWith<IllegalArgumentException> { BackupCrypto.encrypt(byteArrayOf(1), charArrayOf()) }
    }

    @Test fun eightCharacterPasswordRoundTripsAndNewPasswordBoundsAreEnforced() {
        val plain = "eight-character backup".toByteArray()
        val password = "test1234".toCharArray()
        assertContentEquals(plain, BackupCrypto.decrypt(BackupCrypto.encrypt(plain, password), password))
        assertFailsWith<IllegalArgumentException> { BackupCrypto.encrypt(plain, "1234567".toCharArray()) }
        assertFailsWith<IllegalArgumentException> { BackupCrypto.encrypt(plain, CharArray(1025) { 'a' }) }
    }
}
