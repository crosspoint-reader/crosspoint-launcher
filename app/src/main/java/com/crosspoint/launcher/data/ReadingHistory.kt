package com.crosspoint.launcher.data

import com.crosspoint.launcher.model.Book

/** Include saved progress from older installs, ignoring a first page opened and immediately closed. */
internal fun recentlyRead(books: List<Book>, history: Map<String, *>): List<Book> =
    books.mapNotNull { book ->
        val key = book.filePath
        val progressed = (history["$key.chapter"] as? Int ?: 0) > 0 ||
            (history["$key.offset"] as? Int ?: 0) > 0 || history["$key.finished"] == true
        val progressAt = if (progressed) history["$key.at"] as? Long else null
        val lastRead = maxOf(progressAt ?: 0L, history["$key.readAt"] as? Long ?: 0L)
        if (lastRead > 0) book to lastRead else null
    }.sortedByDescending { it.second }.map { it.first }
