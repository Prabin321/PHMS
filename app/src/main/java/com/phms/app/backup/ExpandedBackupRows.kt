package com.phms.app.backup

import org.json.JSONArray
import org.json.JSONObject

/** Read-only adapter for the official nested Room v11 plaintext v3. */
internal object ExpandedBackupRows {
    private enum class Kind { LONG, DOUBLE, TEXT }
    private data class Column(val name: String, val kind: Kind, val nullable: Boolean = false)
    private fun l(name: String, nullable: Boolean = false) = Column(name, Kind.LONG, nullable)
    private fun d(name: String, nullable: Boolean = false) = Column(name, Kind.DOUBLE, nullable)
    private fun s(name: String, nullable: Boolean = false) = Column(name, Kind.TEXT, nullable)

    private data class Table(val name: String, val columns: List<Column>, val owned: Boolean = true)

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

    private data class Parsed(val table: Table, val rows: List<Array<Any?>>)

    /** Pure parsing: rejects malformed or cross-account payload before touching the database. */
    private fun parse(root: JSONObject, userId: Long): List<Parsed> {
        require(root.keys().asSequence().toSet() == tables.map { it.name }.toSet()) { "Invalid nested backup sections" }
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
                                when (val value = row.get(column.name)) {
                                    is Int -> value.toLong()
                                    is Long -> value
                                    else -> throw IllegalArgumentException("Invalid backup integer")
                                }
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

    /** Deliveries are structurally checked by parse(), then discarded. */
    fun toCanonical(root: JSONObject, userId: Long): JSONObject {
        val parsed = parse(root, userId).associateBy { it.table }
        fun rows(table: Table, fields: Map<String, String>, transform: (JSONObject) -> Unit = {}): JSONArray =
            JSONArray().apply {
                for (values in parsed.getValue(table).rows) {
                    val item = JSONObject()
                    table.columns.forEachIndexed { index, column ->
                        fields[column.name]?.let { item.put(it, values[index] ?: JSONObject.NULL) }
                    }
                    transform(item)
                    put(item)
                }
            }

        fun names(vararg fields: String) = fields.associateWith { it }

        return JSONObject()
            .put("vitalReadings", rows(vitals,
                names("id", "type", "unit", "recordedAt", "updatedAt", "outOfLimit") +
                    mapOf("value1" to "first", "value2" to "second")) { item ->
                val flag = item.getLong("outOfLimit")
                require(flag == 0L || flag == 1L) { "Invalid reading status" }
                item.put("outOfLimit", flag == 1L)
            })
            .put("vitalLimits", rows(limits, names("type", "min1", "max1", "min2", "max2")))
            .put("careRecords", rows(care, names("id", "kind", "title", "details", "status", "created")))
            .put("alerts", rows(alerts,
                names("id", "type", "sourceId", "sourceCode", "occurredAt", "detectedAt", "urgency", "seenAt", "dismissedAt") +
                    mapOf("eventKey" to "key", "sourceRevision" to "revision")))
    }
}
