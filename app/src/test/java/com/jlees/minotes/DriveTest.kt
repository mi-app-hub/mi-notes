package com.jlees.minotes

import com.jlees.minotes.notes.NoteColor
import com.jlees.minotes.sync.RemoteFile
import com.jlees.minotes.sync.hasProp
import com.jlees.minotes.sync.isNotes
import com.jlees.minotes.sync.remoteOf
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Test

/** Google Drive's file listings as sync reads them, and the queries it asks with. */
class DriveTest {
    @Test fun aListedNoteFileCarriesItsNotesDetails() {
        val o = Json.parseToJsonElement("""{"id":"f1","name":"Groceries.md","parents":["p1"],"md5Checksum":"abc","trashed":false,
            "mimeType":"text/markdown","appProperties":{"miApp":"notes","miNote":"n1","miPinned":"true","miColor":"blue","miCreated":"42"}}""").jsonObject
        assertEquals(RemoteFile("f1", "Groceries.md", "p1", "abc", false, false, "n1", null, true, NoteColor.BLUE, 42), remoteOf(o))
    }

    @Test fun aFolderAndAFileWithoutDetailsReadSafely() {
        val folder = remoteOf(Json.parseToJsonElement("""{"id":"d1","name":"Work","mimeType":"application/vnd.google-apps.folder","trashed":true,"appProperties":{"miFolder":"w"}}""").jsonObject)
        assertEquals(RemoteFile("d1", "Work", null, "", true, true, null, "w"), folder)
        assertEquals(RemoteFile("x", "", null), remoteOf(Json.parseToJsonElement("""{"id":"x","appProperties":{"miColor":"plaid"}}""").jsonObject))
    }

    @Test fun onlyMiNotesFilesCountInTheChangesFeed() {
        assertEquals(true, isNotes(Json.parseToJsonElement("""{"id":"a","appProperties":{"miApp":"notes"}}""").jsonObject))
        assertEquals(false, isNotes(Json.parseToJsonElement("""{"id":"b","appProperties":{"miRole":"family"}}""").jsonObject))
        assertEquals(false, isNotes(Json.parseToJsonElement("""{"id":"c"}""").jsonObject))
    }

    @Test fun queriesMatchOnAppProperties() {
        assertEquals("appProperties has { key='miApp' and value='notes' }", hasProp("miApp", "notes"))
        assertEquals("appProperties has { key='miNote' and value='it\\'s' }", hasProp("miNote", "it's"))
    }
}
