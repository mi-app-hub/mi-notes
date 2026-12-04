// The few Google Drive calls sync needs, straight over HTTPS (Drive's REST API v3): no Drive library, whose size would
// be most of the app's. Blocking: call it off the main thread. Everything lives in Drive's app data folder ("drive.appdata"):
// a hidden folder in the person's Drive that only apps of mi.'s Google Cloud project (this app, its web app, later the
// other mi. apps) can see. It isn't shown in Drive or its search, and nothing else can open or change it; the rest of the
// person's Drive is never touched.
package com.jlees.minotes.sync

import com.jlees.minotes.notes.NoteColor
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

const val FOLDER_MIME = "application/vnd.google-apps.folder"
/** appProperties every mi. file carries: which app it belongs to, and (for mi. Notes) what it is. */
object Props {
    const val APP = "miApp"        // "notes" (each mi. app its own name)
    const val ROLE = "miRole"      // "family" on mi/, "root" on mi/<app>/ (both in the hidden folder)
    const val NOTE = "miNote"      // a note file: the note's id
    const val FOLDER = "miFolder"  // a folder: the folder's id
    const val PINNED = "miPinned"  // "true" / "false"
    const val COLOR = "miColor"    // a NoteColor's saved name ("blue")
    const val CREATED = "miCreated" // ms
    const val REMIND = "miRemind"  // a reminder: "<ms>|<repeat>" ("1767600000000|weekly"), "" for none
    const val ATTACHMENT = "miAttachment" // an attachment's file: its name in attachments/ ("3f2a….jpg")
    const val NOTES = "notes"
}

/** The hidden folder every mi. file lives in (Drive's app data folder). */
const val HIDDEN = "appDataFolder"

/**
 * A Drive call that failed: [code] is the HTTP status (401 when the sign-in needs renewing), 0 without a connection.
 * [busy]: Google asked to slow down (too many requests); the next sync tries again.
 */
class DriveException(val code: Int, message: String) : IOException(message) {
    val busy get() = code == 429 || (code == 403 && message?.contains("ateLimitExceeded") == true)
}

private val driveJson = Json { ignoreUnknownKeys = true }
private const val FIELDS = "id,name,parents,md5Checksum,trashed,mimeType,appProperties"

/** The Drive calls sync makes: [Drive] over HTTPS, or a stand-in in the tests (NotesSyncTest). */
interface DriveApi {
    /** Every file and folder matching Drive query [q], trashed ones too unless [q] says otherwise. */
    fun list(q: String): List<JsonObject>
    /** A new folder or file in [parent]: [content] (UTF-8 text) for a file, null for a folder. */
    fun create(name: String, parent: String, props: Map<String, String>, content: String? = null): JsonObject
    /** Changes a file or folder: any of its name, appProperties, trashed, folder ([from] → [to]) and text. */
    fun update(id: String, name: String? = null, props: Map<String, String>? = null, trashed: Boolean? = null, from: String? = null, to: String? = null, content: String? = null): JsonObject
    /** Where Drive's changes feed starts now: what changes after this, [changes] lists. */
    fun startPageToken(): String
    /**
     * What changed in the hidden folder since [token]: each changed file (null when it's gone for good), and the token to
     * carry on from next time. A token Drive no longer knows fails with 404 or 410: then list everything again.
     */
    fun changes(token: String): Pair<List<Pair<String, JsonObject?>>, String>
    /** A file's text. */
    fun download(id: String): String
    /** A new file in [parent] holding [file]'s bytes ([mime]), streamed (a PDF can be tens of MB). */
    fun upload(name: String, parent: String, props: Map<String, String>, file: java.io.File, mime: String): JsonObject
    /** A file's bytes, streamed into [to]. */
    fun downloadTo(id: String, to: java.io.File)
    /** The account's storage: what it can hold and what it uses (bytes; limit null when unlimited), and what mi.'s hidden folder takes. */
    fun storage(): Storage
}

/** Google Drive's space: [limit] (null: unlimited), [used] in all, [ours] by mi.'s hidden folder. */
data class Storage(val limit: Long?, val used: Long, val ours: Long)

class Drive(private val token: () -> String) : DriveApi {
    private val api = "https://www.googleapis.com/drive/v3"
    private val upload = "https://www.googleapis.com/upload/drive/v3"

    override fun list(q: String): List<JsonObject> {
        val out = ArrayList<JsonObject>()
        var page: String? = null
        do {
            val url = "$api/files?spaces=$HIDDEN&pageSize=1000&fields=" + enc("nextPageToken,files($FIELDS)") + "&q=" + enc(q) + (page?.let { "&pageToken=" + enc(it) } ?: "")
            val o = call("GET", url).jsonObject
            o["files"]?.jsonArray?.forEach { out += it.jsonObject }
            page = (o["nextPageToken"] as? JsonPrimitive)?.content
        } while (page != null)
        return out
    }

    override fun create(name: String, parent: String, props: Map<String, String>, content: String?): JsonObject {
        val meta = buildJsonObject {
            put("name", name)
            put("parents", JsonArray(listOf(JsonPrimitive(parent))))
            put("appProperties", JsonObject(props.mapValues { JsonPrimitive(it.value) }))
            put("mimeType", if (content == null) FOLDER_MIME else "text/markdown")
        }
        return if (content == null) call("POST", "$api/files?fields=$FIELDS", "application/json", meta.toString().toByteArray()).jsonObject
        else multipart("POST", "$upload/files?uploadType=multipart&fields=$FIELDS", meta, content)
    }

    override fun update(id: String, name: String?, props: Map<String, String>?, trashed: Boolean?, from: String?, to: String?, content: String?): JsonObject {
        val meta = buildJsonObject {
            if (name != null) put("name", name)
            if (props != null) put("appProperties", JsonObject(props.mapValues { JsonPrimitive(it.value) }))
            if (trashed != null) put("trashed", trashed)
        }
        val move = if (to != null && to != from) "&addParents=" + enc(to) + (from?.let { "&removeParents=" + enc(it) } ?: "") else ""
        return if (content == null) call("PATCH", "$api/files/$id?fields=$FIELDS$move", "application/json", meta.toString().toByteArray()).jsonObject
        else multipart("PATCH", "$upload/files/$id?uploadType=multipart&fields=$FIELDS$move", meta, content)
    }

    override fun startPageToken(): String = (call("GET", "$api/changes/startPageToken?fields=startPageToken").jsonObject["startPageToken"] as JsonPrimitive).content

    override fun changes(token: String): Pair<List<Pair<String, JsonObject?>>, String> {
        val out = ArrayList<Pair<String, JsonObject?>>()
        var page = token
        while (true) {
            val o = call("GET", "$api/changes?spaces=$HIDDEN&includeRemoved=true&pageSize=1000&pageToken=" + enc(page) +
                "&fields=" + enc("nextPageToken,newStartPageToken,changes(fileId,removed,file($FIELDS))")).jsonObject
            o["changes"]?.jsonArray?.forEach { c ->
                val ch = c.jsonObject
                val id = (ch["fileId"] as? JsonPrimitive)?.content ?: return@forEach
                out += id to (if ((ch["removed"] as? JsonPrimitive)?.content == "true") null else ch["file"] as? JsonObject)
            }
            (o["newStartPageToken"] as? JsonPrimitive)?.content?.let { return out to it }
            page = (o["nextPageToken"] as? JsonPrimitive)?.content ?: return out to page
        }
    }

    override fun upload(name: String, parent: String, props: Map<String, String>, file: java.io.File, mime: String): JsonObject {
        val meta = buildJsonObject {
            put("name", name)
            put("parents", JsonArray(listOf(JsonPrimitive(parent))))
            put("appProperties", JsonObject(props.mapValues { JsonPrimitive(it.value) }))
            put("mimeType", mime)
        }
        val b = "mi-notes-" + System.nanoTime()
        val head = "--$b\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n$meta\r\n--$b\r\nContent-Type: $mime\r\n\r\n".toByteArray()
        val tail = "\r\n--$b--".toByteArray()
        return driveJson.parseToJsonElement(String(stream("$upload/files?uploadType=multipart&fields=$FIELDS", "multipart/related; boundary=$b",
            head.size + file.length() + tail.size) { out -> out.write(head); file.inputStream().use { it.copyTo(out) }; out.write(tail) }, Charsets.UTF_8)).jsonObject
    }

    override fun downloadTo(id: String, to: java.io.File) {
        val c = open("GET", "$api/files/$id?alt=media")
        try {
            val code = try { c.responseCode } catch (e: IOException) { throw DriveException(0, e.message ?: "no connection") }
            if (code !in 200..299) throw DriveException(code, c.errorStream?.use { String(it.readBytes()) }?.take(300) ?: "HTTP $code")
            c.inputStream.use { input -> to.outputStream().use { input.copyTo(it) } }
        } finally { c.disconnect() }
    }

    override fun storage(): Storage {
        val q = call("GET", "$api/about?fields=storageQuota").jsonObject["storageQuota"]?.jsonObject
        fun n(k: String) = (q?.get(k) as? JsonPrimitive)?.content?.toLongOrNull()
        var ours = 0L; var page: String? = null
        do {
            val o = call("GET", "$api/files?spaces=$HIDDEN&pageSize=1000&fields=" + enc("nextPageToken,files(quotaBytesUsed)") + (page?.let { "&pageToken=" + enc(it) } ?: "")).jsonObject
            o["files"]?.jsonArray?.forEach { ours += (it.jsonObject["quotaBytesUsed"] as? JsonPrimitive)?.content?.toLongOrNull() ?: 0 }
            page = (o["nextPageToken"] as? JsonPrimitive)?.content
        } while (page != null)
        return Storage(n("limit"), n("usage") ?: 0, ours)
    }

    /** A POST of [length] bytes that [write] streams out (HttpURLConnection then needn't hold them all). */
    private fun stream(url: String, type: String, length: Long, write: (java.io.OutputStream) -> Unit): ByteArray {
        val c = open("POST", url)
        try {
            c.doOutput = true; c.setRequestProperty("Content-Type", type); c.setFixedLengthStreamingMode(length)
            try { c.outputStream.use(write) } catch (e: IOException) { throw DriveException(0, e.message ?: "no connection") }
            val code = try { c.responseCode } catch (e: IOException) { throw DriveException(0, e.message ?: "no connection") }
            if (code !in 200..299) throw DriveException(code, c.errorStream?.use { String(it.readBytes()) }?.take(300) ?: "HTTP $code")
            return c.inputStream.use { it.readBytes() }
        } finally { c.disconnect() }
    }

    private fun open(method: String, url: String): HttpURLConnection {
        val c = try { URL(url).openConnection() as HttpURLConnection } catch (e: IOException) { throw DriveException(0, e.message ?: "no connection") }
        c.connectTimeout = 15_000; c.readTimeout = 60_000
        c.requestMethod = method
        c.setRequestProperty("Authorization", "Bearer " + token())
        return c
    }

    override fun download(id: String): String = String(raw("GET", "$api/files/$id?alt=media"), Charsets.UTF_8)

    private fun multipart(method: String, url: String, meta: JsonObject, content: String): JsonObject {
        val b = "mi-notes-" + System.nanoTime()
        val body = ("--$b\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n$meta\r\n" +
            "--$b\r\nContent-Type: text/markdown; charset=UTF-8\r\n\r\n$content\r\n--$b--").toByteArray()
        return call(method, url, "multipart/related; boundary=$b", body).jsonObject
    }

    private fun call(method: String, url: String, type: String? = null, body: ByteArray? = null): JsonElement =
        driveJson.parseToJsonElement(String(raw(method, url, type, body), Charsets.UTF_8))

    private fun raw(method: String, url: String, type: String? = null, body: ByteArray? = null): ByteArray {
        val c = try { URL(url).openConnection() as HttpURLConnection } catch (e: IOException) { throw DriveException(0, e.message ?: "no connection") }
        try {
            c.connectTimeout = 15_000; c.readTimeout = 30_000
            // HttpURLConnection has no PATCH: Google's APIs take it as a POST that says so
            if (method == "PATCH") { c.requestMethod = "POST"; c.setRequestProperty("X-HTTP-Method-Override", "PATCH") } else c.requestMethod = method
            c.setRequestProperty("Authorization", "Bearer " + token())
            if (body != null) { c.doOutput = true; c.setRequestProperty("Content-Type", type); c.outputStream.use { it.write(body) } }
            val code = try { c.responseCode } catch (e: IOException) { throw DriveException(0, e.message ?: "no connection") }
            if (code !in 200..299) throw DriveException(code, c.errorStream?.use { String(it.readBytes()) }?.take(300) ?: "HTTP $code")
            return c.inputStream.use { it.readBytes() }
        } finally { c.disconnect() }
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
}

/** A reminder as appProperties hold it ("<ms>|<repeat>"), and back; "" (or anything else) is none. */
fun reminderProp(r: com.jlees.minotes.notes.Reminder?) = r?.let { "${it.at}|${it.repeat.name.lowercase()}" } ?: ""
fun reminderOf(v: String?): com.jlees.minotes.notes.Reminder? {
    val (at, repeat) = v?.split('|')?.takeIf { it.size == 2 } ?: return null
    return com.jlees.minotes.notes.Reminder(at.toLongOrNull() ?: return null,
        com.jlees.minotes.notes.Repeat.entries.firstOrNull { it.name.equals(repeat, true) } ?: com.jlees.minotes.notes.Repeat.NONE)
}

/** A Drive query for files with appProperty [key] = [value]. */
fun hasProp(key: String, value: String) = "appProperties has { key='$key' and value='${value.replace("'", "\\'")}' }"

/** Whether a listed or changed file is one of mi. Notes' (its appProperties say so). */
fun isNotes(o: JsonObject): Boolean = ((o["appProperties"] as? JsonObject)?.get(Props.APP) as? JsonPrimitive)?.content == Props.NOTES

/** One listed file as sync sees it. */
fun remoteOf(o: JsonObject): RemoteFile {
    val p = (o["appProperties"] as? JsonObject).orEmpty().mapValues { (it.value as? JsonPrimitive)?.content.orEmpty() }
    return RemoteFile(
        id = o["id"]!!.jsonPrimitive.content,
        name = (o["name"] as? JsonPrimitive)?.content.orEmpty(),
        parent = (o["parents"] as? JsonArray)?.firstOrNull()?.jsonPrimitive?.content,
        md5 = (o["md5Checksum"] as? JsonPrimitive)?.content.orEmpty(),
        trashed = (o["trashed"] as? JsonPrimitive)?.content == "true",
        isFolder = (o["mimeType"] as? JsonPrimitive)?.content == FOLDER_MIME,
        noteId = p[Props.NOTE]?.ifBlank { null },
        folderId = p[Props.FOLDER]?.ifBlank { null },
        pinned = p[Props.PINNED] == "true",
        color = NoteColor.entries.firstOrNull { it.name.equals(p[Props.COLOR], ignoreCase = true) } ?: NoteColor.NONE,
        created = p[Props.CREATED]?.toLongOrNull() ?: 0,
        reminder = reminderOf(p[Props.REMIND]),
        attachment = p[Props.ATTACHMENT]?.ifBlank { null },
        role = p[Props.ROLE]?.ifBlank { null },
    )
}
