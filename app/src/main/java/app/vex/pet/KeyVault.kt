package app.vex.pet

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Remembers the backup password, wrapped by a non-exportable Android Keystore key. */
class KeyVault(context: Context) {
    private val prefs = context.getSharedPreferences("vault", Context.MODE_PRIVATE)
    private val alias = "vex_backup_wrap"

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(alias, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build()
        )
        return gen.generateKey()
    }

    private fun wrap(plain: ByteArray): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.ENCRYPT_MODE, key())
        val enc = c.doFinal(plain)
        return Base64.encodeToString(c.iv + enc, Base64.NO_WRAP)
    }

    private fun unwrap(stored: String?): ByteArray? = try {
        val raw = Base64.decode(stored ?: return null, Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, raw, 0, 12))
        c.doFinal(raw, 12, raw.size - 12)
    } catch (_: Exception) { null }

    fun hasPassword() = prefs.contains("pw")

    fun setPassword(pw: CharArray) {
        val bytes = String(pw).toByteArray()
        val s = try { wrap(bytes) } finally { bytes.fill(0) }
        prefs.edit().putString("pw", s).apply()
    }

    fun getPassword(): CharArray? {
        val plain = unwrap(prefs.getString("pw", null)) ?: return null
        return String(plain).toCharArray().also { plain.fill(0) }
    }

    // ---- Gemini API key (encrypted by the Keystore key, never logged, never exported in backups) ----
    fun hasApiKey() = prefs.contains("gk")

    fun setApiKey(key: String) {
        val bytes = key.trim().toByteArray()
        val s = try { wrap(bytes) } finally { bytes.fill(0) }
        prefs.edit().putString("gk", s).apply()
    }

    fun getApiKey(): String? = unwrap(prefs.getString("gk", null))?.let { String(it).takeIf { s -> s.isNotBlank() } }

    fun clearApiKey() { prefs.edit().remove("gk").putBoolean("online_on", false).apply() }

    /** ON/OFF switch for the online brain; only meaningful when a key is saved. */
    var onlineEnabled: Boolean
        get() = prefs.getBoolean("online_on", false) && hasApiKey()
        set(v) { prefs.edit().putBoolean("online_on", v).apply() }

    /** Short masked hint (last 4 characters) so the screen can show a key is saved without revealing it. */
    fun apiKeyHint(): String? = getApiKey()?.let { "…" + it.takeLast(4) }

    val config: OnlineConfig = object : OnlineConfig {
        override val enabled get() = onlineEnabled
        override fun apiKey() = getApiKey()
    }

    // ---- Laptop Vex pairing code (Keystore-wrapped; never logged, never in backups or chat) ----
    fun hasLaptopToken() = prefs.contains("lt")

    fun setLaptopToken(token: String) {
        val bytes = token.toByteArray()
        val s = try { wrap(bytes) } finally { bytes.fill(0) }
        prefs.edit().putString("lt", s).apply()
    }

    fun getLaptopToken(): String? = unwrap(prefs.getString("lt", null))?.let { b -> String(b).also { b.fill(0) }.takeIf { it.isNotBlank() } }

    fun clearLaptopToken() { prefs.edit().remove("lt").apply() }

    var lastBackupAt: Long
        get() = prefs.getLong("last_backup", 0L)
        set(v) { prefs.edit().putLong("last_backup", v).apply() }
}
