package com.phms.app.backup

import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.sqlite.db.SupportSQLiteDatabase
import com.phms.app.data.PhmsDatabase
import org.json.JSONArray
import org.json.JSONObject

/**
 * Exact, versioned columns for Room v9-v11 owner-owned tables.
 *
 * Keep the table/column identifiers hard-coded: backup JSON must never be allowed to
 * influence generated SQL. All rows are parsed and validated before any DELETE occurs.
 * The caller must invoke capture/restore inside the SAME Room transaction as the
 * older account-owned tables.
 */
internal object ExpandedBackupRows {
    private enum class Kind { LONG, DOUBLE, TEXT }
    private data class Column(val name: String, val kind: Kind, val nullable: Boolean = false)
    private fun l(name: String, nullable: Boolean = false) = Column(name, Kind.LONG, nullable)
    private fun d(name: String, nullable: Boolean = false) = Column(name, Kind.DOUBLE, nullable)
    private fun s(name: String, nullable: Boolean = false) = Column(name, Kind.TEXT, nullable)

    private data class Table(val name: String, val columns: List<Column>, val owned: Boolean = true) {
        val fieldNames = columns.map { it.name }
        val insertSql = "INSERT INTO `$name` (" + fieldNames.joinToString(",") { "`$it`" } +
            ") VALUES (" + fieldNames.joinToString(",") { "?" } + ")"
    }

    private val vitals = Table("vital_signs", listOf(
        l("id"), l("userId"), s("type"), d("value1"), d("value2", true),
        s("unit"), l("recordedAt"), l("updatedAt"), l("outOfLimit")
    ))
    private val limits = Table("vital_limits", listOf(
        l("id"), l("userId"), s("type"), d("min1"), d("max1"), d("min2", true), d("max2", true)
    ))
    private val alerts = Table("alerts", listOf(
        l("id"), l("userId"), s("type"), s("eventKey"), l("sourceId"),
        l("sourceRevision"), s("sourceCode"), l("occurredAt"), l("detectedAt"),
        s("urgency"), l("seenAt", true), l("dismissedAt", true)
    ))
    private val deliveries = Table("alert_deliveries", listOf(
        l("id"), l("alertId"), s("channel"), s("recipientKey"), s("state"),
        l("attempts"), l("nextAttemptAt"), l("claimedAt", true),
        l("leaseUntil", true), s("lastFailureCode", true),
        s("resultCode", true), l("finishedAt", true), l("rowVersion")
    ), owned = false)
    private val care = Table("care_records", listOf(
        l("id"), l("userId"), s("kind"), s("title"), s("details"), s("status"), l("created")
    ))
    private val tables = listOf(vitals, limits, alerts, deliveries, care)
    private const val MAX_ROWS = 100_000
    private const val MAX_TEXT_CHARS = 1_000_000

    /** Called inside the snapshot transaction, so no concurrent write can split the snapshot. */
    fun capture(db: PhmsDatabase, userId: Long): JSONObject {
        val sql = db.openHelper.writableDatabase
        val output = JSONObject()
        for (table in tables) {
            val query = if (table.owned)
                SimpleSQLiteQuery("SELECT * FROM `${table.name}` WHERE userId = ?", arrayOf(userId))
            else SimpleSQLiteQuery(
                "SELECT d.* FROM alert_deliveries d JOIN alerts a ON a.id = d.alertId WHERE a.userId = ?",
                arrayOf(userId)
            )
            val array = JSONArray()
            sql.query(query).use { cursor ->
                val positions = table.fieldNames.map { name -> cursor.getColumnIndexOrThrow(name) }
                while (cursor.moveToNext()) {
                    check(array.length() < MAX_ROWS) { "Too many ${table.name} rows" }
                    val item = JSONObject()
                    for ((index, column) in table.columns.withIndex()) {
                        val col = positions[index]
                        val value: Any? = if (cursor.isNull(col)) null else when (column.kind) {
                            Kind.LONG -> cursor.getLong(col)
                            Kind.DOUBLE -> cursor.getDouble(col)
                            Kind.TEXT -> cursor.getString(col)
                        }
                        item.put(column.name, value ?: JSONObject.NULL)
                    }
                    array.put(item)
                }
            }
            output.put(table.name, array)
        }
        return output
    }

    private data class Parsed(val table: Table, val rows: List<Array<Any?>>)

    /** Pure parsing: rejects malformed or cross-account payload before touching the database. */
    private fun parse(root: JSONObject, userId: Long): List<Parsed> {
        val parsed = tables.map { table ->
            val source = root.getJSONArray(table.name)
            require(source.length() <= MAX_ROWS) { "Too many ${table.name} rows" }
            val seenIds = HashSet<Long>()
            val rows = (0 until source.length()).map { index ->
                val row = source.getJSONObject(index)
                require(row.length() == table.columns.size)
                val values = table.columns.map<Column, Any?> { column ->
                    require(row.has(column.name)) { "Missing backup field" }
                    if (row.isNull(column.name)) {
                        require(column.nullable) { "Missing required backup value" }
                        null
                    } else {
                        when (column.kind) {
                            Kind.LONG -> {
                                val value = row.get(column.name)
                                require(value is Number && value !is Double && value !is Float)
                                row.getLong(column.name)
                            }
                            Kind.DOUBLE -> {
                                val value = row.get(column.name)
                                require(value is Number)
                                row.getDouble(column.name).also { require(it.isFinite()) }
                            }
                            Kind.TEXT -> {
                                val value = row.get(column.name)
                                require(value is String && value.length <= MAX_TEXT_CHARS)
                                value
                            }
                        }
                    }
                }.toTypedArray()
                val id = values[0] as Long
                require(id > 0 && seenIds.add(id)) { "Duplicate or invalid backup row id" }
                if (table.owned) require(values[1] == userId) { "Backup contains another account" }
                values
            }
            Parsed(table, rows)
        }
        val alertIds = parsed.first { it.table.name == "alerts" }.rows.map { it[0] as Long }.toSet()
        val deliveryRows = parsed.first { it.table.name == "alert_deliveries" }.rows
        require(deliveryRows.all { (it[1] as Long) in alertIds }) {
            "Backup contains a delivery without its owning alert"
        }
        return parsed
    }

    /** Parse before the Room transaction. Returns a value safe to pass to replace(). */
    internal fun validated(root: JSONObject, userId: Long): Rows = Rows.from(root, userId)

    internal class Rows private constructor(private val parsed: List<Parsed>) {
        companion object {
            fun from(root: JSONObject, userId: Long): Rows = Rows(parse(root, userId))
        }

        fun replace(db: PhmsDatabase, userId: Long) {
            val sql = db.openHelper.writableDatabase
            // Delete children first. The outer Room transaction rolls everything back on error.
            sql.execSQL("DELETE FROM alert_deliveries WHERE alertId IN (SELECT id FROM alerts WHERE userId = ?)",
                arrayOf(userId))
            for (table in tables.asReversed()) {
                if (table == deliveries) continue
                sql.execSQL("DELETE FROM `${table.name}` WHERE userId = ?", arrayOf(userId))
            }
            // Insert parents before children (alerts then deliveries).
            for (item in parsed) for (values in item.rows) {
                sql.execSQL(item.table.insertSql, values)
            }
        }
    }
}
