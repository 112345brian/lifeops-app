package com.lifeops.desktop

import java.io.File
import java.io.IOException
import java.nio.file.InvalidPathException
import java.nio.file.Path
import java.nio.file.Paths

/*
 * What an unattended run may be shown. Task ids and sheet paths are synced, so
 * anyone with the sync key can write them.
 */

private val SHEET_TYPES = setOf("pdf", "txt", "md", "tex", "png", "jpg", "jpeg")
private const val MAX_SHEET_BYTES = 20L * 1024 * 1024

/**
 * [text] as a normalised path on a drive, or null. Slashes are unified before
 * looking, so that `\/host/share` is seen as the network path Windows would make
 * of it. A second colon (a stream) is refused.
 */
private fun drivePath(text: String): Path? {
    val path = text.trim().replace('/', '\\')
    if (!path.matches(Regex("[A-Za-z]:\\\\[^:]*"))) return null
    return try {
        Paths.get(path).normalize()
    } catch (e: InvalidPathException) {
        null
    }
}

/**
 * [sheet] as a worksheet an unattended run may be shown: a file of a kind Claude
 * reads, inside one of the user's [folders]. Null otherwise, and nothing outside
 * those folders is touched: looking at a network path already talks to its host.
 */
fun localSheet(sheet: String?, folders: List<String>): File? {
    val path = drivePath(sheet ?: return null) ?: return null
    val roots = folders.mapNotNull(::drivePath).filter { path.startsWith(it) }
    if (roots.isEmpty()) return null
    val file = path.toFile()
    if (file.extension.lowercase() !in SHEET_TYPES || !file.isFile || file.length() !in 1..MAX_SHEET_BYTES) return null
    // A link inside a folder may lead out of it.
    return file.takeIf {
        try {
            val real = path.toRealPath()
            roots.any { root -> real.startsWith(root.toRealPath()) }
        } catch (e: IOException) {
            false
        }
    }
}

/**
 * Whether a synced task id may go into the message: no `@`, which would attach a
 * file, and no line breaks or hidden characters. LifeOps' own ids all pass.
 */
fun safeId(id: String): Boolean = id.matches(Regex("[\\p{L}\\p{M}\\p{Nd} _:.,/#()+=|'-]{1,200}"))
