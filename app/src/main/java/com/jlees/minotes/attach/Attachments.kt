// Pictures and PDFs attached to notes: each a file in the app's attachments/ folder, named by a random id and its
// extension (Note.attachments lists them, with the name each had). A picture is made small as it's attached, once: at
// most 2048 pixels a side, a JPEG at quality 82 (a phone photo is 4000 or more and several MB; this is a few hundred
// KB, still sharp on any screen), so notes open quickly and backups and Drive stay small. Saving it again also leaves
// out what the photo carried about itself (where it was taken). A PDF is kept as it is, up to 50 MB. They go into backups and Markdown
// exports, and to Google Drive with the note when sync is on (sync/NotesSync).
package com.jlees.minotes.attach

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.util.LruCache
import androidx.core.content.FileProvider
import com.jlees.minotes.data.decodePicture
import com.jlees.minotes.notes.Attachment
import com.jlees.minotes.notes.Note
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

object Attachments {
    private const val MAX_SIDE = 2048
    private const val QUALITY = 82
    const val MAX_PDF = 50L shl 20

    fun dir(ctx: Context) = File(ctx.filesDir, "attachments").apply { mkdirs() }

    /** [a]'s file, or null when its name isn't one of ours (a name from a backup or Drive is never trusted as a path). */
    fun file(ctx: Context, a: Attachment): File? = if (isSafeName(a.file)) File(dir(ctx), a.file) else null

    /** Picked [uris] copied in as attachments; one that can't be read (or a PDF past [MAX_PDF]) is left out. */
    suspend fun add(ctx: Context, uris: List<Uri>): List<Attachment> = withContext(Dispatchers.IO) {
        uris.mapNotNull { uri -> runCatching { addOne(ctx, uri) }.onFailure { android.util.Log.w("Attachments", "couldn't add $uri", it) }.getOrNull() }
    }

    private fun addOne(ctx: Context, uri: Uri): Attachment {
        val name = displayName(ctx, uri)
        val id = newId()
        val pdf = ctx.contentResolver.getType(uri) == "application/pdf" || name.endsWith(".pdf", ignoreCase = true)
        if (pdf) {
            val f = File(dir(ctx), "$id.pdf")
            try {
                ctx.contentResolver.openInputStream(uri)!!.use { input -> f.outputStream().use { out -> with(com.jlees.minotes.data.DataTransfer) { input.copyCapped(out, MAX_PDF) } } }
            } catch (e: Exception) { f.delete(); throw e }
            return Attachment(f.name, name.ifBlank { "Document.pdf" })
        }
        val picture = decodePicture(ctx, uri, MAX_SIDE)
        val f = File(dir(ctx), "$id.jpg")
        try { f.outputStream().use { picture.compress(Bitmap.CompressFormat.JPEG, QUALITY, it) } } finally { picture.recycle() }
        return Attachment(f.name, name.ifBlank { "Picture.jpg" })
    }

    /**
     * Removes files nothing uses any more (a note deleted for good, an attachment taken out and not put back): neither
     * a note nor one of the versions kept in Version History ([kept], asked only when some file no note has is found,
     * so most launches read no history at all).
     */
    fun clean(ctx: Context, notes: List<Note>, kept: () -> Set<String> = { emptySet() }) {
        val used = notes.flatMap { n -> n.attachments.map { it.file } }.toSet()
        val loose = dir(ctx).listFiles()?.filter { it.name !in used }.orEmpty()
        if (loose.isEmpty()) return
        val inHistory = kept()
        loose.filter { it.name !in inHistory }.forEach { it.delete() }
        thumbs.evictAll()
    }

    /** Opens [a] in another app (a gallery, a PDF reader), or says there's none. */
    fun openElsewhere(ctx: Context, a: Attachment): Boolean {
        val f = file(ctx, a)?.takeIf { it.exists() } ?: return false
        val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
        val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, if (a.isPdf) "application/pdf" else "image/jpeg").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        return runCatching { ctx.startActivity(Intent.createChooser(view, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
    }

    // ---- thumbnails: a picture read small, or a PDF's first page; kept in memory while the app runs

    // pictures read once are kept (a sixth of the app's memory, at most 64 MB): reopening a note, undo and redo show
    // them at once instead of reading them again
    private val thumbs = object : LruCache<String, Bitmap>(minOf(64L shl 20, Runtime.getRuntime().maxMemory() / 6).toInt()) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    /** [a] about [px] pixels wide, or null when its file isn't here (yet: sync brings it) or can't be read. Off the main thread. */
    fun thumbnail(ctx: Context, a: Attachment, px: Int): Bitmap? {
        val key = "${a.file}@$px"
        thumbs.get(key)?.let { return it }
        val f = file(ctx, a)?.takeIf { it.exists() } ?: return null
        val b = runCatching { if (a.isPdf) pdfPage(f, 0, px) else sampled(f, px) }.getOrNull() ?: return null
        thumbs.put(key, b)
        return b
    }

    private fun sampled(f: File, px: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, bounds)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= px) sample *= 2
        return BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    /** How many pages PDF [f] has (0 when it can't be read: damaged, or locked with a password). */
    fun pageCount(f: File): Int = runCatching { renderer(f).use { it.second.pageCount } }.getOrDefault(0)

    /** Page [index] of PDF [f], [px] pixels wide, on white (as paper). */
    fun pdfPage(f: File, index: Int, px: Int): Bitmap? = renderer(f).use { (_, r) ->
        if (index !in 0 until r.pageCount) return null
        r.openPage(index).use { page ->
            val w = px.coerceAtLeast(1); val h = (page.height * w.toFloat() / page.width).toInt().coerceAtLeast(1)
            Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also {
                it.eraseColor(Color.WHITE)
                page.render(it, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            }
        }
    }

    private fun renderer(f: File): Pair<ParcelFileDescriptor, PdfRenderer> {
        val fd = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
        return try { fd to PdfRenderer(fd) } catch (e: Exception) { fd.close(); throw e }
    }
    private inline fun <T> Pair<ParcelFileDescriptor, PdfRenderer>.use(block: (Pair<ParcelFileDescriptor, PdfRenderer>) -> T): T =
        try { block(this) } finally { second.close(); first.close() }

    // ---- names

    private fun newId() = UUID.randomUUID().toString().replace("-", "").take(20)

    private fun displayName(ctx: Context, uri: Uri): String = runCatching {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    }.getOrNull().orEmpty().let(::cleanName)
}

/** A file name of ours: letters, digits, - or _, then a picture's or a PDF's extension. Never a path. */
fun isSafeName(file: String) = Regex("[A-Za-z0-9_-]{1,64}\\.(jpg|jpeg|png|webp|gif|pdf)", RegexOption.IGNORE_CASE).matches(file)

/** An attachment's name as it can be written in Markdown's [name](…): no brackets or line breaks, at most 120 characters. */
fun cleanName(name: String) = name.replace(Regex("[\\[\\]\\r\\n]"), " ").replace(Regex(" {2,}"), " ").trim().take(120)
