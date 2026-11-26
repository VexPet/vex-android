package app.vex.pet

import java.nio.ByteBuffer
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Password-based backup encryption: PBKDF2-HMAC-SHA256 -> AES-256-GCM.
 * File layout: "VEXB" | version(1) | iterations(int32) | salt(16) | iv(12) | ciphertext+tag.
 * The password is never written into the archive.
 */
object BackupCrypto {
    private val MAGIC = "VEXB".toByteArray()
    private const val VERSION: Byte = 1
    const val ITERATIONS = 210_000
    private val rng = SecureRandom()

    fun encrypt(plain: ByteArray, password: CharArray, iterations: Int = ITERATIONS): ByteArray {
        require(password.size >= 6) { "Password too short" }
        val salt = ByteArray(16).also(rng::nextBytes)
        val iv = ByteArray(12).also(rng::nextBytes)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key(password, salt, iterations), GCMParameterSpec(128, iv))
        val header = ByteBuffer.allocate(4 + 1 + 4 + 16 + 12).put(MAGIC).put(VERSION).putInt(iterations).put(salt).put(iv).array()
        c.updateAAD(header)
        return header + c.doFinal(plain)
    }

    /** Throws on a wrong password or a damaged file. */
    fun decrypt(blob: ByteArray, password: CharArray): ByteArray {
        require(blob.size > 37 && blob.copyOfRange(0, 4).contentEquals(MAGIC)) { "Not a Vex backup" }
        val bb = ByteBuffer.wrap(blob)
        bb.position(4)
        require(bb.get() == VERSION) { "Unsupported backup version" }
        val iterations = bb.int
        require(iterations in 10_000..5_000_000) { "Damaged backup" }
        val salt = ByteArray(16).also { bb.get(it) }
        val iv = ByteArray(12).also { bb.get(it) }
        val header = blob.copyOfRange(0, 37)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(password, salt, iterations), GCMParameterSpec(128, iv))
        c.updateAAD(header)
        return c.doFinal(blob, 37, blob.size - 37)
    }

    private fun key(password: CharArray, salt: ByteArray, iterations: Int): SecretKeySpec {
        val spec = PBEKeySpec(password, salt, iterations, 256)
        try {
            val bytes = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            return SecretKeySpec(bytes, "AES")
        } finally { spec.clearPassword() }
    }
}
