package com.adbtoolkit.agent.api

import android.app.AppOpsManager
import android.app.usage.StorageStatsManager
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Environment
import android.os.Process
import android.os.StatFs
import android.os.storage.StorageManager
import com.adbtoolkit.agent.server.AgentServer.Companion.jsonError
import com.adbtoolkit.agent.server.AgentServer.Companion.jsonOk
import fi.iki.elonen.NanoHTTPD.Method
import fi.iki.elonen.NanoHTTPD.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class StorageDiagnostics(private val context: Context) {
    companion object {
        val routes = setOf("/api/storage/analysis", "/api/storage/duplicates", "/api/apps/storage", "/api/apps/unused")
    }

    private val scanning = AtomicBoolean()

    @Suppress("DEPRECATION")
    private fun hasUsageAccess(): Boolean {
        val ops = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        return ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName) ==
            AppOpsManager.MODE_ALLOWED
    }

    fun handle(path: String, method: Method, params: Map<String, String>): Response {
        if (method != Method.GET) return jsonError("GET only", Response.Status.METHOD_NOT_ALLOWED)
        return when (path) {
            "/api/storage/analysis" -> {
                val fs = StatFs(Environment.getDataDirectory().path)
                jsonOk(JSONObject().put("total_bytes", fs.totalBytes).put("free_bytes", fs.freeBytes)
                    .put("available_bytes", fs.availableBytes).put("used_bytes", fs.totalBytes - fs.freeBytes)
                    .put("usage_access", hasUsageAccess()))
            }
            "/api/storage/duplicates" -> duplicates(params["folder"] ?: "Download")
            else -> {
                if (!hasUsageAccess()) return jsonError("Enable Usage access for ADB Toolkit Agent", Response.Status.FORBIDDEN)
                try {
                    if (path == "/api/apps/storage") storage() else unused(params["days"] ?: "30")
                } catch (_: SecurityException) {
                    jsonError("Usage access denied", Response.Status.FORBIDDEN)
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun apps() = context.packageManager.getInstalledApplications(0)
        .filter { it.flags and ApplicationInfo.FLAG_SYSTEM == 0 }

    private fun storage(): Response {
        val manager = context.getSystemService(Context.STORAGE_STATS_SERVICE) as StorageStatsManager
        val skipped = JSONArray()
        val rows = apps().mapNotNull { app ->
            val stats = try {
                manager.queryStatsForPackage(StorageManager.UUID_DEFAULT, app.packageName, Process.myUserHandle())
            } catch (_: IOException) {
                null
            } catch (_: android.content.pm.PackageManager.NameNotFoundException) {
                null
            }
            if (stats == null) {
                skipped.put(app.packageName)
                return@mapNotNull null
            }
            // Android already includes cacheBytes in dataBytes.
            JSONObject().put("package", app.packageName).put("app_bytes", stats.appBytes)
                .put("data_bytes", stats.dataBytes).put("cache_bytes", stats.cacheBytes)
                .put("total_bytes", stats.appBytes + stats.dataBytes)
        }.sortedByDescending { it.getLong("total_bytes") }
        return jsonOk(JSONObject().put("apps", JSONArray(rows)).put("skipped", skipped))
    }

    private fun unused(value: String): Response {
        val days = value.toIntOrNull()?.takeIf { it in 1..365 } ?: return jsonError("days must be 1..365")
        val now = System.currentTimeMillis()
        val cutoff = now - TimeUnit.DAYS.toMillis(days.toLong())
        val manager = context.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
        val history = manager.queryAndAggregateUsageStats(now - TimeUnit.DAYS.toMillis(730), now)
        val candidates = JSONArray()
        val unknown = JSONArray()
        for (app in apps()) {
            val last = history[app.packageName]?.lastTimeUsed ?: 0L
            if (last == 0L) unknown.put(app.packageName)
            else if (last < cutoff) candidates.put(JSONObject().put("package", app.packageName).put("last_used_ms", last))
        }
        return jsonOk(JSONObject().put("days", days).put("apps", candidates).put("unknown", unknown))
    }

    @Suppress("DEPRECATION")
    private fun duplicates(folder: String): Response {
        if (folder !in setOf("Download", "DCIM", "Pictures", "Movies", "Documents", "Music")) {
            return jsonError("Unsupported shared folder")
        }
        val root = Environment.getExternalStorageDirectory().resolve(folder)
        if (!root.isDirectory || !root.canRead() || java.nio.file.Files.isSymbolicLink(root.toPath())) {
            return jsonError("Folder unavailable", Response.Status.FORBIDDEN)
        }
        if (!scanning.compareAndSet(false, true)) return jsonError("Scan in progress", Response.Status.CONFLICT)
        return try {
            jsonOk(DuplicateScan().scan(root))
        } finally {
            scanning.set(false)
        }
    }
}
