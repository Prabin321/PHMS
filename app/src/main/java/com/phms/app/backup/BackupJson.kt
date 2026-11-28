package com.phms.app.backup

import android.util.JsonReader
import android.util.JsonToken
import java.io.IOException
import java.nio.ByteBuffer
import org.json.JSONArray
import org.json.JSONObject

/** Parse authenticated plaintext without accepting duplicate keys, invalid UTF-8 or trailing values. */
internal fun parseBackupJson(bytes: ByteArray): JSONObject = try {
    val text = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
    JsonReader(text.reader()).use { reader ->
        val root = reader.readBackupValue(0) as? JSONObject ?: throw IllegalArgumentException("Invalid backup object")
        require(reader.peek() == JsonToken.END_DOCUMENT) { "Unexpected data after backup" }
        root
    }
} catch (_: IOException) {
    throw IllegalArgumentException("Invalid backup JSON")
} catch (_: IllegalStateException) {
    throw IllegalArgumentException("Invalid backup JSON")
}

private fun JsonReader.readBackupValue(depth: Int): Any {
    require(depth <= 16) { "Backup JSON is nested too deeply" }
    return when (peek()) {
        JsonToken.BEGIN_OBJECT -> JSONObject().also { result ->
            beginObject()
            while (hasNext()) {
                val key = nextName()
                require(!result.has(key)) { "Duplicate backup field" }
                result.put(key, readBackupValue(depth + 1))
            }
            endObject()
        }
        JsonToken.BEGIN_ARRAY -> JSONArray().also { result ->
            beginArray()
            while (hasNext()) result.put(readBackupValue(depth + 1))
            endArray()
        }
        JsonToken.STRING -> nextString()
        JsonToken.NUMBER -> {
            val value = nextString()
            value.toIntOrNull() ?: value.toLongOrNull() ?: value.toDoubleOrNull()?.takeIf { it.isFinite() }
                ?: throw IllegalArgumentException("Invalid backup number")
        }
        JsonToken.BOOLEAN -> nextBoolean()
        JsonToken.NULL -> JSONObject.NULL.also { nextNull() }
        else -> throw IllegalArgumentException("Invalid backup JSON value")
    }
}
