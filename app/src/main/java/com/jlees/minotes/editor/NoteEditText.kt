// The note's body editor: Android's EditText with mi.'s formatting spans, plus what a notes editor needs on top: lists
// that carry on with Enter and end on an empty item, checkboxes you tap, backspace that takes a marker off first,
// styles chosen with nothing selected applying to what's typed next, and undo/redo.
package com.jlees.minotes.editor

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.Spanned
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.widget.EditText
import com.jlees.minotes.notes.OBJECT_CHAR
import com.jlees.minotes.notes.ListKind
import com.jlees.minotes.notes.RichText
import com.jlees.minotes.notes.SpanType

@SuppressLint("AppCompatCustomView", "ViewConstructor")
class NoteEditText(ctx: Context) : EditText(ctx) {
    /** The note changed (typed, formatted, undone): its new body. Called at most every 300ms while typing. */
    var onChange: (RichText) -> Unit = {}
    /** The cursor or selection moved, or a style changed: the format controls re-read what's under it. */
    var onState: () -> Unit = {}
    /** mi.'s haptics (they follow Settings › Gesture Haptics); set by the editor screen. */
    var haptics: com.jlees.minotes.ui.common.Haptics? = null
    /** The text was touched (not a checkbox): the format panel gives way to the keyboard. */
    var onTouchText: () -> Unit = {}
    /** A picture or PDF in the text tapped (its file): the viewer opens. */
    var onAttachmentTap: (String) -> Unit = {}
    /** A PDF tile's colour, and a picture's until it's read (set from the theme, as the inks are). */
    var tileFill = 0x33FFFFFF
        set(v) { if (field != v) { field = v; redrawAttachments { true } } }
    /** Ticked items move below the rest of their checklist (Settings › Notes › Checked to Bottom). */
    var checkedToBottom = false
    /** A tap on the text brings the keyboard up (off while the format panel is open: a tap there only moves the cursor). */
    var tapOpensKeyboard = true
    /**
     * Only a tap brings the keyboard up: never selecting (a long press, a double tap) and never focus alone. It waits out
     * the double-tap time, so the first tap of a double tap (which selects a word) doesn't open it either.
     */
    private val keyboardForTap = Runnable { if (tapOpensKeyboard && hasFocus() && selectionStart == selectionEnd) showKeyboard() }
    /** The keyboard for this text, asked for outright (focus alone doesn't bring it: see [keyboardForTap]). */
    fun showKeyboard() { context.getSystemService(android.view.inputmethod.InputMethodManager::class.java).showSoftInput(this, 0) }
    fun hideKeyboard() { context.getSystemService(android.view.inputmethod.InputMethodManager::class.java).hideSoftInputFromWindow(windowToken, 0) }
    /** The colour of ticked items' text. */
    // the theme's colours arrive after the note has loaded (EditorScreen sets them): each one, when it comes or changes,
    // goes on what's in the note already, not only on what's typed next
    var fadedInk = 0x80FFFFFF.toInt()
        set(v) { if (field != v) { field = v; refreshDone(text, v) } }
    /** The colour #tags show in (the accent). */
    var tagInk = 0xFF3D9BFF.toInt()
        set(v) { if (field != v) { field = v; refreshTags(text, v) } }
    /** Bumped on every change, so Compose can re-read the format state. */
    var version = 0; private set

    /**
     * The selection the format controls act on: the last one made while the text had focus. Tapping a control can take
     * focus away from the text, and Android then collapses the selection; the format must still apply to what was chosen.
     */
    private var selS = 0; private var selE = 0

    /**
     * While the format panel is open the selection is held: Android collapses a selection when its Cut/Copy toolbar
     * closes (which a tap anywhere else does), so a collapse not made by the editor itself is put straight back, and
     * the text stays highlighted for one control after another. Tapping the text lets go ([onTouchText] closes the panel).
     */
    var holdSelection = false
        set(v) {
            field = v
            if (!v) return
            val a = minOf(selectionStart, selectionEnd).coerceAtLeast(0); val b = maxOf(selectionStart, selectionEnd).coerceAtLeast(0)
            // the tap that opened the panel may itself have just collapsed the selection: take back the range it had
            val lost = lostRange
            if (a == b && lost != null && android.os.SystemClock.uptimeMillis() - lost.third < 1000) { selS = lost.first; selE = lost.second }
            else { selS = a; selE = b }
        }
    /** A range collapsed by something other than typing or a touch in the text: (start, end, when). */
    private var lostRange: Triple<Int, Int, Long>? = null
    private var touchedText = false
    /** Styles picked with nothing selected: they apply to the next text typed at the cursor. */
    private val pending = HashMap<Inline, Any>()
    private var busy = false // the editor is changing its own text: don't treat it as typing
    private var typingNow = false // between a change's before and after: the cursor moving with the text isn't a jump
    private var newlineAt = -1
    private var clearedAt = -1 // a deletion over a line break (or of a selection) started here: the line it leaves empty goes plain
    private var insertAt = -1; private var insertLen = 0

    private class Snapshot(val text: RichText, val selStart: Int, val selEnd: Int)
    private val history = ArrayList<Snapshot>()
    private var at = -1
    private val main = Handler(Looper.getMainLooper())
    private var commitPending = false
    private val commit = Runnable { commitPending = false; snapshot(); committedTitle = title(); onChange(body()) }
    /** Fields are set up after EditText's constructor, which already calls onSelectionChanged: until then, nothing runs. */
    private var ready = false

    val canUndo get() = at > 0 || commitPending
    val canRedo get() = at < history.size - 1

    /** The Cut/Copy toolbar while it shows, so a panel opening over the selection can put it away. */
    private var selectionMenu: android.view.ActionMode? = null
    fun hideSelectionMenu() { selectionMenu?.finish() }

    init {
        showSoftInputOnFocus = false // the keyboard comes from a tap only (keyboardForTap)
        customSelectionActionModeCallback = object : android.view.ActionMode.Callback {
            override fun onCreateActionMode(mode: android.view.ActionMode, menu: android.view.Menu): Boolean { selectionMenu = mode; return true }
            override fun onPrepareActionMode(mode: android.view.ActionMode, menu: android.view.Menu) = false
            override fun onActionItemClicked(mode: android.view.ActionMode, item: android.view.MenuItem) = false
            override fun onDestroyActionMode(mode: android.view.ActionMode) { if (selectionMenu === mode) selectionMenu = null }
        }
        background = null
        gravity = Gravity.TOP or Gravity.START
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        imeOptions = EditorInfo.IME_FLAG_NO_FULLSCREEN
        isVerticalScrollBarEnabled = false
        includeFontPadding = false
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {
                typingNow = true
                if (busy) return
                // deleting across lines that leaves its line empty takes the list or block with them: select all and
                // delete, and no lone bullet is left behind. Emptying an item within its line keeps its marker, as in any
                // editor: a backspace, or a keyboard correcting the item's only word (some delete it, then type the fix)
                clearedAt = if (after == 0 && count > 0 && (start until start + count).any { s[it] == '\n' }) start else -1
            }
            override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {
                if (busy) return
                newlineAt = if (count == 1 && before == 0 && s[start] == '\n') start else -1
                insertAt = if (count > 0) start else -1; insertLen = count
            }
            override fun afterTextChanged(e: Editable) {
                if (busy) { typingNow = false; return }
                busy = true
                try { tidyAfterTyping(e) } catch (x: RuntimeException) {
                    // a tidy-up (lists, the title's style, paragraph formats) that goes wrong leaves the text as typed: the
                    // note is never lost to a crash while writing. The trailing line is put back, as everything relies on it
                    android.util.Log.w("NoteEditText", "tidy-up after typing failed", x)
                    runCatching { keepTrailingLine() }
                } finally { busy = false; newlineAt = -1; clearedAt = -1; insertAt = -1; typingNow = false }
                changed(typing = true)
                keepCursorInView()
            }
        })
        ready = true
    }

    /** After typing: the trailing line, lists ended by Enter, styles picked for the next letters, objects kept on their own
     *  lines, then paragraph formats, the title's style and ticked items. */
    private fun tidyAfterTyping(e: Editable) {
        // the editor's own last line break back first: Select all and delete takes it too, and the empty line
        // must exist for its list or block to be found and taken off below
        keepTrailingLine()
        if (clearedAt in 0 until e.length && paragraphStart(e, clearedAt) == clearedAt && paragraphEnd(e, clearedAt) == clearedAt) {
            setPara(e, clearedAt, ListKind.NONE, 0); setBlock(e, clearedAt, clearedAt, null)
        }
        if (newlineAt >= 0 && endListOnEmptyEnter(e, newlineAt)) setSelection(newlineAt.coerceAtMost(e.length))
        else if (insertAt >= 0 && pending.isNotEmpty()) pending.forEach { (k, v) -> applyInline(e, insertAt, (insertAt + insertLen).coerceAtMost(e.length), k, v) }
        if (insertAt >= 0 && insertLen > 0) {
            val n = e.length
            val end = separateFromObjects(e, insertAt, (insertAt + insertLen).coerceAtMost(n))
            if (e.length != n) setSelection(end.coerceAtMost(e.length))
        }
        keepTrailingLine() // again, after the edits above; the last paragraph's format covers that line break
        normalizeParagraphs(e)
        fixTitle(e)
        refreshDone(e, fadedInk); refreshTags(e, tagInk)
    }

    // ---- the title: with one, the note is one text and the title is simply its first line (blank when that line is),
    // so a selection runs across it and pasting into it keeps only the first line there

    /** The first line is the note's title ([load] given one). */
    var titled = false; private set
    /** The title line's text size and the room below it (px), set from the theme; [restyleTitle] applies them. */
    var titlePx = 0f; var titleGap = 0
    /**
     * The cursor: a [widthPx] bar in [color], as tall as its line, except on the title's last line, whose height includes
     * the room below the title (TitleSpan): there it stops at the text instead of hanging down into that room.
     * It's Android's own cursor drawable (a GradientDrawable, as the theme's is), only clipped while it draws: some phones'
     * text editing (Samsung's) treats the cursor as one, copies it or resizes it, and a drawable of our own broke there.
     * A copy is a plain GradientDrawable: the full line's height, never a crash.
     */
    @androidx.annotation.RequiresApi(29)
    fun setCursor(color: Int, widthPx: Int) {
        textCursorDrawable = object : android.graphics.drawable.GradientDrawable() {
            init { setColor(color); setSize(widthPx, 1) }
            override fun draw(canvas: android.graphics.Canvas) {
                val b = bounds; val l = layout
                // the bounds are the cursor's line in the layout's coordinates
                val trim = if (titled && l != null && l.getLineForVertical(b.centerY()) == l.getLineForOffset(titleEnd().coerceAtLeast(0))) titleGap else 0
                if (trim == 0) return super.draw(canvas)
                val saved = canvas.save()
                canvas.clipRect(b.left, b.top, b.right, b.bottom - trim)
                super.draw(canvas)
                canvas.restoreToCount(saved)
            }
        }
    }
    /** The title as last handed to [onChange]: a title changed from outside (⋮ › Rename) differs from it. */
    var committedTitle = ""; private set

    /** Where the title line ends (its line break); -1 without a title. */
    /** The cursor (or a selection's start) is in the title: it's text only, so the format controls stand aside. */
    fun inTitle(): Boolean = titled && sel().first <= titleEnd()
    /** Where an object or scanned lines go: the selection; from the title (text only), the start of the body instead. */
    private fun insertSel(): Pair<Int, Int> = if (inTitle()) (titleEnd() + 1).coerceAtMost(length() - 1).let { it to it } else sel()

    fun titleEnd(): Int = if (!titled) -1 else text.indexOf('\n').let { if (it < 0) length() else it }
    fun title(): String = if (titled) text.substring(0, titleEnd()) else ""
    /** The note's body: everything after the title line. */
    fun body(): RichText = if (!titled) RichCodec.toRich(text) else RichCodec.toRich(text.subSequence((titleEnd() + 1).coerceAtMost(length()), length()) as Spanned)

    /** Puts [t] in place of the title (renamed from outside), as one undo step. */
    fun setTitle(t: String) { if (titled && t != title()) edit { it.replace(0, titleEnd(), t.replace('\n', ' ')) } }

    fun restyleTitle() { busy = true; try { fixTitle(text) } finally { busy = false }; breakStrategy = breakStrategy }

    /**
     * The title line drawn as the title, and kept plain: it's saved as text, so a list, block or style that reaches into
     * it (a backspace joining a list item onto it, Bold over a selection that starts in it) stops at the body.
     */
    private fun fixTitle(e: Editable) {
        if (!titled) return
        // text only: an object (a picture, a PDF, a divider) that reaches the title, pasted or joined onto it by a
        // backspace, goes down to the body on a line of its own; one with nothing drawn for it is dropped
        fun titleEndIn() = e.indexOf('\n').let { if (it < 0) e.length else it }
        var k = e.indexOf(OBJECT_CHAR)
        while (k in 0 until titleEndIn()) {
            val drawn = e.getSpans(k, k + 1, AttachmentSpan::class.java).isNotEmpty() || e.getSpans(k, k + 1, DividerSpan::class.java).isNotEmpty()
            if (!drawn) e.delete(k, k + 1)
            else {
                if (k + 1 < e.length && e[k + 1] != '\n') e.insert(k + 1, "\n")
                e.insert(k, "\n")
            }
            k = e.indexOf(OBJECT_CHAR)
        }
        val te = titleEndIn()
        e.getSpans(0, e.length, TitleSpan::class.java).forEach { e.removeSpan(it) }
        for (sp in e.getSpans(0, te + 1, Any::class.java)) {
            if (!(sp is ParaSpan || sp is AlignSpan || sp is BlockSpan || sp is WeightSpan || sp is ItalicSpan || sp is UnderlinedSpan ||
                    sp is StrikeSpan || sp is ColorSpan || sp is HighlightSpan || sp is SizeSpan || sp is FontSpan || sp is DoneSpan)) continue
            val a = e.getSpanStart(sp); val b = e.getSpanEnd(sp); val f = e.getSpanFlags(sp)
            if (a > te) continue
            e.removeSpan(sp)
            if (b > te + 1) e.setSpan(sp, te + 1, b, f)
        }
        e.setSpan(TitleSpan(titlePx, titleGap), 0, minOf(te + 1, e.length), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }

    /** Shows [rt] (a note opened), with [title] as its first line when given: history starts fresh from it. */
    fun load(rt: RichText, title: String? = null) {
        titled = title != null
        val t = title.orEmpty().replace('\n', ' ').filter { it != OBJECT_CHAR } // (a title is text only)
        val all = if (title == null) rt else RichText(t + "\n" + rt.text, rt.spans.map { it.copy(start = it.start + t.length + 1, end = it.end + t.length + 1) })
        committedTitle = t
        busy = true
        RichCodec.load(text, all, ::pageWidth, ::attachmentDrawable)
        fixTitle(text)
        refreshDone(text, fadedInk); refreshTags(text, tagInk)
        busy = false
        setSelection(0)
        history.clear(); at = -1; snapshot()
        version++
    }

    // ---- formatting, called by the format controls

    fun inline(k: Inline): Any? = pending[k] ?: inlineValue(text, selS.coerceAtMost(length()), selE.coerceAtMost(length()), k)

    /** The remembered selection, kept within the text. */
    /**
     * The selection the controls act on, never on the editor's own last line (RichCodec): a cursor that lands there for
     * a moment (a tap into an empty note) once put a list on that hidden line, drawn beside the text but out of reach.
     */
    private fun sel(): Pair<Int, Int> { val last = (length() - 1).coerceAtLeast(0); return selS.coerceIn(0, last) to selE.coerceIn(0, last) }

    /** Sets [k] on the selection; with nothing selected, on what's typed next. Toggles take [v] = !current. */
    fun setInline(k: Inline, v: Any) {
        val (s, e) = sel()
        if (s == e) { pending[k] = v; version++; onState(); return }
        edit { applyInline(it, s, e, k, v) }
    }

    fun style(st: TextStyle) {
        val (s, e) = sel()
        if (paragraphStart(text, s) == paragraphEnd(text, e)) { pending[Inline.SIZE] = st.size; pending[Inline.WEIGHT] = st.weight; version++; onState(); return }
        edit { applyStyle(it, s, e, st) }
    }

    /** Clears every inline style from the selection (the paragraph's list and alignment stay). */
    fun clearFormatting() {
        val (s, e) = sel()
        pending.clear()
        if (s == e) { version++; onState(); return }
        edit { t -> Inline.entries.forEach { applyInline(t, s, e, it, defaultOf(it)) } }
    }

    fun list(kind: ListKind) { val (s, e) = sel(); edit { toggleList(it, s, e, kind) } }
    fun indentBy(delta: Int) { val (s, e) = sel(); edit { indent(it, s, e, delta) } }
    fun align(a: android.text.Layout.Alignment) { val (s, e) = sel(); edit { setAlign(it, s, e, a) } }
    fun listAt(): ParaSpan? = paraAt(text, paragraphStart(text, sel().first))
    fun alignment() = alignAt(text, sel().first)
    fun block(kind: BlockKind) { val (s, e) = sel(); edit { toggleBlock(it, s, e, kind) } }
    fun blockAt(): BlockKind? = blockAt(text, sel().first)

    /** A dividing line on a line of its own at the cursor, with a line after it to carry on writing. */
    /**
     * [list] at the cursor (in place of a selection), each on a line of its own, as one undo step, with a line after
     * them to carry on writing on.
     */
    fun insertAttachments(list: List<com.jlees.minotes.notes.Attachment>) {
        if (list.isEmpty()) return
        val (s, e) = insertSel()
        edit { t ->
            t.delete(s, e)
            var at = s
            if (at > 0 && t[at - 1] != '\n') { t.insert(at, "\n"); at++ }
            for (a in list) {
                t.insert(at, "$OBJECT_CHAR\n")
                t.setSpan(AttachmentSpan(a.file, a.name, attachmentDrawable(a.file, a.name)), at, at + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                at += 2
            }
            selS = at.coerceAtMost(t.length - 1); selE = selS
            setSelection(selS)
        }
    }

    /** Takes attachment [file] out of the text, with its line (one undo step); returns where it was (-1: not there), for [putBackAttachment]. */
    fun removeAttachment(file: String): Int {
        var at = -1
        edit { t ->
            val sp = t.getSpans(0, t.length, AttachmentSpan::class.java).firstOrNull { it.file == file } ?: return@edit
            val a = t.getSpanStart(sp)
            t.removeSpan(sp)
            t.delete(a, if (a + 1 < t.length && t[a + 1] == '\n') a + 2 else a + 1)
            at = a
        }
        return at
    }

    /** [a] back on a line of its own at [at] (where [removeAttachment] took it from), whatever was typed since. */
    fun putBackAttachment(at: Int, a: com.jlees.minotes.notes.Attachment) {
        edit { t ->
            // never back into the title (a body emptied right up to the title's line break leaves no room: the end, then)
            val min = if (titled) (titleEnd() + 1).coerceAtMost(t.length - 1) else 0
            var p = at.coerceIn(min, t.length - 1)
            if (p > 0 && t[p - 1] != '\n') { t.insert(p, "\n"); p++ }
            t.insert(p, "$OBJECT_CHAR\n")
            t.setSpan(AttachmentSpan(a.file, a.name, attachmentDrawable(a.file, a.name)), p, p + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    // a new width (the page measured at last, the phone turned, split screen): pictures and PDF tiles drawn to it again
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w != oldw && w > 0) post { redrawAttachments { true } }
    }

    /** Draws the attachments [which] chooses again, from their files and at the page's width now. */
    private fun redrawAttachments(which: (AttachmentSpan) -> Boolean) {
        val t = text ?: return
        for (sp in t.getSpans(0, t.length, AttachmentSpan::class.java)) {
            if (!which(sp)) continue
            val s = t.getSpanStart(sp); val e = t.getSpanEnd(sp); val flags = t.getSpanFlags(sp)
            t.removeSpan(sp)
            t.setSpan(AttachmentSpan(sp.file, sp.name, attachmentDrawable(sp.file, sp.name)), s, e, flags)
        }
    }

    // ---- attachments in the text: a picture across the page (read off the main thread, its place sized at once), a PDF as a tile

    /**
     * What attachment [file] draws: its picture at the page's width, or a PDF's tile; a grey place while its file isn't
     * here yet (sync brings it: [refreshAttachments]). A picture is read off the main thread, once (Attachments keeps
     * it), its place sized at once from the file's header so the text lays out right away.
     */
    fun attachmentDrawable(file: String, name: String): android.graphics.drawable.Drawable {
        val d = resources.displayMetrics.density
        val w = pageWidth()
        val a = com.jlees.minotes.notes.Attachment(file, name)
        val f = com.jlees.minotes.attach.Attachments.file(context, a)
        if (file.endsWith(".pdf", true)) return FileTile(name, ParaSpan.Look.ink, tileFill, d).apply { setBounds(0, 0, w, (64 * d).toInt()) }
        val header = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        if (f != null && f.exists()) android.graphics.BitmapFactory.decodeFile(f.path, header)
        val ok = header.outWidth > 0 && header.outHeight > 0
        val h = if (ok) (header.outHeight * w.toFloat() / header.outWidth).toInt().coerceAtMost((w * 1.6f).toInt()) else (160 * d).toInt()
        val late = LateDrawable(12 * d, tileFill, missing = !ok, label = "This picture isn't on this phone yet", ink = ParaSpan.Look.ink, d = d).apply { setBounds(0, 0, w, h) }
        if (ok) decoder.execute {
            val bmp = runCatching { com.jlees.minotes.attach.Attachments.thumbnail(context, a, w) }.getOrNull() ?: return@execute
            main.post { late.inner = android.graphics.drawable.BitmapDrawable(resources, bmp); redraw(late) }
        }
        return late
    }

    /**
     * Shows a picture that's just been read: its span set again. Android draws an editable text in blocks it keeps and
     * only draws a block again when something in it changes; invalidate() alone leaves the grey place showing.
     */
    private fun redraw(d: android.graphics.drawable.Drawable) {
        val t = text ?: return
        val sp = t.getSpans(0, t.length, AttachmentSpan::class.java).firstOrNull { it.drawable === d } ?: return
        val s = t.getSpanStart(sp); val e = t.getSpanEnd(sp); val flags = t.getSpanFlags(sp)
        t.removeSpan(sp); t.setSpan(sp, s, e, flags)
    }

    /** Pictures whose files weren't here when the note opened, and are now (sync brought them): drawn now. */
    fun refreshAttachments() = redrawAttachments { sp ->
        (sp.drawable as? LateDrawable)?.missing == true &&
            com.jlees.minotes.attach.Attachments.file(context, com.jlees.minotes.notes.Attachment(sp.file, sp.name))?.exists() == true
    }

    /** The attachment on the cursor's line, or null (for screen readers, which can't aim a tap at it). */
    private fun attachmentAtCursor(): AttachmentSpan? {
        val p = paragraphStart(text, sel().first)
        return text.getSpans(p, (p + 1).coerceAtMost(text.length), AttachmentSpan::class.java).firstOrNull { text.getSpanStart(it) == p }
    }

    /** The attachment under ([x], [y]), or null. */
    private fun attachmentAt(x: Float, y: Float): AttachmentSpan? {
        val l = layout ?: return null
        val line = l.getLineForVertical((y - totalPaddingTop + scrollY).toInt())
        val s = l.getLineStart(line); val e = l.getLineEnd(line)
        val sp = text.getSpans(s, e, AttachmentSpan::class.java).firstOrNull { text.getSpanStart(it) in s until e } ?: return null
        val left = totalPaddingLeft; val right = left + sp.drawable.bounds.width()
        return sp.takeIf { x >= left && x <= right }
    }
    private var downOnAttachment: AttachmentSpan? = null

    fun insertDivider() {
        val (s, e) = insertSel()
        edit { t ->
            t.delete(s, e)
            val before = if (s > 0 && t[s - 1] != '\n') "\n" else ""
            // always a line after it to carry on writing on, never beside the object
            t.insert(s, "$before$OBJECT_CHAR\n")
            val at = s + before.length
            t.setSpan(DividerSpan(::pageWidth), at, at + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            selS = (at + 2).coerceAtMost(t.length - 1); selE = selS
            setSelection(selS)
        }
    }

    /**
     * [rt] at the cursor (in place of a selection) on lines of its own, its lists with it, as one undo step, the cursor
     * at its end: scanned text. Mid-line, the line is broken around it rather than the scan running into the words
     * beside it; its lines are plain or list items as scanned, whatever list the cursor was in.
     */
    fun insertLines(rt: RichText) {
        val (a, b) = insertSel()
        edit { t ->
            val before = if (a > 0 && t[a - 1] != '\n') "\n" else ""
            val after = if (b < t.length - 1 && t[b] != '\n') "\n" else "" // (the last character is the hidden line break)
            t.replace(a, b, before + rt.text + after)
            normalizeParagraphs(t) // the list item it went into covers the new lines now: one span per paragraph first
            val at = a + before.length
            var p = 0
            for (line in rt.text.split('\n')) {
                val item = rt.spans.firstOrNull { it.type == SpanType.PARA && it.start == p }
                val kind = ListKind.of(item?.value)
                setPara(t, at + p, kind, item?.level ?: 0, item?.checked == true)
                p += line.length + 1
            }
            selS = (at + rt.text.length).coerceAtMost(t.length - 1); selE = selS; setSelection(selS)
        }
    }

    /** The trailing line break (see RichCodec) back after an edit, without moving the cursor onto it. */
    private fun keepTrailingLine() {
        val a = selectionStart; val b = selectionEnd
        if (RichCodec.keepTrailingLine(text) && a >= 0) setSelection(a.coerceAtMost(length() - 1), b.coerceAtMost(length() - 1))
    }

    /** Runs a formatting change as one step: one undo, saved at once. */
    private fun edit(f: (Editable) -> Unit) {
        busy = true
        try { f(text); keepTrailingLine(); normalizeParagraphs(text); fixTitle(text); refreshDone(text, fadedInk); refreshTags(text, tagInk) } finally { busy = false }
        // lay the text out again: Android moves the lines below a change only for typing, so text made bigger by a span
        // (a size, a style) overlapped the lines under it until the next keystroke. setBreakStrategy rebuilds the layout
        // even when the value is unchanged
        breakStrategy = breakStrategy
        // the selection stays chosen for the next control (while busy, moves from the edit itself were kept in selS/selE)
        val (s, e) = sel(); selS = s; selE = e
        if (!isFocused || selectionStart != s || selectionEnd != e) setSelection(s, e)
        changed(typing = false)
    }

    private fun changed(typing: Boolean) {
        version++
        main.removeCallbacks(commit)
        // typing is saved (and becomes an undo step) once it pauses; a formatting change at once
        if (typing) { commitPending = true; main.postDelayed(commit, 300) } else commit.run()
        onState()
    }

    // ---- undo / redo: whole snapshots of the note, small enough for any note people write by hand

    private fun snapshot() {
        val rt = RichCodec.toRich(text)
        if (at >= 0 && history[at].text == rt) return
        while (history.size > at + 1) history.removeAt(history.size - 1)
        history += Snapshot(rt, selectionStart, selectionEnd)
        // at most 200 steps, and at most ~2 million characters of snapshots all told: each is the whole note, so a huge
        // note keeps fewer steps rather than running the phone out of memory (ponytail: diff-based if that ever matters)
        while (history.size > 200 || (history.size > 1 && history.sumOf { it.text.text.length } > MAX_HISTORY_CHARS)) history.removeAt(0)
        at = history.size - 1
    }

    fun undo() {
        if (commitPending) { main.removeCallbacks(commit); commitPending = false; snapshot() }
        if (at > 0) restore(history[--at])
    }

    fun redo() { if (at < history.size - 1) restore(history[++at]) }

    private fun restore(s: Snapshot) {
        val was = text.toString()
        busy = true
        RichCodec.load(text, s.text, ::pageWidth, ::attachmentDrawable)
        fixTitle(text)
        refreshDone(text, fadedInk); refreshTags(text, tagInk)
        busy = false
        val now = text.toString()
        if (now == was) { selS = s.selStart.coerceIn(0, length()); selE = s.selEnd.coerceIn(0, length()) }
        else { selS = changedUpTo(was, now).coerceAtMost(length() - 1); selE = selS } // where the undone change was
        setSelection(selS, selE)
        version++
        committedTitle = title(); onChange(body()); onState()
    }

    // ---- typing details

    private var clampPending = false
    override fun onSelectionChanged(selStart: Int, selEnd: Int) {
        super.onSelectionChanged(selStart, selEnd)
        if (!ready) return
        if (isFocused) keepCursorInView() // typing moves the cursor: it stays where it can be seen
        // the editor's own last line break (RichCodec) isn't the note's: the cursor never goes past it
        val last = length() - 1
        if (!busy && last >= 0 && (selStart > last || selEnd > last)) {
            // moved back once Android is done; one at a time, so nothing can keep moving it back and forth
            if (!clampPending) { clampPending = true; main.post { clampPending = false; if (length() > 0) setSelection(minOf(selectionStart, length() - 1).coerceAtLeast(0), minOf(selectionEnd, length() - 1).coerceAtLeast(0)) } }
            return
        }
        if (holdSelection && !busy && !typingNow) {
            // a collapse from outside (the toolbar closing): put the held selection back once Android is done with it
            if (selStart == selEnd) {
                if (selStart != selS || selEnd != selE) main.post { if (holdSelection) sel().let { (a, b) -> setSelection(a, b) } }
                return
            }
            // a different range is a selection handle dragged (handles never touch the text itself, so nothing let go
            // of the hold): that's the selection to hold now, rather than snapping back to the first one
            selS = minOf(selStart, selEnd).coerceAtLeast(0); selE = maxOf(selStart, selEnd).coerceAtLeast(0)
            version++; onState()
            return
        }
        if (!busy && !typingNow && !touchedText && selS != selE && selStart == selEnd) lostRange = Triple(selS, selE, android.os.SystemClock.uptimeMillis())
        touchedText = false
        if (isFocused || busy || typingNow) { selS = minOf(selStart, selEnd).coerceAtLeast(0); selE = maxOf(selStart, selEnd).coerceAtLeast(0) }
        else return // focus going elsewhere collapsed it: keep the one the controls act on
        if (!busy && !typingNow) pending.clear() // a style picked for the cursor applies only where it was picked
        sayTickOnNewLine()
        // a new selection made while the format panel is open (after a tap let go of the last one) is held too, so every
        // change from the panel keeps it selected rather than the first one collapsing it
        if (!tapOpensKeyboard && !busy && !typingNow && !holdSelection && selS != selE) holdSelection = true
        version++; onState()
        main.post { matchKeysToLine() } // after the edit or tap that moved it has finished
    }

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
        val ic = super.onCreateInputConnection(outAttrs) ?: return null
        // the editor's own last line break (RichCodec) isn't the note's: a keyboard's cursor, the word it's typing and
        // what it deletes stop before it. Some keyboards (Samsung's) put the cursor at the very end; moved back afterwards,
        // the keyboard and the editor could take turns moving it, and the keyboard then acted on places that had changed
        fun last() = (length() - 1).coerceAtLeast(0)
        return object : InputConnectionWrapper(ic, true) {
            override fun setSelection(start: Int, end: Int) = super.setSelection(start.coerceIn(0, last()), end.coerceIn(0, last()))
            override fun setComposingRegion(start: Int, end: Int) = super.setComposingRegion(start.coerceIn(0, last()), end.coerceIn(0, last()))
            override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
                if (beforeLength == 1 && afterLength == 0 && takeMarkerOff()) return true
                val room = (last() - maxOf(selectionEnd, 0)).coerceAtLeast(0)
                // a keyboard correcting a word may delete it and then type the fix: the fix keeps the word's style
                val a = (selectionStart - beforeLength).coerceAtLeast(0); val b = (selectionEnd + afterLength.coerceAtMost(room)).coerceAtMost(length())
                val styles = if (a < b) Inline.entries.mapNotNull { k -> inlineValue(text, a, b, k)?.takeIf { it != defaultOf(k) }?.let { k to it } } else emptyList()
                return super.deleteSurroundingText(beforeLength, afterLength.coerceAtMost(room)).also { styles.forEach { (k, v) -> pending[k] = v } }
            }
            override fun sendKeyEvent(event: KeyEvent): Boolean =
                if (event.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_DEL && takeMarkerOff()) true else super.sendKeyEvent(event)
        }
    }

    private fun inCode() = selectionStart >= 0 && blockAt(text, selectionStart) == BlockKind.CODE

    /**
     * In a code line the keyboard neither capitalises nor corrects ("val" stays "val"): the input type changes as the
     * cursor goes in or out of one, and the keyboard is told to read it again.
     */
    private var codeKeys = false
    private fun matchKeysToLine() {
        val code = inCode()
        if (code == codeKeys) return
        codeKeys = code
        setRawInputType(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
            if (code) InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS else InputType.TYPE_TEXT_FLAG_CAP_SENTENCES)
        if (isFocused) context.getSystemService(android.view.inputmethod.InputMethodManager::class.java).restartInput(this)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean =
        if (keyCode == KeyEvent.KEYCODE_DEL && takeMarkerOff()) true else super.onKeyDown(keyCode, event)

    private fun takeMarkerOff(): Boolean {
        val s = selectionStart
        if (s < 0 || s != selectionEnd) return false
        var done = false
        edit { done = backspaceAtParagraphStart(it, s) }
        return done
    }

    // a tap on a checkbox ticks it (and doesn't move the cursor)
    private var downOnCheck = -1
    private var downX = 0f; private var downY = 0f; private var downAt = 0L
    private var scrolled = false // this touch moved before a long press: it's a scroll, never a tap that opens the keyboard
    private val slop get() = android.view.ViewConfiguration.get(context).scaledTouchSlop
    /** Room the Pill takes at the bottom: the cursor is kept above it when the text scrolls to it. */
    var bottomGap = 0

    /** The page's width (dividers span it). */
    private fun pageWidth() = (width - totalPaddingLeft - totalPaddingRight).takeIf { it > 0 } ?: (resources.displayMetrics.widthPixels - (40 * resources.displayMetrics.density).toInt())

    private var cursorCheck: android.view.ViewTreeObserver.OnPreDrawListener? = null

    /**
     * Scrolls the note so the cursor's line shows above the keyboard and the Pill. Done just before the next frame is
     * drawn, once the text has been laid out again: asked straight away (as Android does), a line typed at the bottom
     * isn't part of the page's height yet, the scroll stops short, and the cursor stays hidden behind the keyboard.
     */
    fun keepCursorInView() {
        if (cursorCheck != null) return
        val check = object : android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                viewTreeObserver.removeOnPreDrawListener(this); cursorCheck = null
                val sv = parent as? android.widget.ScrollView ?: return true
                val l = layout ?: return true
                val line = l.getLineForOffset(selectionEnd.coerceAtLeast(0))
                val top = extendedPaddingTop + l.getLineTop(line)
                val bottom = extendedPaddingTop + l.getLineBottom(line)
                val shown = sv.height - bottomGap // the part of the page not under the Pill
                // a glide, not a jump: the note moving to show the cursor is something you should see happen
                when {
                    bottom > sv.scrollY + shown -> sv.smoothScrollTo(0, bottom - shown)
                    top < sv.scrollY -> sv.smoothScrollTo(0, top)
                }
                return true
            }
        }
        cursorCheck = check
        viewTreeObserver.addOnPreDrawListener(check)
        invalidate()
    }

    override fun requestRectangleOnScreen(rectangle: android.graphics.Rect, immediate: Boolean): Boolean =
        super.requestRectangleOnScreen(android.graphics.Rect(rectangle).apply { bottom += bottomGap }, false) // above the Pill, gliding there

    /** With a title: "Title" on an empty first line, "Start writing" on an empty body, in the hint colour. */
    override fun onDraw(canvas: android.graphics.Canvas) {
        super.onDraw(canvas)
        val l = layout ?: return
        if (!titled) return
        fun hint(line: Int, s: String, title: Boolean) {
            val p = android.text.TextPaint(paint).apply { color = currentHintTextColor; if (title) TitleSpan(titlePx, 0).updateDrawState(this) }
            canvas.drawText(s, compoundPaddingLeft.toFloat(), (extendedPaddingTop + l.getLineBaseline(line)).toFloat(), p)
        }
        val te = titleEnd()
        if (te == 0) hint(0, "Title", true)
        if (te + 1 < length() && showsPlaceholder(text.subSequence(te + 1, length()) as Spanned)) hint(l.getLineForOffset(te + 1), "Start writing", false)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x; downY = event.y; downAt = event.eventTime; scrolled = false
                main.removeCallbacks(keyboardForTap) // a second tap: a double tap, which selects
                downOnCheck = checkAt(event.x, event.y); if (downOnCheck >= 0) return true
                downOnAttachment = attachmentAt(event.x, event.y)
                holdSelection = false; touchedText = true; lostRange = null; onTouchText()
            }
            MotionEvent.ACTION_MOVE -> {
                // moved before the long-press time: a scroll (or the start of one), never a tap
                if (!scrolled && kotlin.math.hypot(event.x - downX, event.y - downY) > slop &&
                    event.eventTime - downAt < android.view.ViewConfiguration.getLongPressTimeout()) { scrolled = true; downOnCheck = -1; downOnAttachment = null }
                if (downOnCheck >= 0) return true
            }
            MotionEvent.ACTION_UP -> {
                if (downOnCheck >= 0) {
                    val p = downOnCheck; downOnCheck = -1
                    if (checkAt(event.x, event.y) == p) edit { toggleCheck(it, p, checkedToBottom) }
                    return true
                }
                // a tap on a picture or PDF: it opens (no cursor, no keyboard)
                val tapped = downOnAttachment; downOnAttachment = null
                if (tapped != null && !scrolled && attachmentAt(event.x, event.y) === tapped && event.eventTime - downAt < android.view.ViewConfiguration.getLongPressTimeout()) {
                    val cancel = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }; super.onTouchEvent(cancel); cancel.recycle()
                    onAttachmentTap(tapped.file)
                    return true
                }
                // a scroll that ended here: let the text forget the touch, so no cursor is placed and no keyboard opens
                if (scrolled) { val cancel = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }; super.onTouchEvent(cancel); cancel.recycle(); return true }
                // a tap (let go before the long-press time, which selects): the keyboard, unless it turns out to select
                if (event.eventTime - downAt < android.view.ViewConfiguration.getLongPressTimeout())
                    main.postDelayed(keyboardForTap, android.view.ViewConfiguration.getDoubleTapTimeout().toLong())
            }
            MotionEvent.ACTION_CANCEL -> { downOnCheck = -1; downOnAttachment = null }
        }
        return super.onTouchEvent(event)
    }

    /** The start of the checklist item whose box is at ([x], [y]), or -1. */
    private fun checkAt(x: Float, y: Float): Int {
        val l = layout ?: return -1
        val line = l.getLineForVertical((y - totalPaddingTop + scrollY).toInt())
        val start = l.getLineStart(line)
        if (paragraphStart(text, start) != start) return -1
        val p = paraAt(text, start)?.takeIf { it.kind == ListKind.CHECK } ?: return -1
        val lx = x - totalPaddingLeft + scrollX
        val rtl = l.getParagraphDirection(line) < 0
        val w = p.hitWidth() + 8 * resources.displayMetrics.density
        return if ((!rtl && lx <= w && lx >= p.level * ParaSpan.Look.indent - 8 * resources.displayMetrics.density) || (rtl && lx >= l.width - w)) start else -1
    }

    // ---- screen readers can't aim at a box: ticking the checklist item at the cursor is an action on the editor

    /** The checklist item the cursor is in (where it starts, and whether it's ticked), or null. */
    private fun checkItemAtCursor(): Pair<Int, Boolean>? {
        val p = paragraphStart(text, sel().first)
        return paraAt(text, p)?.takeIf { it.kind == ListKind.CHECK }?.let { p to it.checked }
    }

    private var saidTickAt = -1
    /** A screen reader moving onto another checklist item hears whether it's ticked (the box is only drawn). */
    private fun sayTickOnNewLine() {
        val am = context.getSystemService(android.view.accessibility.AccessibilityManager::class.java)
        if (am?.isTouchExplorationEnabled != true) return
        val item = checkItemAtCursor()
        if (busy || typingNow) { saidTickAt = item?.first ?: -1; return } // typing, or ticking (which says so itself)
        if (item?.first != saidTickAt && item != null) @Suppress("DEPRECATION") announceForAccessibility(if (item.second) "Ticked" else "Not ticked")
        saidTickAt = item?.first ?: -1
    }

    /** Ticks or unticks the checklist item the cursor is in, as tapping its box does. False when it isn't in one. */
    fun toggleCheckAtCursor(): Boolean {
        val (p, wasTicked) = checkItemAtCursor() ?: return false
        edit { toggleCheck(it, p, checkedToBottom) }
        @Suppress("DEPRECATION") announceForAccessibility(if (wasTicked) "Unticked" else "Ticked")
        return true
    }

    override fun onInitializeAccessibilityNodeInfo(info: android.view.accessibility.AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        // the hints onDraw paints, said too: an empty title or body isn't just "edit box"
        if (titled) {
            val te = titleEnd()
            info.hintText = when {
                te == 0 -> "Title"
                te + 1 < length() && showsPlaceholder(text.subSequence(te + 1, length()) as Spanned) -> "Start writing"
                else -> null
            }
        }
        checkItemAtCursor()?.let { (_, ticked) ->
            if (android.os.Build.VERSION.SDK_INT >= 30) info.stateDescription = if (ticked) "Ticked" else "Not ticked"
            info.addAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction(com.jlees.minotes.R.id.tick_item, if (ticked) "Untick item" else "Tick item"))
        }
        attachmentAtCursor()?.let { a ->
            info.addAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction(com.jlees.minotes.R.id.open_attachment,
                (if (a.file.endsWith(".pdf", true)) "Open PDF " else "Open picture ") + a.name))
        }
    }

    override fun performAccessibilityAction(action: Int, arguments: android.os.Bundle?): Boolean = when (action) {
        com.jlees.minotes.R.id.tick_item -> toggleCheckAtCursor()
        com.jlees.minotes.R.id.open_attachment -> attachmentAtCursor()?.let { onAttachmentTap(it.file); true } ?: false
        else -> super.performAccessibilityAction(action, arguments)
    }

    /** Hands over anything typed in the last moment (the 300 ms before a pause commits it): the app or the note is closing. */
    fun flush() { if (commitPending) { main.removeCallbacks(commit); commit.run() } }

    override fun onDetachedFromWindow() { flush(); super.onDetachedFromWindow() }
}

/** The end, in [now], of the part that differs from [was]: where the cursor goes after an undo or redo. */
internal fun changedUpTo(was: String, now: String): Int {
    val pre = was.commonPrefixWith(now).length
    val suf = minOf(was.length, now.length) - pre
    var k = 0
    while (k < suf && was[was.length - 1 - k] == now[now.length - 1 - k]) k++
    return now.length - k
}

/** The undo history's size cap, in characters across all its snapshots. */
private const val MAX_HISTORY_CHARS = 2_000_000

/** Pictures in notes are read here, off the main thread, two at a time. */
private val decoder = java.util.concurrent.Executors.newFixedThreadPool(2)
