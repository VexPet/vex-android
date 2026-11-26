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

    fun hasPassword() = prefs.contains("pw")

    fun setPassword(pw: CharArray) {
        val c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.ENCRYPT_MODE, key())
        val bytes = String(pw).toByteArray()
        val enc = c.doFinal(bytes); bytes.fill(0)
        prefs.edit().putString("pw", Base64.encodeToString(c.iv + enc, Base64.NO_WRAP)).apply()
    }

    fun getPassword(): CharArray? = try {
        val raw = Base64.decode(prefs.getString("pw", null) ?: return null, Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, raw, 0, 12))
        val plain = c.doFinal(raw, 12, raw.size - 12)
        String(plain).toCharArray().also { plain.fill(0) }
    } catch (_: Exception) { null }

    var lastBackupAt: Long
        get() = prefs.getLong("last_backup", 0L)
        set(v) { prefs.edit().putLong("last_backup", v).apply() }
}
