package app.vex.pet

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Writes encrypted backups to Download/Vex/ on the phone (no storage permission needed),
 * keeps the newest [KEEP], and restores from a file the user picks.
 */
class BackupManager(private val context: Context, private val store: Store, private val vault: KeyVault, private val ideas: IdeaManager? = null, private val planner: Planner? = null, private val packs: PackManager? = null, private val memories: MemoryStore? = null) {
    companion object { const val KEEP = 7; const val DIR = "Download/Vex/" }

    fun backupNow(): Result<String> = runCatching {
        val pw = vault.getPassword() ?: error("No backup password yet. Say \"set backup password\" first.")
        val extras = (ideas?.exportExtras() ?: emptyMap()) + (planner?.let { mapOf("planner" to it.toJson()) } ?: emptyMap()) + (packs?.let { mapOf("packs" to it.toBackup()) } ?: emptyMap()) + (memories?.let { mapOf("memories" to it.toBackup()) } ?: emptyMap())
        val blob = try { BackupCrypto.encrypt(store.exportBundle(extras).toString().toByteArray(), pw) } finally { pw.fill(' ') }
        val name = "vex-backup-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + ".vexbak"
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, "application/octet-stream")
            put(MediaStore.Downloads.RELATIVE_PATH, DIR)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error("Couldn't create the backup file")
        try {
            resolver.openOutputStream(uri)!!.use { it.write(blob) }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) { resolver.delete(uri, null, null); throw e }
        vault.lastBackupAt = System.currentTimeMillis()
        prune()
        "Backed up to $DIR$name"
    }

    /** Daily automatic backup, only if a password was set. */
    fun autoBackupIfDue(): String? {
        if (!vault.hasPassword()) return null
        if (System.currentTimeMillis() - vault.lastBackupAt < 24 * 3_600_000L) return null
        return backupNow().getOrNull()
    }

    private fun prune() {
        val resolver = context.contentResolver
        val ids = mutableListOf<Long>()
        resolver.query(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            arrayOf(MediaStore.Downloads._ID),
            "${MediaStore.Downloads.RELATIVE_PATH}=? AND ${MediaStore.Downloads.DISPLAY_NAME} LIKE 'vex-backup-%'",
            arrayOf(DIR), "${MediaStore.Downloads.DATE_ADDED} DESC",
        )?.use { c -> while (c.moveToNext()) ids += c.getLong(0) }
        ids.drop(KEEP).forEach {
            runCatching { resolver.delete(ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, it), null, null) }
        }
    }

    fun restore(uri: Uri, password: CharArray): Result<String> = runCatching {
        val blob = context.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
        val plain = try { BackupCrypto.decrypt(blob, password) } catch (e: javax.crypto.AEADBadTagException) {
            error("Wrong password, or the file is damaged.")
        }
        val bundle = org.json.JSONObject(String(plain))
        store.importBundle(bundle)
        ideas?.importExtras(bundle)
        planner?.importJson(bundle.optJSONObject("planner"))
        val np = packs?.importBackup(bundle.optJSONObject("packs")) ?: 0
        val nm = memories?.importBackup(bundle.optJSONObject("memories")) ?: 0
        runCatching { Alarms.sync(context) }
        "Restored. ${store.notes.size} notes, ${store.chat.size} chat lines" + (if (np > 0) ", $np pack${if (np == 1) "" else "s"}" else "") + (if (nm > 0) ", $nm memor${if (nm == 1) "y" else "ies"}" else "") + ". Hello again."
    }
}
