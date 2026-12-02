package com.crosspoint.launcher.reader

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.UUID

/** Local offsets remain readable on upgrade. A portable bookmark is identified by its firmware XPath hash. */
class ReaderBookmarks(private val prefs: SharedPreferences, bookPath: String, private val spine: List<Int>) {
    private val key = "$bookPath.bookmarks"
    private fun rows(): MutableList<JSONObject> {
        val array = JSONArray(prefs.getString(key, "[]"))
        return MutableList(array.length()) { array.getJSONObject(it) }
    }
    private fun save(items: List<JSONObject>) = prefs.edit().putString(key, JSONArray(items).toString()).apply()
    private fun same(a: JSONObject, b: JSONObject) = if (a.has("id") && b.has("id")) a.getString("id") == b.getString("id")
        else a.optInt("chapter") == b.optInt("chapter") && a.optInt("offset") == b.optInt("offset")
    fun items() = synchronized(lock) { rows().filter { it.optInt("deleted") == 0 } }

    fun put(item: JSONObject) = synchronized(lock) {
        val rows = rows()
        val existing = rows.firstOrNull { same(it, item) }
        item.put("target", existing?.optString("target")).remove("ack")
        item.put("edit", UUID.randomUUID().toString())
        rows.removeAll { same(it, item) }
        rows.add(item)
        save(rows.sortedWith(compareBy({ it.optInt("chapter") }, { it.optInt("offset") })))
    }

    fun change(item: JSONObject, name: String?) = synchronized(lock) {
        val rows = rows()
        val local = rows.firstOrNull { same(it, item) && it.optInt("deleted") == 0 } ?: return@synchronized
        if (name == null && local.optString("target").isEmpty()) rows.remove(local)
        else {
            if (name == null) local.put("deleted", 1) else local.put("name", name)
            local.remove("ack")
            local.put("edit", UUID.randomUUID().toString())
        }
        save(rows)
    }

    fun pending(scope: String): List<JSONObject> = synchronized(lock) {
        val rows = rows()
        val pending = rows.filter { it.has("id") && it.optString("ack") != scope &&
            (it.optInt("deleted") == 0 || it.optString("target") == scope) }
        if (pending.any { it.optString("target") != scope }) {
            pending.forEach { it.put("target", scope) }
            save(rows)
        }
        pending
    }

    fun acknowledge(scope: String, sent: List<JSONObject>) = synchronized(lock) {
        val rows = rows()
        for (item in sent) {
            val local = rows.firstOrNull { same(it, item) && it.optString("target") == scope && it.optString("edit") == item.optString("edit") } ?: continue
            if (local.optInt("deleted") == 1) rows.remove(local) else local.put("ack", scope)
        }
        save(rows)
    }

    fun merge(scope: String, incoming: JSONArray) = synchronized(lock) {
        val rows = rows()
        for (i in 0 until incoming.length()) {
            val remote = incoming.getJSONObject(i)
            val id = remote.optString("id")
            val local = rows.firstOrNull { it.optString("id") == id && (it.optInt("deleted") == 0 || it.optString("target") == scope) }
            if (local != null && local.optString("ack") != scope) continue
            if (remote.optInt("deleted") == 1) {
                if (local != null) rows.remove(local)
                continue
            }
            val path = remote.optString("xpath")
            if (path.isEmpty() || path.toByteArray().size > 512 || id != idFor(path)) continue
            val chapter = spine.indexOf(EpubPosition.spine(path) ?: remote.optInt("si", -1))
            if (chapter < 0) continue
            val item = local ?: JSONObject().also(rows::add)
            for (field in wireFields) if (remote.has(field)) item.put(field, remote.get(field))
            item.put("chapter", chapter).put("percent", (item.optDouble("percentage", 0.0) * 100).toInt())
                .put("text", item.optString("summary")).put("target", scope).put("ack", scope)
        }
        save(rows)
    }

    companion object {
        private val lock = Any()
        private val wireFields = arrayOf("id", "xpath", "percentage", "summary", "si", "pc", "pp", "name", "vo")
        fun wire(item: JSONObject): JSONObject = if (item.optInt("deleted") == 1)
            JSONObject().put("id", item.getString("id")).put("deleted", 1) else JSONObject(item, wireFields)
        fun idFor(path: String) = MessageDigest.getInstance("SHA-256").digest(path.toByteArray())
            .take(8).joinToString("") { "%02x".format(it) }
    }
}
