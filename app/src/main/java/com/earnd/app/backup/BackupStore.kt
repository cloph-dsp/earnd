package com.earnd.app.backup

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import androidx.sqlite.db.SupportSQLiteDatabase
import com.earnd.app.R
import com.earnd.app.ServiceLocator
import com.earnd.app.data.EarndDatabase
import com.earnd.app.domain.ChangeKind
import com.earnd.app.domain.HabitService
import com.earnd.app.domain.MeterEngine
import com.earnd.app.domain.TimeBank
import com.earnd.app.domain.WakeDay
import com.earnd.app.domain.today
import com.earnd.app.i18n.Str
import com.earnd.app.remote.RemoteSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream

/** Reads and writes whole-database backups through Storage Access Framework URIs. */
class BackupStore(private val db: EarndDatabase) {
    private val sql: SupportSQLiteDatabase get() = db.openHelper.writableDatabase

    /** User tables and their columns, excluding Room/SQLite bookkeeping. */
    fun columns(): Map<String, Set<String>> {
        val tables = sql.query(
            "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' " +
                "AND name NOT IN ('android_metadata', 'room_master_table')",
        ).use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }
        return tables.associateWith { t ->
            sql.query("PRAGMA table_info(`$t`)").use { c ->
                val idx = c.getColumnIndexOrThrow("name")
                buildSet { while (c.moveToNext()) add(c.getString(idx)) }
            }
        }
    }

    // PRAGMA table_info cols: cid,name,type,notnull,dflt_value,pk
    private fun requiredDefaults(): Map<String, Map<String, Any>> =
        columns().keys.associateWith { t ->
            sql.query("PRAGMA table_info(`$t`)").use { c ->
                buildMap {
                    while (c.moveToNext()) {
                        if (c.getInt(3) != 1 || c.getString(4) != null || c.getInt(5) != 0) continue
                        val ty = c.getString(2)?.uppercase().orEmpty()
                        val dflt = when {
                            "INT" in ty -> 0L
                            "REAL" in ty || "FLOA" in ty || "DOUB" in ty -> 0.0
                            else -> null
                        }
                        if (dflt != null) put(c.getString(1), dflt)
                    }
                }
            }
        }

    suspend fun snapshot(): BackupData = withContext(Dispatchers.IO) {
        // One transaction so every table comes from the same instant; Room's writer lock is the
        // only consistent-read shape this handle offers. Weekly export, short.
        db.runInTransaction<BackupData> {
            val tables = columns().keys.sorted().associateWith { t ->
                sql.query("SELECT * FROM `$t`").use { c -> buildList { while (c.moveToNext()) add(row(c)) } }
            }
            BackupData(db.openHelper.readableDatabase.version, System.currentTimeMillis(), tables)
        }
    }

    suspend fun export(context: Context, uri: Uri): Int = withContext(Dispatchers.IO) {
        val out = context.contentResolver.openOutputStream(uri, "wt") ?: throw java.io.IOException(Str.get(R.string.backup_err_open))
        export(out)
    }

    /** Same snapshot and encoding, for a caller that already owns the destination stream (weekly backup). */
    suspend fun export(out: OutputStream): Int = withContext(Dispatchers.IO) {
        val data = snapshot()
        out.bufferedWriter().use { it.write(BackupCodec.encode(data)) }
        data.rowCount()
    }

    /** Reads and validates a backup without changing anything. */
    suspend fun read(context: Context, uri: Uri): BackupData = withContext(Dispatchers.IO) {
        val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            var total = 0L
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                total += n
                if (total > MAX_IMPORT_BYTES) throw BackupFormatException(Str.get(R.string.backup_err_too_large))
                out.write(buf, 0, n)
            }
            out.toByteArray()
        } ?: throw java.io.IOException(Str.get(R.string.backup_err_open))
        val data = BackupCodec.decode(String(bytes, Charsets.UTF_8))
        BackupCodec.validate(data, sql.version, columns())?.let { throw BackupFormatException(it) }
        data
    }

    /** Replaces everything with [data] in one transaction. */
    suspend fun restore(data: BackupData) = withContext(Dispatchers.IO) {
        refuseInHardMode()
        val known = columns()
        BackupCodec.validate(data, sql.version, known)?.let { throw BackupFormatException(it) }
        // The wipe below takes the row this reads; a backup must not re-open the adb surface.
        val remoteOn = RemoteSettings.isEnabled(ServiceLocator.settings)
        val required = requiredDefaults()
        // File-exists checks before the tx, from the backup rows themselves: no per-row IO inside it.
        val photoRows = data.tables["habit_checkin"].orEmpty().mapNotNull { r ->
            val id = (r["id"] as? Number)?.toLong() ?: return@mapNotNull null
            val p = r["photoPath"] as? String ?: return@mapNotNull null
            id to p
        }
        val dangling = danglingPhotoIds(photoRows) { ServiceLocator.photoStore.exists(it) }.toSet()
        val livePhotoNames = photoRows.filter { it.first !in dangling && it.second.isNotBlank() }
            .map { File(it.second).name }.toSet()
        // CONFLICT_ABORT, not REPLACE: a duplicate key must fail the import. The throw rolls the
        // whole transaction back, so a partial file can never leave the previous database wiped.
        ServiceLocator.transactor.run {
            refuseInHardMode()
            sql.execSQL("PRAGMA defer_foreign_keys = TRUE")
            known.keys.forEach { sql.delete(it, null, null) }
            // Parents first, so the FK never sees a child before its parent; a table absent from
            // the backup inserts nothing.
            BackupCodec.insertOrder(known.keys).forEach { t ->
                data.tables[t]?.forEach { r -> sql.insert(t, SQLiteDatabase.CONFLICT_ABORT, values(BackupCodec.withRequiredDefaults(r, required[t].orEmpty()))) }
            }
            // Inside the tx: a strip failure rolls the whole restore back instead of committing with adb left on.
            if (!remoteOn) RemoteSettings.setEnabled(ServiceLocator.settings, false)
            nullDanglingPhotos(dangling)
        }
        runCatching { ServiceLocator.photoStore.sweep(livePhotoNames) }
            .onFailure { android.util.Log.e("Earnd", "Restore: photo sweep failed", it) }
        announce()
    }

    /** Nulls photoPath for the precomputed [ids] whose file did not travel with the backup; the post-tx sweep then keeps only live names. */
    private fun nullDanglingPhotos(ids: Collection<Long>) {
        if (ids.isEmpty()) return
        val values = ContentValues().apply { putNull("photoPath") }
        ids.forEach { id -> sql.update("habit_checkin", SQLiteDatabase.CONFLICT_NONE, values, "id = ?", arrayOf(id.toString())) }
    }

    suspend fun clearAll() = withContext(Dispatchers.IO) {
        val known = columns()
        ServiceLocator.transactor.run {
            refuseInHardMode()
            // Explicit deletes, not db.clearAllTables(): its nested beginTransaction relies on savepoint nesting, runs wal_checkpoint(FULL) before this commit, and skips VACUUM. defer_foreign_keys mirrors the generated order-independence.
            sql.execSQL("PRAGMA defer_foreign_keys = TRUE")
            known.keys.forEach { sql.delete(it, null, null) }
        }
        runCatching { ServiceLocator.photoStore.clear() }
            .onFailure { android.util.Log.e("Earnd", "Clear: photo wipe failed", it) }
        announce()
    }

    /** A restore or a wipe would bring back older settings and refund spent minutes, so hard mode refuses both. */
    private suspend fun refuseInHardMode() {
        if (ServiceLocator.settings.current().hardMode) throw IllegalStateException(Str.get(R.string.backup_err_hard_mode))
    }

    private suspend fun announce() {
        val restored = ServiceLocator.settings.rawGet(MeterEngine.CARRY_KEY)
        // Imported snapshot must not resume on this device; carry above is re-put below.
        // Invalidate first so a racing persistLocked no-ops instead of re-writing a snapshot the delete misses.
        ServiceLocator.meterEngine.invalidateCarry()
        runCatching { ServiceLocator.settings.rawDelete(MeterEngine.STATE_KEY) }
            .onFailure { android.util.Log.e("Earnd", "Restore: meter snapshot delete failed", it) }
        if (restored != null) ServiceLocator.settings.rawPut(MeterEngine.CARRY_KEY, restored)
        // Settled-at-restore: a raw wipe/insert never fires onPeriodChanged's stamp, so stamp the
        // flip boundary here — pre-restore earns become un-retractable post-restore, bounded like a flip.
        // clearAll stamps too, harmlessly.
        ServiceLocator.settings.rawPut(TimeBank.LAST_FLIP_KEY, ServiceLocator.clock.now().toString())
        runCatching {
            val today = ServiceLocator.clock.today()
            ServiceLocator.settings.pruneRaw(WakeDay.AT_PREFIX, 30, today)
            ServiceLocator.settings.pruneRaw(HabitService.ANCHOR_PREFIX, 30, today)
        }.onFailure { android.util.Log.e("Earnd", "Restore: ephemera prune failed", it) }
        ChangeKind.entries.forEach { ServiceLocator.changeBus.emit(it) }
        runCatching { com.earnd.app.alarms.AlarmsModule.planner.rearmAll() }
            .onFailure { android.util.Log.e("Earnd", "Restore: alarm rearm failed", it) }
        runCatching { ServiceLocator.focus.restore() }
            .onFailure { android.util.Log.e("Earnd", "Restore: focus restore failed", it) }
    }

    private fun row(c: Cursor): Map<String, Any?> = LinkedHashMap<String, Any?>().apply {
        for (i in 0 until c.columnCount) {
            put(c.getColumnName(i), when (c.getType(i)) {
                Cursor.FIELD_TYPE_NULL -> null
                Cursor.FIELD_TYPE_INTEGER -> c.getLong(i)
                Cursor.FIELD_TYPE_FLOAT -> c.getDouble(i)
                Cursor.FIELD_TYPE_BLOB -> null
                else -> c.getString(i)
            })
        }
    }

    private fun values(r: Map<String, Any?>) = ContentValues().apply {
        r.forEach { (k, v) ->
            when (v) {
                null -> putNull(k)
                is Long -> put(k, v)
                is Double -> put(k, v)
                else -> put(k, v.toString())
            }
        }
    }
}

/** Import byte cap: sized for multi-year ledgers while bounding the in-memory string. */
internal const val MAX_IMPORT_BYTES = 64L * 1024 * 1024

/** Ids with a non-blank photo name whose file is absent; blank names are skipped, bare file name is what exists. */
internal fun danglingPhotoIds(rows: List<Pair<Long, String>>, exists: (String) -> Boolean): List<Long> =
    rows.filter { it.second.isNotBlank() && !exists(File(it.second).name) }.map { it.first }
