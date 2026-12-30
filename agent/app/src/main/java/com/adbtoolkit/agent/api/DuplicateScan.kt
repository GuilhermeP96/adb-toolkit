package com.adbtoolkit.agent.api

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest

/** One bounded, read-only scan. Do not retain names or hashes between requests. */
internal class DuplicateScan {
    private var budget = 512L * 1024 * 1024
    private var skipped = 0
    private val buffer = ByteArray(64 * 1024)

    fun scan(root: File): JSONObject {
        val candidates = root.walkTopDown()
            .onEnter { !Files.isSymbolicLink(it.toPath()) }
            .onFail { _, _ -> skipped++ }
            .take(10001).toList()
        val files = candidates.take(10000).filter {
            !Files.isSymbolicLink(it.toPath()) && it.isFile && it.length() >= 1024 * 1024
        }
        val groups = JSONArray()
        var redundant = 0L
        for ((size, matches) in files.groupBy { it.length() }.toSortedMap()) {
            if (matches.size < 2) continue
            val byHash = mutableMapOf<String, MutableList<String>>()
            for (file in matches) {
                val hash = digest(file, size)
                if (hash == null) skipped++
                else byHash.getOrPut(hash) { mutableListOf() }.add(file.relativeTo(root).path)
            }
            for (names in byHash.values) {
                if (names.size < 2) continue
                redundant += size * (names.size - 1)
                groups.put(JSONObject().put("size_bytes", size).put("files", JSONArray(names)))
            }
        }
        return JSONObject().put("folder", root.name).put("groups", groups)
            .put("redundant_bytes", redundant).put("skipped", skipped)
            .put("partial", skipped > 0 || candidates.size > 10000)
    }

    private fun digest(file: File, size: Long): String? {
        if (size > budget || size <= 0) return null
        budget -= size
        val modified = file.lastModified()
        val hash = MessageDigest.getInstance("SHA-256")
        try {
            file.inputStream().use { input ->
                var left = size
                while (left > 0) {
                    val count = input.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
                    if (count < 0) return null
                    hash.update(buffer, 0, count)
                    left -= count
                }
            }
        } catch (_: IOException) {
            return null
        }
        if (file.length() != size || file.lastModified() != modified) return null
        return java.util.Base64.getEncoder().encodeToString(hash.digest())
    }
}
