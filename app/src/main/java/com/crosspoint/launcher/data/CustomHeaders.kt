package com.crosspoint.launcher.data

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection

/**
 * User-defined request headers (e.g. Cloudflare Access `CF-Access-Client-Id` / `CF-Access-Client-Secret`)
 * sent to an OPDS catalog or the CrossPoint Sync server. They are only ever attached to requests for the
 * configured server's own origin, never to CDN, cover or sign-in hosts elsewhere.
 */
object CustomHeaders {
    const val MAX = 2
    private val TOKEN = Regex("[!#$%&'*+.^_`|~0-9A-Za-z-]{1,128}")
    // Headers the app manages itself; overriding them would break auth or framing.
    private val RESERVED = setOf("host", "content-length", "content-type", "transfer-encoding", "connection",
        "authorization", "x-auth-user", "x-auth-key", "cookie")

    /** Drops blank rows and validates the rest; throws IllegalArgumentException with a user-facing message. */
    fun normalize(headers: List<Pair<String, String>>): List<Pair<String, String>> {
        val rows = headers.map { it.first.trim() to it.second.trim() }
            .filter { it.first.isNotEmpty() || it.second.isNotEmpty() }
        require(rows.size <= MAX) { "At most $MAX custom headers are supported" }
        rows.forEach { (name, value) ->
            require(TOKEN.matches(name)) { "Invalid header name \"$name\"" }
            require(name.lowercase() !in RESERVED) { "Header \"$name\" is managed by the app and cannot be overridden" }
            require(value.isNotEmpty() && value.length <= 4096 && value.none { it == '\r' || it == '\n' || it == '\u0000' }) {
                "Invalid value for header \"$name\""
            }
        }
        require(rows.map { it.first.lowercase() }.toSet().size == rows.size) { "Header names must be different" }
        return rows
    }

    fun apply(conn: HttpURLConnection, headers: List<Pair<String, String>>) {
        headers.forEach { (name, value) -> conn.setRequestProperty(name, value) }
    }

    fun toJson(headers: List<Pair<String, String>>): JSONArray = JSONArray().also { arr ->
        headers.forEach { (name, value) -> arr.put(JSONObject().put("name", name).put("value", value)) }
    }

    fun fromJson(arr: JSONArray?): List<Pair<String, String>> {
        if (arr == null) return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.let { it.optString("name") to it.optString("value") }
        }.let { runCatching { normalize(it) }.getOrDefault(emptyList()) }
    }

    fun fromJson(raw: String?): List<Pair<String, String>> =
        if (raw.isNullOrBlank()) emptyList() else runCatching { fromJson(JSONArray(raw)) }.getOrDefault(emptyList())
}
