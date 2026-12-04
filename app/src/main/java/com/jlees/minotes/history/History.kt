// Version History: a note's earlier versions, kept on the phone. One is kept each time a note's text changes and it's
// closed (as it was before that edit), when sync brings in the web's text in its place, and before a version is
// restored. Up to 30 a note, newest first, in history/<note id>.json, read only when the note's history is opened. A
// note deleted for good takes its history with it.
package com.jlees.minotes.history

import android.content.Context
import com.jlees.minotes.data.json
import com.jlees.minotes.data.writeSynced
import com.jlees.minotes.notes.Note
import com.jlees.minotes.notes.RichText
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import java.io.File

/** One earlier version of a note: its title and text as they were at [at]. */
@Serializable
data class Version(val at: Long, val title: String = "", val body: RichText = RichText())

/** [versions] (newest first) with [v] added, unless it's the same as the newest; at most [max]. */
fun withVersion(versions: List<Version>, v: Version, max: Int = 30): List<Version> {
    val newest = versions.firstOrNull()
    if (newest != null && newest.title == v.title && newest.body == v.body) return versions
    return (listOf(v) + versions).take(max)
}

object History {
    private fun dir(ctx: Context) = File(ctx.filesDir, "history").apply { mkdirs() }
    private fun file(ctx: Context, id: String) = File(dir(ctx), id.filter { it.isLetterOrDigit() || it == '-' } + ".json")
    private val serializer = ListSerializer(Version.serializer())

    /** Note [id]'s versions, newest first (none when it has no history yet). Off the main thread. */
    fun read(ctx: Context, id: String): List<Version> =
        runCatching { file(ctx, id).takeIf { it.exists() }?.readText()?.let { json.decodeFromString(serializer, it) } }.getOrNull().orEmpty()

    /** Keeps [n] as it is now as one of its versions. Off the main thread. */
    @Synchronized
    fun keep(ctx: Context, n: Note) {
        if (n.title.isBlank() && n.body.text.isBlank()) return
        val list = withVersion(read(ctx, n.id), Version(n.edited.takeIf { it > 0 } ?: System.currentTimeMillis(), n.title, n.body))
        val f = file(ctx, n.id)
        val tmp = File(f.path + ".tmp")
        tmp.writeSynced { it.write(json.encodeToString(serializer, list).toByteArray()) }
        tmp.renameTo(f)
    }

    /** The attachments the kept versions have (their files stay, so restoring a version brings its pictures back). */
    fun attachmentFiles(ctx: Context): Set<String> = dir(ctx).listFiles().orEmpty().filter { it.name.endsWith(".json") }
        .flatMap { f -> runCatching { json.decodeFromString(serializer, f.readText()) }.getOrDefault(emptyList()) }
        .flatMap { v -> v.body.attachments.map { it.file } }.toSet()

    /** Lets go of the history of notes that aren't here any more (deleted for good). */
    fun clean(ctx: Context, notes: List<Note>) {
        val ids = notes.map { file(ctx, it.id).name }.toSet()
        dir(ctx).listFiles()?.filter { it.name !in ids }?.forEach { it.delete() }
    }
}
