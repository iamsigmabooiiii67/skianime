package com.skianime.app.data

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import org.json.JSONObject

internal data class SavedResource(
    val uri: String,
    val bytes: Long = 0,
    val total: Long = -1,
    val etag: String? = null,
    val modified: String? = null,
    val complete: Boolean = false
) {
    val validator: String? get() = etag?.takeUnless { it.startsWith("W/") } ?: modified
}

internal class DownloadCheckpoint(private val file: File, private val directory: String) {
    private val resources = linkedMapOf<String, SavedResource>()
    private var savedAt = 0L
    private var valid = false

    init {
        if (file.isFile && file.length() < 8 * 1024 * 1024) {
            file.bufferedReader().use { reader ->
                valid = runCatching { JSONObject(reader.readLine().orEmpty()).optString("directory") == directory }.getOrDefault(false)
                if (valid) reader.lineSequence().forEach { line ->
                    val item = runCatching { JSONObject(line) }.getOrNull() ?: return@forEach
                    val key = item.optString("key").takeIf { it.isNotBlank() } ?: return@forEach
                    resources[key] = SavedResource(item.optString("uri"), item.optLong("bytes"), item.optLong("total", -1),
                        item.optString("etag").takeIf { it.isNotBlank() }, item.optString("modified").takeIf { it.isNotBlank() },
                        item.optBoolean("complete"))
                }
            }
        }
    }

    fun get(key: String): SavedResource? = resources[key]

    fun put(key: String, resource: SavedResource, force: Boolean = false) {
        resources[key] = resource
        val now = System.nanoTime()
        if (!force && now - savedAt < 2_000_000_000L) return
        file.parentFile?.mkdirs()
        if (!valid || file.length() > 4 * 1024 * 1024) compact()
        FileOutputStream(file, true).use { output ->
            output.write(("\n" + encode(key, resource) + "\n").toByteArray())
            if (force) output.fd.sync()
        }
        savedAt = now
    }

    private fun compact() {
        val temp = File(file.path + ".tmp")
        FileOutputStream(temp).use { output ->
            output.write((JSONObject().put("directory", directory).toString() + "\n").toByteArray())
            resources.forEach { (key, value) -> output.write((encode(key, value) + "\n").toByteArray()) }
            output.fd.sync()
        }
        if (!temp.renameTo(file)) throw IOException("Could not save download checkpoint")
        valid = true
    }

    private fun encode(key: String, value: SavedResource) = JSONObject().put("key", key).put("uri", value.uri)
        .put("bytes", value.bytes).put("total", value.total).put("etag", value.etag.orEmpty())
        .put("modified", value.modified.orEmpty()).put("complete", value.complete).toString()

    fun clear() { file.delete(); File(file.path + ".tmp").delete() }
}
