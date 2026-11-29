// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.data.annotation

import com.google.gson.JsonObject

/**
 * The username of the other person of a shared Project who wrote a record, or "" for one of this
 * Library's own. The server copies a shared Project's comments (logical comments, and document
 * feedback of kind `other`) into the other person's Library and sets `shared_author: {"username": …}`
 * on the copy only (thoughts-server protocol/project-links.md §15.4, §15.5). The field is the
 * server's: the phone shows it and writes it back untouched.
 */
internal fun sharedAuthorUsername(record: JsonObject?): String =
    record?.get("shared_author")?.takeIf { it.isJsonObject }?.asJsonObject
        ?.get("username")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString?.trim().orEmpty()

/**
 * Who wrote a comment, as the apps show it: the other person's username for a copy from a shared
 * Project, else the free-text `author` the writing device filled in (the desktop's commentAuthor).
 */
internal fun commentDisplayAuthor(record: JsonObject): String =
    sharedAuthorUsername(record).ifEmpty {
        record.get("author")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
    }
