package io.github.chinmay28.hostman.phone

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import io.github.chinmay28.hostman.core.phone.App
import io.github.chinmay28.hostman.core.phone.Bundle
import io.github.chinmay28.hostman.core.phone.Health
import io.github.chinmay28.hostman.core.phone.Host
import io.github.chinmay28.hostman.core.phone.NamedInstallation
import io.github.chinmay28.hostman.core.phone.PhoneStore
import io.github.chinmay28.hostman.core.phone.SshKey
import io.github.chinmay28.hostman.core.phone.Transfer
import io.github.chinmay28.hostman.phone.data.Json
import java.io.File

/**
 * Earlier versions of the app ran HostMan's Go server on the phone, with its
 * SQLite database at files/hostman/hostman.db. The first time the native mode
 * opens on a phone that has one, its hosts, apps and installations come
 * across — and its SSH key, so every host that trusted the old server goes on
 * trusting the phone. The old file is read, never written, and left where it
 * is.
 */
object LegacyImport {
    private const val PREFS = "hostman-phone"
    private const val DONE = "legacy_import_done"

    fun file(context: Context) = File(context.filesDir, "hostman/hostman.db")

    /** Runs once; returns what it did, or null when there was nothing to do. */
    fun runOnce(context: Context, store: PhoneStore, vault: KeyVault): String? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getBoolean(DONE, false)) return null
        val db = file(context)
        val result = if (db.isFile) runCatching { read(db, store, vault) }.getOrElse { "Could not read the old database: ${it.message}" } else null
        prefs.edit().putBoolean(DONE, true).apply()
        return result
    }

    private fun read(file: File, store: PhoneStore, vault: KeyVault): String {
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            val hosts = db.rawQuery("SELECT name, address, port, username, host_key, wake_mac FROM hosts WHERE is_self = 0", null).use { c ->
                generateSequence { if (c.moveToNext()) c else null }.map {
                    Host(name = it.getString(0), address = it.getString(1), port = it.getInt(2), username = it.getString(3), hostKey = it.getString(4), wakeMac = it.getString(5))
                }.toList()
            }
            val apps = db.rawQuery("SELECT name, description, install_command, uninstall_command, params, health_type, health_target FROM apps WHERE self_update = 0", null).use { c ->
                generateSequence { if (c.moveToNext()) c else null }.map {
                    App(
                        name = it.getString(0), description = it.getString(1), installCommand = it.getString(2), uninstallCommand = it.getString(3),
                        params = Json.params(it.getString(4)), healthType = it.getString(5).ifEmpty { Health.NONE }, healthTarget = it.getString(6),
                    )
                }.toList()
            }
            val installs = db.rawQuery(
                "SELECT a.name, h.name, i.params FROM installations i JOIN apps a ON a.id = i.app_id JOIN hosts h ON h.id = i.host_id", null,
            ).use { c -> generateSequence { if (c.moveToNext()) c else null }.map { NamedInstallation(it.getString(0), it.getString(1), Json.map(it.getString(2))) }.toList() }
            val pem = db.rawQuery("SELECT value FROM settings WHERE key = 'ssh_private_key'", null).use { c -> if (c.moveToFirst()) c.getString(0) else null }

            var keyNote = ""
            if (pem != null && !vault.exists() && runCatching { SshKey.parsePem(pem) }.isSuccess) {
                vault.adopt(SshKey.parsePem(pem))
                keyNote = " and its SSH key"
            }
            val r = Transfer.importInto(store, Bundle(hosts, apps, installs), System.currentTimeMillis())
            return "Brought over HostMan from the earlier on-phone server: ${r.summary.removeSuffix(".")}$keyNote."
        }
    }
}
