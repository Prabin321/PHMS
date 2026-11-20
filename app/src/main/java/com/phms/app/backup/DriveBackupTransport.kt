package com.phms.app.backup

import android.net.Uri
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal data class RemoteBackup(
    val fileId: String,
    val name: String,
    val modifiedTime: String,
    val size: Long
)

/** Google Drive v3 appDataFolder transport. Accepts only encrypted bytes. */
internal class DriveBackupTransport(private val token: String) {
    init { require(token.isNotBlank()) }

    suspend fun uploadVerified(name: String, ciphertext: ByteArray): String = withContext(Dispatchers.IO) {
        require(name.matches(Regex("phms-[0-9]+-[0-9]+\\.phmsbak")))
        require(ciphertext.size in 45..MAX_BYTES)
        val metadata = JSONObject().put("name", name)
            .put("mimeType", "application/octet-stream")
            .put("parents", org.json.JSONArray().put("appDataFolder"))
            .toString().toByteArray()
        val init = connection(
            "https://www.googleapis.com/upload/drive/v3/files?uploadType=resumable&fields=id,name,size",
            "POST"
        )
        val location = try {
            init.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            init.setRequestProperty("X-Upload-Content-Type", "application/octet-stream")
            init.setRequestProperty("X-Upload-Content-Length", ciphertext.size.toString())
            init.doOutput = true
            init.outputStream.use { it.write(metadata) }
            requireStatus(init, setOf(200, 201))
            init.getHeaderField("Location") ?: throw IOException("Missing Drive upload session")
        } finally { init.disconnect() }
        val target = URL(location)
        require(target.protocol == "https" &&
            target.host in setOf("www.googleapis.com", "content.googleapis.com")) {
            "Invalid Drive upload destination"
        }
        val upload = connection(location, "PUT")
        val id = try {
            upload.setRequestProperty("Content-Type", "application/octet-stream")
            upload.setFixedLengthStreamingMode(ciphertext.size)
            upload.doOutput = true
            upload.outputStream.use { it.write(ciphertext) }
            requireStatus(upload, setOf(200, 201))
            JSONObject(readBounded(upload.inputStream, 16384).toString(Charsets.UTF_8)).getString("id")
        } finally { upload.disconnect() }
        require(id.matches(Regex("[A-Za-z0-9_-]+")))
        // Verify actual remotely stored bytes before reporting success.
        if (!MessageDigest.isEqual(ciphertext, download(id)))
            throw IOException("Drive uploaded content did not verify")
        id
    }

    suspend fun list(ownerId: Long): List<RemoteBackup> = withContext(Dispatchers.IO) {
        require(ownerId > 0)
        val output = mutableListOf<RemoteBackup>()
        val prefix = "phms-$ownerId-"
        var next: String? = null
        var page = 0
        do {
            if (++page > 20) throw IOException("Backup listing exceeded page limit")
            val query = "spaces=appDataFolder&fields=" +
                Uri.encode("nextPageToken,files(id,name,size,modifiedTime)") + "&pageSize=100" +
                (next?.let { "&pageToken=" + Uri.encode(it) } ?: "")
            val call = connection("https://www.googleapis.com/drive/v3/files?$query", "GET")
            val json = try {
                requireStatus(call, setOf(200))
                JSONObject(readBounded(call.inputStream, 1048576).toString(Charsets.UTF_8))
            } finally { call.disconnect() }
            val files = json.optJSONArray("files")
            if (files != null) for (i in 0 until files.length()) {
                val f = files.getJSONObject(i)
                val name = f.optString("name")
                val id = f.optString("id")
                if (name.startsWith(prefix) && name.endsWith(".phmsbak") &&
                    id.matches(Regex("[A-Za-z0-9_-]+"))) {
                    output.add(RemoteBackup(
                        id, name, f.optString("modifiedTime"),
                        f.optString("size").toLongOrNull() ?: -1
                    ))
                }
            }
            next = json.optString("nextPageToken").ifBlank { null }
        } while (next != null)
        output.sortedByDescending { it.modifiedTime }
    }

    suspend fun download(id: String): ByteArray = withContext(Dispatchers.IO) {
        require(id.matches(Regex("[A-Za-z0-9_-]+")))
        val call = connection("https://www.googleapis.com/drive/v3/files/$id?alt=media", "GET")
        try {
            requireStatus(call, setOf(200))
            readBounded(call.inputStream, MAX_BYTES)
        } finally { call.disconnect() }
    }

    private fun connection(url: String, method: String): HttpsURLConnection =
        (URL(url).openConnection() as HttpsURLConnection).apply {
            requestMethod = method
            instanceFollowRedirects = false
            connectTimeout = 15000
            readTimeout = 60000
            setRequestProperty("Authorization", "Bearer $token")
        }

    private fun requireStatus(call: HttpURLConnection, expected: Set<Int>) {
        if (call.responseCode !in expected)
            throw IOException("Google Drive rejected request (HTTP ${call.responseCode})")
    }

    private fun readBounded(input: java.io.InputStream, maxBytes: Int): ByteArray =
        input.use {
            val result = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val count = it.read(buffer)
                if (count == -1) break
                if (result.size() + count > maxBytes) throw IOException("Drive data exceeds size limit")
                result.write(buffer, 0, count)
            }
            result.toByteArray()
        }

    private companion object { const val MAX_BYTES = 36 * 1024 * 1024 }
}
