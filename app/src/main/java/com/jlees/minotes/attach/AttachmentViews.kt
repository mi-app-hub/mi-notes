// Attachments on screen: picking pictures and PDFs (they go into the note's text, editor/NoteEditText), the first one on its card,
// and the viewer they open in (a picture to pinch and zoom, a PDF's pages to scroll).
package com.jlees.minotes.attach

import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitEachGesture
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.jlees.minotes.NotesViewModel
import com.jlees.minotes.notes.Attachment
import com.jlees.minotes.notes.Note
import com.jlees.minotes.ui.common.LocalUi
import com.jlees.minotes.ui.common.Sym
import com.jlees.minotes.ui.common.Txt
import com.jlees.minotes.ui.common.pillField
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Opens the photo picker ([pictures], several at once) or Files for PDFs ([pdfs]); what's picked goes to [onPicked]. */
class Attacher(val pictures: () -> Unit, val pdfs: () -> Unit)

@Composable
fun rememberAttacher(onPicked: (List<Uri>) -> Unit): Attacher {
    val pickPictures = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(20)) { if (it.isNotEmpty()) onPicked(it) }
    val pickPdfs = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { if (it.isNotEmpty()) onPicked(it) }
    return remember {
        Attacher(
            pictures = { runCatching { pickPictures.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) } },
            pdfs = { runCatching { pickPdfs.launch(arrayOf("application/pdf")) } },
        )
    }
}

/** [a] about [px] pixels wide, read off the main thread; null until then, or when its file isn't here. [version]: sync brought files. */
@Composable
fun rememberThumb(a: Attachment, px: Int, version: Int): ImageBitmap? {
    val ctx = LocalContext.current
    val v by produceState<ImageBitmap?>(null, a.file, px, version) { value = withContext(Dispatchers.IO) { Attachments.thumbnail(ctx, a, px)?.asImageBitmap() } }
    return v
}

/**
 * A card's first attachment, across its top (a count when there are more). Nothing for a locked note. [short]: the
 * grid's cards are all one height, so it's a strip there, leaving room for the text.
 */
@Composable
fun CardAttachment(vm: NotesViewModel, n: Note, short: Boolean = false) {
    val a = n.attachments.firstOrNull()?.takeIf { !n.locked } ?: return
    val ui = LocalUi.current
    val px = with(LocalDensity.current) { 240.dp.roundToPx() }
    val thumb = rememberThumb(a, px, vm.sync.filesArrived)
    Box(Modifier.fillMaxWidth().then(if (short) Modifier.height(72.dp) else Modifier.aspectRatio(1.6f)).background(ui.pillField)) {
        // its picture (or a PDF's first page, its name under it), or a symbol until its file is here
        if (thumb != null) Image(thumb, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Sym(if (a.isPdf) "picture_as_pdf" else "image", 28f, ui.cs.onSurfaceVariant, Modifier.align(Alignment.Center))
        if (a.isPdf) Row(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(ui.cs.surfaceContainerHighest.copy(alpha = 0.92f)).padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Sym("picture_as_pdf", 14f, ui.cs.error, Modifier.padding(end = 4.dp))
            Txt(a.name, 11f, ui.cs.onSurface, ui.semibold, maxLines = 1, pan = false)
        }
        if (n.attachments.size > 1) Txt("+${n.attachments.size - 1}", 12f, Color.White, ui.bold,
            Modifier.align(Alignment.TopEnd).padding(8.dp).clip(RoundedCornerShape(10.dp)).background(Color.Black.copy(alpha = 0.55f)).padding(horizontal = 8.dp, vertical = 2.dp))
    }
}

/**
 * The attachment [NotesViewModel.viewing] names, over everything: pictures to pinch and zoom, a PDF's pages to scroll,
 * the note's others a swipe away. Open in another app, or take it off the note (Undo puts it back).
 */
@Composable
fun AttachmentViewer(vm: NotesViewModel) {
    val (noteId, file) = vm.viewing ?: return
    val n = vm.notes[noteId]
    val list = n?.attachments.orEmpty()
    val start = list.indexOfFirst { it.file == file }
    if (n == null || start < 0) { vm.viewing = null; return }
    val ui = LocalUi.current
    val ctx = LocalContext.current
    BackHandler { vm.viewing = null }
    val pager = rememberPagerState(start) { list.size }
    Box(Modifier.fillMaxSize().background(Color.Black).pointerInput(Unit) { detectTapGestures { } }) {
        HorizontalPager(pager, Modifier.fillMaxSize(), key = { list[it].file }) { i ->
            val a = list[i]
            if (a.isPdf) PdfPages(vm, a) else ZoomablePicture(vm, a)
        }
        val current = list.getOrNull(pager.currentPage) ?: list[start]
        Row(Modifier.fillMaxWidth().background(Color.Black.copy(alpha = 0.5f)).statusBarsPadding().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { vm.viewing = null }) { Sym("arrow_back", 24f, Color.White, label = "Back") }
            Column(Modifier.weight(1f)) {
                Txt(current.name.ifBlank { if (current.isPdf) "PDF" else "Picture" }, 15f, Color.White, ui.semibold, maxLines = 1, pan = false)
                if (list.size > 1) Txt("${pager.currentPage + 1} of ${list.size}", 12f, Color.White.copy(alpha = 0.7f), ui.regular)
            }
            IconButton(onClick = { if (!Attachments.openElsewhere(ctx, current)) com.jlees.minotes.ui.common.Notices.show("No app found to open it") }) {
                Sym("open_in_new", 22f, Color.White, label = "Open in another app")
            }
            IconButton(onClick = { vm.viewing = null; vm.detach(current) }) { Sym("delete", 22f, Color.White, label = "Remove from note") }
        }
    }
}

@Composable
private fun ZoomablePicture(vm: NotesViewModel, a: Attachment) {
    val px = LocalConfiguration.current.screenWidthDp.let { with(LocalDensity.current) { (it * 2).dp.roundToPx() } }
    val picture = rememberThumb(a, px, vm.sync.filesArrived)
    var zoom by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    Box(
        Modifier.fillMaxSize()
            .pointerInput(Unit) {
                detectTransformGestures(panZoomLock = true) { _, move, z, _ ->
                    zoom = (zoom * z).coerceIn(1f, 6f)
                    pan = if (zoom == 1f) Offset.Zero else pan + move
                }
            }
            .pointerInput(Unit) { detectTapGestures(onDoubleTap = { if (zoom > 1f) { zoom = 1f; pan = Offset.Zero } else zoom = 2.5f }) },
        contentAlignment = Alignment.Center,
    ) {
        if (picture == null) {
            // not here at all (still on another phone, sync bringing it) says so; one that's here is still loading
            val ctx = LocalContext.current
            val missing = remember(a.file, vm.sync.filesArrived) { Attachments.file(ctx, a)?.exists() != true }
            if (missing) Txt("This picture isn't on this phone yet", 14f, Color.White, LocalUi.current.semibold, Modifier.padding(32.dp))
            else Sym("image", 40f, Color.White.copy(alpha = 0.6f))
        }
        else Image(picture, a.name, Modifier.fillMaxSize().graphicsLayer { scaleX = zoom; scaleY = zoom; translationX = pan.x; translationY = pan.y }, contentScale = ContentScale.Fit)
    }
}

@Composable
private fun PdfPages(vm: NotesViewModel, a: Attachment) {
    val ctx = LocalContext.current
    val f: File? = remember(a.file, vm.sync.filesArrived) { Attachments.file(ctx, a)?.takeIf { it.exists() } }
    val count by produceState(-1, f) { value = if (f == null) 0 else withContext(Dispatchers.IO) { Attachments.pageCount(f) } }
    val widthPx = with(LocalDensity.current) { LocalConfiguration.current.screenWidthDp.dp.roundToPx() }
    if (count <= 0) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            if (count < 0) androidx.compose.material3.CircularProgressIndicator(color = Color.White)
            else Txt(if (f == null) "This PDF isn't on this phone yet" else "This PDF can't be shown here. Open it in another app", 14f, Color.White, LocalUi.current.semibold, Modifier.padding(32.dp))
        }
        return
    }
    // two fingers zoom the pages (small print). Unzoomed, the list scrolls and the viewer swipes to the next attachment
    // as usual; zoomed, a finger moves the pages itself (every way, so nothing turns the page under it): first across
    // the zoomed edges, then on through the list
    var zoom by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    val list = androidx.compose.foundation.lazy.rememberLazyListState()
    LazyColumn(Modifier.fillMaxSize()
        .pointerInput(Unit) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false)
                do {
                    val e = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                    if (e.changes.count { it.pressed } >= 2) zoom = (zoom * e.calculateZoom()).coerceIn(1f, 4f)
                    if (zoom > 1f) {
                        val roomX = size.width * (zoom - 1f) / 2f; val roomY = size.height * (zoom - 1f) / 2f
                        val want = pan + e.calculatePan()
                        val y = want.y.coerceIn(-roomY, roomY)
                        pan = Offset(want.x.coerceIn(-roomX, roomX), y)
                        if (want.y != y) list.dispatchRawDelta(-(want.y - y) / zoom) // past the edge: on through the pages
                        e.changes.forEach { it.consume() }
                    } else pan = Offset.Zero
                } while (e.changes.any { it.pressed })
            }
        }
        .graphicsLayer { scaleX = zoom; scaleY = zoom; translationX = pan.x; translationY = pan.y },
        state = list,
        contentPadding = PaddingValues(top = 72.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        items(count) { page ->
            val bmp by produceState<ImageBitmap?>(null, f, page) { value = withContext(Dispatchers.IO) { runCatching { Attachments.pdfPage(f!!, page, widthPx)?.asImageBitmap() }.getOrNull() } }
            Box(Modifier.widthIn(max = 900.dp).fillMaxWidth().aspectRatio(bmp?.let { it.width.toFloat() / it.height } ?: 0.77f).background(Color.White)) {
                bmp?.let { Image(it, "Page ${page + 1}", Modifier.fillMaxSize()) }
            }
        }
    }
}

