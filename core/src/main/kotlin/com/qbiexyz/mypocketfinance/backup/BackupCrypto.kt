package com.qbiexyz.mypocketfinance.backup

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.zip.DataFormatException
import java.util.zip.DeflaterOutputStream
import java.util.zip.Inflater
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** Portable, authenticated backup format. No device-specific secret is needed to restore. */
object BackupCrypto {
    const val MIN_PASSWORD_LENGTH = 8
    const val MAX_PASSWORD_LENGTH = 1024
    const val MAX_PLAINTEXT_BYTES = 8 * 1024 * 1024
    const val HEADER_BYTES = 48
    // Allow the zlib framing and worst-case expansion of an incompressible 8 MiB input.
    private const val MAX_PACKED_BYTES = MAX_PLAINTEXT_BYTES + 64 * 1024
    const val MAX_ENCRYPTED_BYTES = MAX_PACKED_BYTES + HEADER_BYTES + 16
    private const val LEGACY_VERSION = 1
    private const val VERSION = 2
    private const val ITERATIONS = 600_000
    private val magic = "MPFBKUP1".toByteArray(Charsets.US_ASCII)

    /** Encrypt directly from the buffer, avoiding a second potentially multi-MiB plaintext copy. */
    private class PackedPayload : ByteArrayOutputStream() {
        fun seal(cipher: Cipher, header: ByteArray): ByteArray {
            val result = header.copyOf(header.size + count + 16)
            check(cipher.doFinal(buf, 0, count, result, header.size) == count + 16)
            return result
        }
        fun wipe() = buf.fill(0)
    }

    fun encrypt(plain: ByteArray, password: CharArray): ByteArray {
        require(plain.size <= MAX_PLAINTEXT_BYTES) { "備份超過 8 MiB 上限" }
        require(password.size in MIN_PASSWORD_LENGTH..MAX_PASSWORD_LENGTH) { "復原密碼須為 8–1024 個字元" }
        val random = SecureRandom()
        val salt = ByteArray(16).also(random::nextBytes)
        val nonce = ByteArray(12).also(random::nextBytes)
        // V2 keeps the authenticated envelope. Inside it are a big-endian length and one zlib stream.
        val packed = PackedPayload()
        val key = derive(password, salt)
        return try {
            packed.write(ByteBuffer.allocate(4).putInt(plain.size).array())
            DeflaterOutputStream(packed).use { it.write(plain) }
            require(packed.size() <= MAX_PACKED_BYTES) { "壓縮後的備份超過大小上限" }
            val header = ByteBuffer.allocate(HEADER_BYTES).put(magic).putInt(VERSION)
                .putInt(ITERATIONS).putInt(packed.size()).put(salt).put(nonce).array()
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
            cipher.updateAAD(header)
            packed.seal(cipher, header)
        } finally {
            packed.wipe()
            key.fill(0)
        }
    }

    fun decrypt(encrypted: ByteArray, password: CharArray): ByteArray {
        if (encrypted.size !in (HEADER_BYTES + 16)..MAX_ENCRYPTED_BYTES ||
            password.isEmpty() || password.size > MAX_PASSWORD_LENGTH) throw InvalidBackupException()
        val header = encrypted.copyOfRange(0, HEADER_BYTES)
        val fields = ByteBuffer.wrap(header)
        val storedMagic = ByteArray(8).also(fields::get)
        val version = fields.int
        val iterations = fields.int
        val size = fields.int
        // Bound all unauthenticated fields before allocating memory or deriving a key.
        val validSize = when (version) {
            LEGACY_VERSION -> size in 0..MAX_PLAINTEXT_BYTES
            VERSION -> size in 12..MAX_PACKED_BYTES // length plus at least an empty zlib stream
            else -> false
        }
        if (!storedMagic.contentEquals(magic) || !validSize || iterations != ITERATIONS ||
            encrypted.size != HEADER_BYTES + size + 16) {
            throw InvalidBackupException()
        }
        val salt = ByteArray(16).also(fields::get)
        val nonce = ByteArray(12).also(fields::get)
        val key = derive(password, salt)
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
            cipher.updateAAD(header)
            val payload = cipher.doFinal(encrypted, HEADER_BYTES, encrypted.size - HEADER_BYTES)
            if (version == LEGACY_VERSION) payload
            else try { unpack(payload) } finally { payload.fill(0) }
        } catch (_: GeneralSecurityException) {
            throw InvalidBackupException()
        } finally {
            key.fill(0)
        }
    }

    /** Authenticate first, then demand one complete stream with exactly the declared output size. */
    private fun unpack(payload: ByteArray): ByteArray {
        val size = ByteBuffer.wrap(payload).int
        if (size !in 0..MAX_PLAINTEXT_BYTES) throw InvalidBackupException()
        val output = ByteArray(size)
        val inflater = Inflater()
        var complete = false
        try {
            inflater.setInput(payload, 4, payload.size - 4)
            var offset = 0
            while (offset < size) {
                val count = inflater.inflate(output, offset, size - offset)
                if (count == 0) throw InvalidBackupException()
                offset += count
            }
            // Also consume the checksum when the last byte exactly filled the output buffer.
            if ((!inflater.finished() && inflater.inflate(ByteArray(1)) != 0) ||
                !inflater.finished() || inflater.remaining != 0) throw InvalidBackupException()
            complete = true
            return output
        } catch (_: DataFormatException) {
            throw InvalidBackupException()
        } finally {
            inflater.end()
            if (!complete) output.fill(0)
        }
    }

    private fun derive(password: CharArray, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(password, salt, ITERATIONS, 256)
        return try { SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded }
        finally { spec.clearPassword() }
    }
}

class InvalidBackupException : IllegalArgumentException("備份格式不支援、檔案損壞或復原密碼不正確")
