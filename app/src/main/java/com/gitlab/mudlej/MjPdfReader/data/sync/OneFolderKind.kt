package com.gitlab.mudlej.MjPdfReader.data.sync

import com.gitlab.mudlej.MjPdfReader.data.source.DefaultFolder
import com.gitlab.mudlej.MjPdfReader.data.source.SourceOwner
import com.google.gson.JsonObject

/**
 * Project manifests of schema version 6 (docs/one-folder-kind.md of the server): every source
 * folder is a `docs-*` folder, the first one listed gets new notes and imported PDFs, and the
 * manifest lies in none of them. Version 5 names a default folder, which gets them and holds the
 * manifest. A Project keeps the version it has: only the server's migration changes it.
 */
internal const val ONE_FOLDER_KIND = 6

internal fun hasOneFolderKind(project: JsonObject): Boolean =
    project.getAsJsonObject("project_configuration")?.get("schema_version")?.asInt == ONE_FOLDER_KIND

/** `.thoughts/projects/<sha256(project id)>`: holds a version 6 manifest, and a version 5 Project's default folder. */
internal fun projectDirectory(projectId: String): String = ".thoughts/projects/" + DefaultFolder.projectKey(projectId)

/**
 * The `source_folders` entry an imported PDF called [filename] goes to: the folder it is in
 * already, else the folder for new documents. Null for a version 6 Project without folders: the
 * server creates and names its folder with the first document.
 */
internal fun importFolder(configuration: JsonObject, filename: String): JsonObject? {
    val known = configuration.getAsJsonArray("documents").map { it.asJsonObject }.firstOrNull {
        it.get("format")?.asString == "pdf" && it.getAsJsonObject("source")?.get("path")?.asString == filename
    }?.getAsJsonObject("source")?.get("folder_id")
    val folders = configuration.getAsJsonArray("source_folders").map { it.asJsonObject }
    return folders.firstOrNull { it.get("folder_id") == (known ?: configuration.get("default_folder_id")) }
        ?: folders.firstOrNull()
}

/** Refuses a version 6 manifest the server would refuse for its folders or its imported PDFs. */
internal fun requireOneFolderKind(configuration: JsonObject) {
    val folders = configuration.getAsJsonArray("source_folders").map { it.asJsonObject }
    val ids = folders.map { it.get("folder_id").asString }
    val paths = folders.map { it.get("path").asString }
    val sources = configuration.getAsJsonArray("documents").map { it.asJsonObject }
    val pdfs = sources.filter { it.get("format").asString == "pdf" }.map { it.getAsJsonObject("source").get("path").asString }
    require(!configuration.has("default_folder_id") &&
        paths.all { SourceOwner.isOwner(it) && !SourceOwner.isDefaultFolder(it) } &&
        ids.distinct().size == ids.size && paths.distinctBy(String::lowercase).size == paths.size &&
        sources.all { it.getAsJsonObject("source").get("folder_id").asString in ids } &&
        pdfs.none { '/' in it } && pdfs.distinctBy(String::lowercase).size == pdfs.size
    ) { "Invalid Project configuration; Sync the current manifest." }
}
