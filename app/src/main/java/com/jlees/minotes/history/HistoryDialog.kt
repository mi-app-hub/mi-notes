// Version History (the note menu): a note's earlier versions, newest first; one opens to read, and can be put back.
package com.jlees.minotes.history

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.jlees.minotes.NotesViewModel
import com.jlees.minotes.notes.markedLines
import com.jlees.minotes.ui.ChoiceRow
import com.jlees.minotes.ui.common.DialogAction
import com.jlees.minotes.ui.common.DialogCard
import com.jlees.minotes.ui.common.LocalUi
import com.jlees.minotes.ui.common.Txt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

@Composable
fun HistoryDialog(vm: NotesViewModel, id: String, close: () -> Unit) {
    val ui = LocalUi.current
    val ctx = LocalContext.current
    val versions by produceState<List<Version>?>(null, id) { value = withContext(Dispatchers.IO) { History.read(ctx, id) } }
    var shown by remember { mutableStateOf<Version?>(null) }
    val f = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }
    val v = shown
    androidx.activity.compose.BackHandler(v != null) { shown = null } // Back from a version goes back to the list, as its Back does
    if (v != null) DialogCard(f.format(Date(v.at)), actions = {
        DialogAction("Back") { shown = null }
        DialogAction("Restore") { close(); vm.restoreVersion(id, v) }
    }) {
        if (v.title.isNotBlank()) Txt(v.title, 18f, ui.cs.onSurface, ui.bold, Modifier.padding(bottom = 8.dp))
        Txt(markedLines(v.body).joinToString("\n").ifBlank { "(no text)" }, 14f, ui.cs.onSurfaceVariant, ui.regular, lineHeight = 20f)
    }
    else DialogCard("Version History", actions = { DialogAction("Done") { close() } }) {
        val list = versions
        when {
            list == null -> {}
            list.isEmpty() -> Txt("No earlier versions yet. One is kept each time you change this note and close it", 14f, ui.cs.onSurfaceVariant, ui.regular, lineHeight = 20f)
            else -> list.forEach { ver ->
                val first = markedLines(ver.body).firstOrNull { it.isNotBlank() }
                ChoiceRow("history", f.format(Date(ver.at)) + (ver.title.ifBlank { first.orEmpty() }.takeIf { it.isNotBlank() }?.let { " · $it" } ?: "")) { shown = ver }
            }
        }
    }
}
