package com.earnd.app.backup

import com.earnd.app.R
import com.earnd.app.data.entity.AlarmStyle
import com.earnd.app.data.entity.AppRule
import com.earnd.app.data.entity.CheckInMode
import com.earnd.app.data.entity.DaySegment
import com.earnd.app.data.entity.FocusState
import com.earnd.app.data.entity.LedgerKind
import com.earnd.app.data.entity.NagMode
import com.earnd.app.data.entity.OwnerKind
import com.earnd.app.data.entity.Priority
import com.earnd.app.data.entity.ScheduleKind
import com.earnd.app.i18n.Str
import com.earnd.app.remote.Json

/**
 * Whole-database backup: every table as a list of rows (column name to value). Settings live
 * in the `setting` table, so they travel with the data. Values are null, Long, Double or String.
 */
data class BackupData(
    val schemaVersion: Int,
    val exportedAt: Long,
    val tables: Map<String, List<Map<String, Any?>>>,
) {
    fun rowCount(): Int = tables.values.sumOf { it.size }
}

class BackupFormatException(message: String) : Exception(message)

object BackupCodec {
    const val FORMAT = "earnd-backup"
    const val FORMAT_VERSION = 1

    /** First schema with the rolling ledger; older rows restore NULL expiresAt and a silent zero balance. */
    const val MIN_SCHEMA = 7

    /** child to parent — keep in step with @ForeignKey */
    private val FK_PARENTS = listOf("habit_checkin" to "habit")

    // Enum columns a crafted/future file could poison: keep in step with Enums.kt (and FocusState).
    // Adding a value there is what makes a same-schema future document readable again.
    private val ENUM_COLUMNS: Map<String, Map<String, Set<String>>> = mapOf(
        "ledger" to mapOf(
            "kind" to LedgerKind.entries.map { it.name }.toSet(),
            "sourceKind" to OwnerKind.entries.map { it.name }.toSet(),
        ),
        "habit" to mapOf(
            "scheduleKind" to ScheduleKind.entries.map { it.name }.toSet(),
            "segment" to DaySegment.entries.map { it.name }.toSet(),
            "checkInMode" to CheckInMode.entries.map { it.name }.toSet(),
        ),
        "task" to mapOf("priority" to Priority.entries.map { it.name }.toSet()),
        "alarm_config" to mapOf(
            "ownerKind" to OwnerKind.entries.map { it.name }.toSet(),
            "style" to AlarmStyle.entries.map { it.name }.toSet(),
            "nagMode" to NagMode.entries.map { it.name }.toSet(),
        ),
        "app_rule" to mapOf("rule" to AppRule.entries.map { it.name }.toSet()),
        "focus_session" to mapOf("state" to FocusState.entries.map { it.name }.toSet()),
        "nag_state" to mapOf("ownerKind" to OwnerKind.entries.map { it.name }.toSet()),
    )

    /**
     * Insert order for a restore: every table after the tables it references, so a foreign key
     * never points at a row that is not there yet. Snapshots and restores must not depend on map
     * order. A cycle (or a parent that is still pending) cannot be honoured, so the remainder is
     * appended in input order and the call still terminates.
     */
    internal fun insertOrder(
        tables: Collection<String>,
        parents: List<Pair<String, String>> = FK_PARENTS,
    ): List<String> {
        val pending = tables.distinct().toMutableList()
        val out = ArrayList<String>(pending.size)
        while (pending.isNotEmpty()) {
            var progressed = false
            val it = pending.iterator()
            while (it.hasNext()) {
                val t = it.next()
                if (parents.none { (child, parent) -> child == t && parent in pending }) {
                    out += t
                    it.remove()
                    progressed = true
                }
            }
            if (!progressed) { out += pending; break }
        }
        return out
    }

    // Missing key only (a snapshot row can never hold JSON null for a NOT NULL column).
    fun withRequiredDefaults(row: Map<String, Any?>, required: Map<String, Any>): Map<String, Any?> =
        row + required.filterKeys { it !in row }

    fun encode(data: BackupData): String = Json.encode(
        Json.obj(
            "format" to FORMAT,
            "formatVersion" to FORMAT_VERSION,
            "schemaVersion" to data.schemaVersion,
            "exportedAt" to data.exportedAt,
            "tables" to data.tables.mapValues { (_, rows) -> rows.map { LinkedHashMap(it) } },
        ),
    )

    /** Parses and checks the envelope; throws [BackupFormatException] on anything unexpected. */
    fun decode(text: String): BackupData {
        val root = try { JsonParser(text).parseDocument() } catch (e: IllegalArgumentException) {
            runCatching { android.util.Log.e("Earnd", "Backup import: not JSON", e) }
            throw BackupFormatException(Str.get(R.string.backup_err_not_json))
        }
        if (root !is Map<*, *>) throw BackupFormatException(Str.get(R.string.backup_err_not_backup))
        if (root["format"] != FORMAT) throw BackupFormatException(Str.get(R.string.backup_err_not_backup))
        val fv = (root["formatVersion"] as? Long)?.toInt() ?: throw BackupFormatException(Str.get(R.string.backup_err_no_format_version))
        if (fv > FORMAT_VERSION) throw BackupFormatException(Str.get(R.string.backup_err_newer))
        val schema = (root["schemaVersion"] as? Long)?.toInt() ?: throw BackupFormatException(Str.get(R.string.backup_err_no_schema_version))
        val at = root["exportedAt"] as? Long ?: 0L
        val tablesRaw = root["tables"] as? Map<*, *> ?: throw BackupFormatException(Str.get(R.string.backup_err_no_tables))
        val tables = tablesRaw.entries.associate { (k, v) ->
            val rows = (v as? List<*>) ?: throw BackupFormatException(Str.get(R.string.backup_err_table_not_list, k.toString()))
            k.toString() to rows.map { r ->
                val m = r as? Map<*, *> ?: throw BackupFormatException(Str.get(R.string.backup_err_row_not_object, k.toString()))
                m.entries.associate { (c, value) ->
                    if (value is Map<*, *> || value is List<*> || value is Boolean) {
                        throw BackupFormatException(Str.get(R.string.backup_err_unsupported_value, k.toString(), c.toString()))
                    }
                    c.toString() to value
                }
            }
        }
        return BackupData(schema, at, tables)
    }

    /**
     * Checks a decoded backup against the live schema ([columns]: table to its column names).
     * Returns a user-facing problem, or null when it can be imported.
     */
    fun validate(
        data: BackupData,
        currentSchema: Int,
        columns: Map<String, Set<String>>,
        maxRowsPerTable: Int = 1_000_000,
        maxSettingRows: Int = 10_000,
    ): String? {
        if (data.schemaVersion > currentSchema) return Str.get(R.string.backup_err_newer)
        if (data.schemaVersion < 1) return Str.get(R.string.backup_err_unknown_schema)
        if (data.schemaVersion < MIN_SCHEMA) return Str.get(R.string.backup_err_too_old)
        for ((table, rows) in data.tables) {
            val known = columns[table] ?: return Str.get(R.string.backup_err_unknown_table, table)
            // The setting table is loaded whole on every settings read, so it gets the tight cap.
            if (rows.size > if (table == "setting") maxSettingRows else maxRowsPerTable) {
                return Str.get(R.string.backup_err_too_large)
            }
            val enums = ENUM_COLUMNS[table].orEmpty()
            rows.forEach { row ->
                val extra = row.keys - known
                if (extra.isNotEmpty()) return Str.get(R.string.backup_err_unknown_column, extra.first(), table)
                // Missing enum keys pass (older-schema rows fail safe at the insert constraint).
                for ((column, allowed) in enums) {
                    if (column in row) {
                        val v = row[column]
                        if (v != null && (v !is String || v !in allowed)) {
                            return Str.get(R.string.backup_err_unknown_value, table, column)
                        }
                    }
                }
            }
        }
        return null
    }
}

/** Minimal JSON reader producing Map/List/String/Long/Double/Boolean/null. */
internal class JsonParser(private val s: String) {
    private var i = 0

    private companion object { const val MAX_DEPTH = 64 }

    fun parseDocument(): Any? {
        val v = value()
        ws()
        require(i == s.length) { "trailing content at $i" }
        return v
    }

    private fun ws() { while (i < s.length && s[i].isWhitespace()) i++ }

    private fun value(depth: Int = 0): Any? {
        require(depth <= MAX_DEPTH) { "nesting too deep at $i" }
        ws()
        require(i < s.length) { "unexpected end" }
        return when (val c = s[i]) {
            '{' -> obj(depth)
            '[' -> arr(depth)
            '"' -> str()
            't' -> lit("true", true)
            'f' -> lit("false", false)
            'n' -> lit("null", null)
            else -> if (c == '-' || c.isDigit()) num() else throw IllegalArgumentException("unexpected '$c' at $i")
        }
    }

    private fun lit(word: String, v: Any?): Any? {
        require(s.startsWith(word, i)) { "bad literal at $i" }
        i += word.length
        return v
    }

    private fun obj(depth: Int): Map<String, Any?> {
        i++
        val m = LinkedHashMap<String, Any?>()
        ws()
        if (peek() == '}') { i++; return m }
        while (true) {
            ws()
            require(peek() == '"') { "expected key at $i" }
            val k = str()
            ws()
            require(peek() == ':') { "expected ':' at $i" }
            i++
            m[k] = value(depth + 1)
            ws()
            when (peek()) {
                ',' -> i++
                '}' -> { i++; return m }
                else -> throw IllegalArgumentException("expected ',' or '}' at $i")
            }
        }
    }

    private fun arr(depth: Int): List<Any?> {
        i++
        val l = ArrayList<Any?>()
        ws()
        if (peek() == ']') { i++; return l }
        while (true) {
            l.add(value(depth + 1))
            ws()
            when (peek()) {
                ',' -> i++
                ']' -> { i++; return l }
                else -> throw IllegalArgumentException("expected ',' or ']' at $i")
            }
        }
    }

    private fun peek(): Char = if (i < s.length) s[i] else throw IllegalArgumentException("unexpected end")

    private fun str(): String {
        i++
        val sb = StringBuilder()
        while (true) {
            val c = peek()
            i++
            when (c) {
                '"' -> return sb.toString()
                '\\' -> {
                    when (val e = peek()) {
                        '"', '\\', '/' -> sb.append(e)
                        'b' -> sb.append('\b')
                        'f' -> sb.append('\u000C')
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'u' -> {
                            require(i + 4 < s.length) { "bad escape" }
                            sb.append(s.substring(i + 1, i + 5).toInt(16).toChar())
                            i += 4
                        }
                        else -> throw IllegalArgumentException("bad escape at $i")
                    }
                    i++
                }
                else -> sb.append(c)
            }
        }
    }

    private fun num(): Any {
        val start = i
        if (peek() == '-') i++
        while (i < s.length && (s[i].isDigit() || s[i] in ".eE+-")) i++
        val t = s.substring(start, i)
        return t.toLongOrNull() ?: t.toDoubleOrNull() ?: throw IllegalArgumentException("bad number '$t'")
    }
}
