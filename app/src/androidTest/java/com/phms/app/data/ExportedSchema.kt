package com.phms.app.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject

/**
 * Reads the exported Room schemas (app/schemas, packaged as androidTest assets) and creates an
 * old-version database file from them, the same way Room's MigrationTestHelper.createDatabase
 * does. MigrationTestHelper itself is not used: on this dependency set its kotlinx-serialization
 * runtime is pinned below what room-migration 2.8.5 needs, which fails with AbstractMethodError.
 */
internal object ExportedSchema {
    fun json(version: Int): JSONObject {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        val text = assets.open("${PhmsDatabase::class.java.name}/$version.json").bufferedReader().use { it.readText() }
        return JSONObject(text).getJSONObject("database")
    }

    /** Table name to its exported entity definition (columns, keys, indices, createSql). */
    fun entities(version: Int): Map<String, String> {
        val entities = json(version).getJSONArray("entities")
        return (0 until entities.length()).associate { i ->
            val entity = entities.getJSONObject(i)
            entity.getString("tableName") to entity.toString()
        }
    }

    /** Creates [name] in the target app's test database directory at schema [version]. */
    fun create(context: Context, name: String, version: Int): SQLiteDatabase {
        val schema = json(version)
        check(schema.getInt("version") == version)
        val file = context.getDatabasePath(name)
        check(!file.exists()) { "Refusing to overwrite $name" }
        file.parentFile?.mkdirs()
        val db = SQLiteDatabase.openOrCreateDatabase(file, null)
        db.beginTransaction()
        try {
            val entities = schema.getJSONArray("entities")
            for (i in 0 until entities.length()) {
                val entity = entities.getJSONObject(i)
                val table = entity.getString("tableName")
                db.execSQL(entity.getString("createSql").replace("\${TABLE_NAME}", table))
                val indices = entity.optJSONArray("indices") ?: JSONArray()
                for (j in 0 until indices.length()) {
                    db.execSQL(indices.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", table))
                }
            }
            val setup = schema.getJSONArray("setupQueries")
            for (i in 0 until setup.length()) db.execSQL(setup.getString(i))
            db.version = version
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return db
    }
}
