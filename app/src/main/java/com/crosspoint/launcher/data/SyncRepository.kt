package com.crosspoint.launcher.data

import com.crosspoint.launcher.reader.ReaderClippings
import com.crosspoint.launcher.reader.ReaderBookmarks
import com.crosspoint.launcher.reader.EpubBook
import android.content.Context
import android.util.AtomicFile
import com.crosspoint.launcher.model.Book
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import kotlinx.coroutines.*

/** CrossPoint Sync's device API. Call on Dispatchers.IO; requests are deliberately sequential. */
class SyncRepository(private val context: Context) {
    private val credentials = AtomicFile(File(context.noBackupFilesDir, "sync-account.json"))
    private val cacheDir = File(context.cacheDir, "sync").apply { mkdirs() }
    private fun account(): JSONObject? = runCatching { JSONObject(credentials.openRead().use { it.reader().readText() }) }.getOrNull()
    val connected: Boolean get() = account() != null
    val server: String get() = account()?.optString("server") ?: DEFAULT_SERVER
    val username: String get() = account()?.optString("username").orEmpty()
    /** Custom headers (e.g. Cloudflare Access) sent with every request to the sync server, and nowhere else. */
    val headers: List<Pair<String, String>> get() = CustomHeaders.fromJson(account()?.optJSONArray("headers"))

    @Synchronized fun connect(server: String, username: String, password: String, signup: Boolean = false,
        headers: List<Pair<String, String>> = emptyList()) {
        val url = URL(server.trim().trimEnd('/'))
        require(url.protocol == "https" && url.host.isNotBlank() && url.userInfo == null && url.query == null && url.ref == null) {
            "Enter an HTTPS server address"
        }
        require(Regex("[A-Za-z0-9._@+\\-]{1,64}").matches(username.trim()) && password.isNotEmpty()) { "Enter your sync username and password" }
        require(username.none { it == '\r' || it == '\n' }) { "Invalid username" }
        val candidate = JSONObject().put("server", url.toString().trimEnd('/'))
            .put("username", username.trim()).put("key", hash(password.toByteArray(), "MD5"))
            .put("headers", CustomHeaders.toJson(CustomHeaders.normalize(headers)))
        if (signup) request(candidate, "/users/create", JSONObject()
            .put("username", username.trim()).put("password", candidate.getString("key")), "POST")
        request(candidate, "/users/auth") // Verify before replacing a working account.
        save(candidate)
    }

    /** Replaces the connected account's custom headers after checking the server still accepts the account. */
    @Synchronized fun updateHeaders(headers: List<Pair<String, String>>) {
        val candidate = JSONObject((account() ?: error("Log in first")).toString())
            .put("headers", CustomHeaders.toJson(CustomHeaders.normalize(headers)))
        request(candidate, "/users/auth")
        save(candidate)
    }

    private fun save(account: JSONObject) {
        val output = credentials.startWrite()
        try { output.write(account.toString().toByteArray()); credentials.finishWrite(output) }
        catch (e: Exception) { credentials.failWrite(output); throw e }
    }

    @Synchronized fun disconnect() {
        accountScope?.let { id ->
            AtomicFile(File(cacheDir, "$id-stats.json")).delete()
            if (statsMemory?.first == id) statsMemory = null
        }
        credentials.delete()
    }

    val accountScope: String? get() = account()?.let { scope(it) }

    private fun scope(account: JSONObject) = hash((account.getString("server") + account.getString("username")).toByteArray())

    private fun listItems(account: JSONObject, path: String): JSONArray {
        val items = JSONArray()
        val cursors = mutableSetOf<String>()
        var url = path
        while (true) {
            val page = request(account, url)
            val rows = page.getJSONArray("items")
            for (i in 0 until rows.length()) items.put(rows.getJSONObject(i))
            if (page.isNull("next")) return items // Also accepts unpaged responses from older servers.
            val cursor = page.getString("next")
            check(cursor.isNotEmpty() && cursors.add(cursor)) { "Invalid library pagination" }
            val separator = if ('?' in path) '&' else '?'
            url = "$path${separator}cursor=${URLEncoder.encode(cursor, "UTF-8")}"
        }
    }

    private fun documents(account: JSONObject): JSONArray {
        val cache = AtomicFile(File(cacheDir, "${scope(account)}-documents.json"))
        fun cached() = runCatching {
            val page = JSONObject(cache.openRead().bufferedReader().use { it.readText() })
            page.getJSONArray("items").takeIf { page.isNull("next") }
        }.getOrNull()
        if (System.currentTimeMillis() - cache.baseFile.lastModified() < 15 * 60_000) {
            cached()?.let { return it }
        }
        return try {
            val items = listItems(account, "/api/v1/documents")
            val output = cache.startWrite()
            try {
                output.write(JSONObject().put("items", items).toString().toByteArray())
                cache.finishWrite(output)
            } catch (e: Exception) { cache.failWrite(output); throw e }
            items
        } catch (e: Exception) {
            if (e is SecurityException) throw e
            cached() ?: throw e
        }
    }

    /** Reuse a cover already in the user's synced library before querying the public catalog. */
    @Synchronized fun lookup(title: String, author: String = ""): Book? {
        val account = account() ?: return null
        val match = matchingDocument(account, title, author) ?: return null
        val url = match.optString("cover_url").takeUnless { it.isEmpty() || it == "null" }
        val absolute = if (url?.startsWith("/api/v1/library/covers/") == true) account.getString("server") + url else url
        val authorName = if (match.isNull("author")) "" else match.getString("author")
        return Book("", match.optString("title"), authorName, absolute?.let(::cover), 0)
    }

    private fun matchingDocument(account: JSONObject, title: String, author: String): JSONObject? {
        val docs = documents(account)
        val matches = (0 until docs.length()).map { docs.getJSONObject(it) }.filter {
            val sameTitle = normalize(it.optString("title")) == normalize(title) && title.isNotBlank()
            val sameAuthor = author.isBlank() || normalize(it.optString("author")) == normalize(author)
            sameTitle && sameAuthor
        }
        return matches.singleOrNull()
    }

    @Synchronized internal fun findWallpaperCover(title: String, author: String): Book? =
        runCatching { lookup(title, author) }.getOrNull()?.takeIf { it.coverPath != null } ?: metadataLookup(title, author)

    @Synchronized fun lookupExternal(title: String, author: String = "", sourceId: String? = null): Book? {
        val account = account()
        val library = runCatching { lookup(title, author) }
        val known = library.getOrNull()
        if (known?.coverPath != null) return known
        val result = metadataLookup(title, author.ifBlank { known?.author.orEmpty() }) ?: known ?: Book("", title, author, null, 0)
        if (account != null && library.isSuccess && known == null) {
            val document = sourceId ?: "external-" + hash((title + "\n" + author).toByteArray()).take(32)
            registerForLookup(account, JSONObject().put("document", document).put("title", result.title).put("authors", result.author))
        }
        return result
    }

    @Synchronized fun lookupKindle(asin: String): Book? {
        val account = account() ?: return null
        val result = request(account, "/api/v1/connectors/kindle/lookup",
            JSONObject().put("external_id", "EBOK:$asin"), "POST")
        val metadata = result.optJSONObject("book") ?: return null
        val title = metadata.optString("title").takeUnless { it.isBlank() || it == asin } ?: return null
        return lookupExternal(title, metadata.optString("author").takeUnless { it == "null" }.orEmpty(), "kindle-$asin")
    }

    @Synchronized fun fetchCover(book: Book): Book {
        val cached = cachedMetadata(book)
        if (cached.coverPath != null) return cached
        val attempt = File(localCoverFile(book).path + ".metadata-attempt")
        if (attempt.isFile && System.currentTimeMillis() - attempt.lastModified() < 24 * 60 * 60_000L) return cached
        val account = account()
        val library = runCatching { lookup(book.title, book.author) }
        val known = library.getOrNull()
        if (account != null && library.isSuccess && known == null) {
            val file = File(book.filePath)
            registerForLookup(account, bookServiceIds(file).put("document", documentId(book)).put("title", book.title)
                .put("authors", book.author).put("filename", file.name).put("filesize", file.length()))
        }
        val found = known?.takeIf { it.coverPath != null } ?: metadataLookup(book.title, book.author, book.isbn)
        if (book.author.isBlank()) found?.author?.takeIf { it.isNotBlank() }?.let {
            File(localCoverFile(book).path + ".author").writeText(it)
        }
        found?.coverPath?.let { localCoverFile(book).writeText(it) } ?: attempt.writeText("")
        return book.copy(author = book.author.ifBlank { found?.author.orEmpty() }, coverPath = found?.coverPath ?: book.coverPath)
    }

    /** Register with a connected library when available. Public metadata lookup also works during a sync outage. */
    private fun registerForLookup(account: JSONObject, item: JSONObject) {
        try {
            request(account, "/api/v1/documents", JSONObject().put("items", JSONArray().put(item)))
            AtomicFile(File(cacheDir, "${scope(account)}-documents.json")).delete()
        } catch (_: java.io.IOException) {
            // Opening the book also registers it through the normal reading-progress queue.
        } catch (_: SecurityException) {
            // The public catalog does not depend on the sync login.
        }
    }

    private fun metadataLookup(title: String, author: String, isbn: String = ""): Book? {
        fun get(path: String): JSONObject? {
            val conn = connection(URL("https://api.metadata.dev$path"))
            try {
                if (conn.responseCode == 404) return null
                check(conn.responseCode in 200..299) { "Metadata lookup failed (${conn.responseCode})" }
                val json = conn.inputStream.use { it.readBytesBounded(2 * 1024 * 1024) }
                return JSONObject(json.toString(Charsets.UTF_8))
            } finally { conn.disconnect() }
        }
        val edition = isbn.takeIf { it.isNotEmpty() }?.let { get("/books/" + URLEncoder.encode(it, "UTF-8")) }
        val record = edition ?: run {
            val query = "/books?title=" + URLEncoder.encode(title, "UTF-8") +
                if (author.isBlank()) "" else "&author=" + URLEncoder.encode(author, "UTF-8")
            val books = get(query)?.optJSONArray("books") ?: return null
            val matches = (0 until books.length()).map { books.getJSONObject(it) }.filter {
                metadataKey(it.optString("title")) == metadataKey(title) &&
                    (author.isBlank() || authorKey(it.optString("author")) == authorKey(author))
            }
            if (matches.map { authorKey(it.optString("author")) }.distinct().size != 1) return null
            matches.firstOrNull { !it.isNull("cover_url") } ?: matches.firstOrNull() ?: return null
        }
        val url = record.optString("cover_url").takeUnless { it.isEmpty() || it == "null" }
        return Book("", record.optString("title", title), record.optString("author").takeUnless { it == "null" }.orEmpty(),
            url?.let { cover(it) }, 0)
    }

    private fun java.io.InputStream.readBytesBounded(limit: Int): ByteArray {
        val output = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = read(buffer)
            if (count < 0) return output.toByteArray()
            check(output.size() + count <= limit) { "Response exceeds 2 MiB" }
            output.write(buffer, 0, count)
        }
    }

    private fun metadataKey(value: String) = java.text.Normalizer.normalize(value.lowercase(java.util.Locale.ROOT), java.text.Normalizer.Form.NFD)
        .replace(Regex("\\p{M}"), "").replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    private fun authorKey(value: String) = metadataKey(value).split(' ').sorted().joinToString(" ")

    fun documentId(book: Book): String {
        val account = account()
        val cached = File(localCoverFile(book).path + ".${account?.let { scope(it) }.orEmpty()}.document")
        if (cached.isFile) cached.readText().takeIf { Regex("[A-Za-z0-9._-]{1,64}").matches(it) }?.let { return it }
        runCatching {
            account?.let { matchingDocument(it, book.title, book.author)?.getString("document") }
        }.getOrNull()?.takeIf { Regex("[A-Za-z0-9._-]{1,64}").matches(it) }?.let {
            cached.writeText(it)
            return it
        }
        // The firmware defaults to MD5 of the filename, including its extension. Keep existing library and cached IDs.
        return hash(File(book.filePath).name.toByteArray(), "MD5").also { cached.writeText(it) }
    }

    private val pending = context.getSharedPreferences("sync_pending", Context.MODE_PRIVATE)
    private val sessions = context.getSharedPreferences("reading_sessions", Context.MODE_PRIVATE)

    fun recordSession(book: EpubBook, start: Long, seconds: Long, document: String? = null) {
        if (seconds !in 10..604800) return
        val sessionId = "$start-" + deviceId.replace("-", "").take(12)
        val zone = java.util.TimeZone.getDefault().getOffset(start * 1000) / 60000
        val item = JSONObject().put("session_id", sessionId).put("started_at", start)
            .put("seconds", seconds).put("ended_at", start + seconds).put("utc_offset_minutes", zone)
            .put("document", document).put("path", book.file.path).put("title", book.title).put("author", book.author)
            .put("account", accountScope)
        sessions.edit().putString(sessionId, item.toString()).apply()
    }

    fun syncReaderData(document: String, bookmarks: ReaderBookmarks, expectedAccount: String) = synchronized(readerSyncLock) {
        val account = account()?.takeIf { scope(it) == expectedAccount } ?: return@synchronized
        val path = "/api/v1/bookmarks/" + URLEncoder.encode(document, "UTF-8")
        val probe = try { request(account, "$path?cursor=0&limit=1") } catch (e: SyncHttpException) {
            if (e.status == 404 || e.status == 405) return@synchronized else throw e
        }
        if (probe.optInt("sync_version") != 2) return@synchronized
        val result = runCatching { syncBookmarks(account, path, "$expectedAccount#$document", bookmarks) }
        uploadSessions(account, expectedAccount)
        result.getOrThrow()
    }

    private fun syncBookmarks(account: JSONObject, path: String, target: String, bookmarks: ReaderBookmarks) {
        val expectedAccount = scope(account)
        bookmarks.pending(target).sortedByDescending { it.optInt("deleted") }.chunked(10).forEach { batch ->
            val response = request(account, path, JSONObject().put("items", JSONArray(batch.map(ReaderBookmarks::wire))))
            check(response.getInt("accepted") == batch.size) { "Bookmark upload was not acknowledged" }
            bookmarks.acknowledge(target, batch)
        }
        var cursor = 0L
        do {
            val page = request(account, "$path?cursor=$cursor&limit=10")
            val items = page.getJSONArray("items")
            val next = page.getLong("cursor")
            val more = page.getBoolean("more")
            check(next >= cursor && (!more || items.length() > 0 && next > cursor)) { "Invalid bookmark pagination" }
            if (accountScope != expectedAccount) return
            bookmarks.merge(target, items)
            cursor = next
        } while (more)
    }

    private fun uploadSessions(account: JSONObject, scope: String) {
        val waiting = sessions.all.values.filterIsInstance<String>().map(::JSONObject)
            .filter { !it.has("account") || it.optString("account") == scope }.sortedBy { it.getLong("started_at") }
        for (batch in waiting.take(200).chunked(20)) {
            if (accountScope != scope) return
            val items = JSONArray()
            for (item in batch) {
                val file = File(item.getString("path"))
                val id = item.optString("document").ifEmpty {
                    if (!file.isFile) return@ifEmpty hash(file.name.toByteArray(), "MD5")
                    documentId(Book(file.path, item.optString("title"), item.optString("author"), null, file.lastModified()))
                }
                item.put("account", scope).put("document", id)
                sessions.edit().putString(item.getString("session_id"), item.toString()).apply()
                items.put(JSONObject(item, arrayOf("session_id", "document", "started_at", "ended_at", "seconds", "utc_offset_minutes")))
            }
            val response = request(account, "/api/v1/stats/sessions", JSONObject().put("device_id", deviceId).put("items", items))
            val accepted = response.getJSONArray("accepted_session_ids")
            val ids = (0 until accepted.length()).map { accepted.getString(it) }.toSet()
            val sent = (0 until items.length()).map { items.getJSONObject(it).getString("session_id") }
            val editor = sessions.edit()
            sent.filter { it in ids }.forEach { editor.remove(it) }
            editor.apply()
            check(ids.containsAll(sent)) { "Reading time upload was not fully acknowledged" }
        }
    }
    private val deviceId: String = pending.getString("device_id", null) ?: java.util.UUID.randomUUID().toString().also {
        pending.edit().putString("device_id", it).apply()
    }

    /** Apply journals locally before any networking, so leaving the reader offline is safe. */
    fun queueProgress(document: String, title: String, author: String, filename: String, chapter: Int, offset: Int, percentage: Double,
        locator: String = "crosspoint-launcher:$chapter:$offset", atMillis: Long = System.currentTimeMillis(),
        language: String = "", serviceIds: JSONObject = JSONObject()) = synchronized(journalLock) {
        val account = account() ?: return@synchronized
        val pendingKey = "${scope(account)}:$document"
        val previous = pending.getString(pendingKey, null)?.let { JSONObject(it) }
        if (previous != null && previous.optLong("at_ms", previous.optLong("at") * 1000) > atMillis) return@synchronized
        val body = JSONObject().put("document", document).put("device_id", deviceId).put("device", DEVICE_NAME)
            .put("progress", locator).put("percentage", percentage.coerceIn(0.0, 1.0))
            .put("metadata", JSONObject(serviceIds.toString()).put("title", title).put("authors", author).put("filename", filename)
                .apply { if (language.isNotBlank()) put("language", language) })
        pending.edit().putString(pendingKey, JSONObject()
            .put("at_ms", atMillis).put("at", atMillis / 1000).put("body", body).toString()).apply()
    }

    /** Off by default, like the firmware's Sync Clippings toggle in CrossPoint Sync settings. */
    var syncClippings: Boolean
        get() = pending.getBoolean("sync_clippings", false)
        set(value) { pending.edit().putBoolean("sync_clippings", value).apply() }

    /**
     * The firmware's clipping sync for one book (sync_version 2): tombstones, then pending uploads, then every remote
     * revision. Server ids, revisions and layout hints are kept verbatim so the firmware can restore them.
     */
    fun syncClippings(document: String, clippings: ReaderClippings) {
        if (!syncClippings) return
        val account = account() ?: return
        val path = "/api/v1/clippings/${URLEncoder.encode(document, "UTF-8")}"
        check(request(account, "$path?cursor=0&limit=1&format=reader").optInt("sync_version") == 2) {
            "Clipping sync needs a CrossPoint Sync server with clipping support"
        }
        clippings.deletions().chunked(50).forEach { ids ->
            request(account, path, JSONObject().put("items", JSONArray(ids.map { JSONObject().put("id", it).put("deleted", 1) })))
            clippings.synced(emptyList(), ids)
        }
        clippings.pending().chunked(50).forEach { batch ->
            request(account, path, JSONObject().put("items", JSONArray(batch.map { item ->
                JSONObject(item.toString()).apply { remove("pending"); remove("revision") }
            })))
            clippings.synced(batch.map { it.getString("id") }, emptyList())
        }
        // ponytail: rescans the book's whole clipping history each sync, like the firmware; persist the cursor if it grows.
        var cursor = 0L
        do {
            val page = request(account, "$path?cursor=$cursor&limit=100&format=reader")
            val items = page.optJSONArray("items")
            for (i in 0 until (items?.length() ?: 0)) clippings.applyRemote(items!!.getJSONObject(i))
            val next = page.optLong("cursor", cursor)
            check(next >= cursor && (next > cursor || !page.optBoolean("more"))) { "Invalid clipping pagination" }
            cursor = next
        } while (page.optBoolean("more"))
    }

    data class RemoteProgress(val locator: String, val percentage: Double, val timestamp: Long, val device: String)

    /** Newest record wins, including reading backwards; never replace a newer offline position. */
    fun latestProgress(document: String, localAtMillis: Long): RemoteProgress? {
        val account = account() ?: return null
        val devices = request(account, "/api/v1/progress/${URLEncoder.encode(document, "UTF-8")}").getJSONArray("devices")
        val latest = (0 until devices.length()).map { devices.getJSONObject(it) }
            .maxByOrNull { it.optLong("timestamp") } ?: return null
        val timestamp = latest.optLong("timestamp") * 1000
        val queuedKey = "${scope(account)}:$document"
        val queuedValue = pending.getString(queuedKey, null)
        val queuedAt = queuedValue?.let { JSONObject(it).let { value -> value.optLong("at_ms", value.optLong("at") * 1000) } } ?: 0
        // Ignore our own echo when we already have a local position.
        if (latest.optString("device_id") == deviceId && maxOf(localAtMillis, queuedAt) > 0) return null
        if (timestamp <= maxOf(localAtMillis, queuedAt)) return null
        val percentage = latest.optDouble("percentage", Double.NaN)
        if (!percentage.isFinite() || percentage !in 0.0..1.0) return null
        val locator = latest.optString("progress").takeUnless { it == "null" }.orEmpty()
        return RemoteProgress(locator, percentage, timestamp, latest.optString("device").ifBlank { "another device" })
    }

    fun flushProgress() = synchronized(progressLock) {
        val account = account() ?: return@synchronized
        val prefix = scope(account) + ":"
        for ((key, value) in pending.all) {
            if (!key.startsWith(prefix) || value !is String) continue
            val queued = JSONObject(value)
            val readAt = queued.getLong("at")
            val body = queued.getJSONObject("body").put("device", DEVICE_NAME).put("timestamp", readAt)
            val remote = request(account, "/api/v1/progress/${body.getString("document")}").getJSONArray("devices")
            val newest = (0 until remote.length()).map { remote.getJSONObject(it) }
                .filter { it.optString("device_id") != deviceId }.maxOfOrNull { it.optLong("timestamp") } ?: 0
            // An old offline position must not overwrite a newer reading session on another device.
            if (newest <= readAt) request(account, "/api/v1/progress", body)
            synchronized(journalLock) {
                if (pending.getString(key, null) == value) pending.edit().remove(key).apply()
            }
        }
    }

    // One account snapshot in memory; disk survives process restarts without growing the heap.
    fun memoryReadingStats(): JSONObject? = statsMemory?.takeIf { it.first == accountScope }?.second

    fun cachedReadingStats(): JSONObject? {
        val id = accountScope ?: return null
        memoryReadingStats()?.let { return it }
        return runCatching {
            val data = AtomicFile(File(cacheDir, "$id-stats.json")).openRead().use { JSONObject(it.reader().readText()) }
            data.getJSONObject("summary"); data.getJSONObject("activity"); data.getJSONArray("books")
            if (accountScope != id) return null
            statsMemory = id to data
            data
        }.getOrNull()
    }

    @Synchronized fun readingStats(): JSONObject {
        val account = account() ?: error("Log in to view your reading stats")
        val data = JSONObject().put("summary", request(account, "/api/v1/stats/summary"))
            .put("activity", request(account, "/api/v1/stats/activity?tz=$timezone"))
            .put("books", listItems(account, "/api/v1/progress?limit=500&include_history=1"))
            .put("overview", overview(account))
        val id = scope(account)
        if (accountScope == id) {
            statsMemory = id to data
            val file = AtomicFile(File(cacheDir, "$id-stats.json"))
            runCatching {
                val output = file.startWrite()
                try { output.write(data.toString().toByteArray()); file.finishWrite(output) }
                catch (e: Exception) { file.failWrite(output); throw e }
            }
        }
        return data
    }

    private val timezone: Int get() = -java.util.TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 60_000

    private fun overview(account: JSONObject): JSONObject? = try {
        request(account, "/api/v1/stats/overview?tz=$timezone&days=3650")
    } catch (e: SyncHttpException) {
        if (e.status == 404) null else throw e
    }

    @Synchronized fun readingTotals(): JSONObject {
        val account = account() ?: error("Log in to view your reading stats")
        overview(account)?.let { return it }
        val activity = activityStats()
        val books = activity.getJSONArray("books")
        return JSONObject().put("books_finished", (0 until books.length()).count { !books.getJSONObject(it).isNull("finished_at") })
            .put("pages_read", activity.getLong("pages_total"))
            .put("reading_days", (activity.optJSONArray("reading_days") ?: activity.getJSONArray("days")).length())
    }

    @Synchronized fun activityStats(): JSONObject {
        val account = account() ?: error("Log in to view your reading stats")
        return request(account, "/api/v1/stats/activity?tz=$timezone")
    }

    private fun localCoverFile(book: Book) = File(cacheDir, "local-" + hash(
        (book.filePath + ":" + book.lastModified + ":" + File(book.filePath).length()).toByteArray()))

    fun cachedCover(book: Book): String? = runCatching {
        localCoverFile(book).readText().takeIf { File(it).isFile }
    }.getOrNull()

    fun cachedMetadata(book: Book): Book {
        val author = book.author.ifBlank {
            runCatching { File(localCoverFile(book).path + ".author").readText() }.getOrDefault("")
        }
        return book.copy(author = author, coverPath = book.coverPath ?: cachedCover(book))
    }

    private fun cover(url: String): String? {
        val id = hash(url.toByteArray())
        val output = File(cacheDir, "$id.jpg")
        if (output.length() > 0) return output.absolutePath
        val parsed = URL(url)
        require(parsed.protocol == "https") { "Cover URL must use HTTPS" }
        // Cover hosts receive no sync credentials. Never follow redirects with authentication.
        val conn = coverConnection(parsed)
        val download = File.createTempFile("cover-", ".download", cacheDir)
        try {
            if (conn.responseCode == 404) return null
            check(conn.responseCode in 200..299) { "Cover download failed (${conn.responseCode})" }
            conn.inputStream.use { input ->
                download.outputStream().use { out ->
                    val buffer = ByteArray(8192)
                    var total = 0
                    while (true) {
                        val count = input.read(buffer); if (count < 0) break
                        total += count
                        check(total <= 8 * 1024 * 1024) { "Cover image is too large" }
                        out.write(buffer, 0, count)
                    }
                }
            }
            check(CoverImages.save({ download.inputStream() }, output)) { "Invalid cover image" }
            return output.absolutePath
        } finally { conn.disconnect(); download.delete() }
    }

    private class SyncHttpException(val status: Int) : java.io.IOException("Sync request failed ($status)")

    private fun request(account: JSONObject, path: String, body: JSONObject? = null, method: String = "PUT"): JSONObject {
        val conn = connection(URL(account.getString("server") + path))
        try {
            CustomHeaders.apply(conn, CustomHeaders.fromJson(account.optJSONArray("headers")))
            conn.setRequestProperty("x-auth-user", account.getString("username"))
            conn.setRequestProperty("x-auth-key", account.getString("key"))
            if (body != null) {
                conn.requestMethod = method
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                conn.outputStream.use { it.write(body.toString().toByteArray()) }
            }
            if (conn.responseCode == 403 && path == "/users/create") error("Sign-up is disabled or these account details are invalid. Try logging in.")
            if (conn.responseCode == 401) throw SecurityException("Sync sign-in expired or incorrect")
            if (conn.responseCode == 402) error("That username is already registered. Try Log in.")
            if (conn.responseCode !in 200..299) throw SyncHttpException(conn.responseCode)
            return JSONObject(conn.inputStream.use { it.readBytesBounded(2 * 1024 * 1024) }.toString(Charsets.UTF_8))
        } finally { conn.disconnect() }
    }

    private fun coverConnection(initial: URL): HttpURLConnection {
        var url = initial
        repeat(4) {
            require(url.protocol == "https" && url.userInfo == null) { "Unsafe cover redirect" }
            val connection = connection(url)
            account()?.takeIf { OpdsHttp.sameOrigin(it.getString("server"), url.toString()) }
                ?.let { CustomHeaders.apply(connection, CustomHeaders.fromJson(it.optJSONArray("headers"))) }
            val status = try { connection.responseCode } catch (e: Exception) { connection.disconnect(); throw e }
            if (status !in listOf(301, 302, 303, 307, 308)) return connection
            val next = connection.getHeaderField("Location")
            connection.disconnect()
            require(!next.isNullOrBlank()) { "Invalid cover redirect" }
            url = URL(url, next)
        }
        error("Too many cover redirects")
    }

    private fun connection(url: URL) = (url.openConnection() as HttpURLConnection).apply {
        connectTimeout = 8_000
        readTimeout = 12_000
        instanceFollowRedirects = false
        setRequestProperty("Accept", "application/json, image/*")
    }

    companion object {
        private const val DEVICE_NAME = "CrossPoint Android"
        @Volatile private var statsMemory: Pair<String, JSONObject>? = null
        private val progressLock = Any()
        private val journalLock = Any()
        private val readerSyncLock = Any()
        private val background = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private var flushJob: Job? = null
        private var flushAgain = false
        @Synchronized fun flushInBackground(context: Context) {
            flushAgain = true
            if (flushJob?.isActive == true) return
            val app = context.applicationContext
            flushJob = background.launch {
                do {
                    synchronized(Companion) { flushAgain = false }
                    runCatching { SyncRepository(app).flushProgress() }
                } while (synchronized(Companion) {
                    if (flushAgain) true else { flushJob = null; false }
                })
            }
        }
        /** Resolve a first-open book even if its reader activity closes before networking finishes. */
        fun queueBookInBackground(context: Context, book: Book, chapter: Int, offset: Int, percentage: Double,
            locator: String, atMillis: Long, expectedAccount: String, language: String, serviceIds: JSONObject) {
            val app = context.applicationContext
            background.launch {
                runCatching {
                    val repo = SyncRepository(app)
                    if (repo.accountScope != expectedAccount) return@runCatching
                    val document = repo.documentId(book)
                    if (repo.accountScope != expectedAccount) return@runCatching
                    repo.queueProgress(document, book.title, book.author, File(book.filePath).name, chapter, offset, percentage, locator, atMillis, language, serviceIds)
                    repo.flushProgress()
                }
            }
        }
        /** CrossPoint plugins store connector book IDs beside the EPUB. Forward only documented ID fields. */
        fun bookServiceIds(book: File): JSONObject {
            val file = File(book.path + ".meta.json")
            val ids = JSONObject()
            if (file.length() !in 1..2048L) return ids
            val data = runCatching { JSONObject(file.readText()) }.getOrNull() ?: return ids
            for (key in data.keys()) {
                val value = data.opt(key)
                if (serviceIdField.matches(key) && value is String && value.isNotBlank()) ids.put(key, value.take(512))
            }
            return ids
        }

        private val serviceIdField = Regex("[a-z0-9]+_id")
        const val DEFAULT_SERVER = "https://sync.crosspointreader.com"
        private fun hash(bytes: ByteArray, algorithm: String = "SHA-256") =
            MessageDigest.getInstance(algorithm).digest(bytes).joinToString("") { "%02x".format(it) }
        private fun normalize(value: String) = value.trim().lowercase(java.util.Locale.ROOT).replace(Regex("\\s+"), " ")
    }
}
