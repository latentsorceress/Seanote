package org.seanotes.app

import android.os.SystemClock
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Text-editing operations on a TextFieldValue (selection-aware). */
object MdOps {
    private val itemRe = Regex("^(\\s*)([-*+]|(\\d+)([.)]))\\s+(\\[[ xX]]\\s+)?(.*)$")
    private val quoteRe = Regex("^(\\s*>\\s?)(.*)$")
    private val markerRe = Regex("^(([-*+]|\\d+[.)])\\s+(\\[[ xX]]\\s+)?|>\\s?)")

    private fun lineStart(t: String, pos: Int) = t.lastIndexOf('\n', pos - 1) + 1
    private fun lineEnd(t: String, pos: Int) = t.indexOf('\n', pos).let { if (it < 0) t.length else it }

    private fun mapLines(v: TextFieldValue, onlyFirst: Boolean = false, f: (Int, String) -> String): TextFieldValue {
        val t = v.text; val a = lineStart(t, v.selection.min)
        val b = lineEnd(t, if (onlyFirst) v.selection.min else v.selection.max)
        val block = t.substring(a, b)
        val out = block.split('\n').mapIndexed(f).joinToString("\n")
        val nt = t.substring(0, a) + out + t.substring(b)
        val sel = if (v.selection.collapsed) TextRange((v.selection.min + out.length - block.length).coerceIn(a, a + out.length))
                  else TextRange(a, a + out.length)
        return v.copy(text = nt, selection = sel)
    }

    fun wrap(v: TextFieldValue, mark: String): TextFieldValue {
        val t = v.text; val s = v.selection.min; val e = v.selection.max; val m = mark.length
        return when {
            s == e -> v.copy(text = t.substring(0, s) + mark + mark + t.substring(e), selection = TextRange(s + m))
            s >= m && e + m <= t.length && t.substring(s - m, s) == mark && t.substring(e, e + m) == mark ->
                v.copy(text = t.substring(0, s - m) + t.substring(s, e) + t.substring(e + m), selection = TextRange(s - m, e - m))
            else -> v.copy(text = t.substring(0, s) + mark + t.substring(s, e) + mark + t.substring(e), selection = TextRange(s + m, e + m))
        }
    }

    fun code(v: TextFieldValue): TextFieldValue {
        val sel = v.text.substring(v.selection.min, v.selection.max)
        if (!sel.contains('\n')) return wrap(v, "`")
        val t = v.text; val s = v.selection.min; val e = v.selection.max
        return v.copy(text = t.substring(0, s) + "```\n" + sel + "\n```" + t.substring(e), selection = TextRange(s + 4, s + 4 + sel.length))
    }

    fun link(v: TextFieldValue): TextFieldValue {
        val t = v.text; val s = v.selection.min; val e = v.selection.max
        val label = if (s == e) "text" else t.substring(s, e)
        val ins = "[$label](url)"
        val urlStart = s + label.length + 3
        return v.copy(text = t.substring(0, s) + ins + t.substring(e), selection = TextRange(urlStart, urlStart + 3))
    }

    private fun has(kind: String, line: String) = when (kind) {
        "bullet" -> Regex("^\\s*[-*+]\\s+(?!\\[[ xX]]\\s)").containsMatchIn(line)
        "check" -> Regex("^\\s*[-*+]\\s+\\[[ xX]]\\s").containsMatchIn(line)
        "num" -> Regex("^\\s*\\d+[.)]\\s").containsMatchIn(line)
        else -> Regex("^\\s*>").containsMatchIn(line)
    }

    /** Toggle a list/quote prefix on every selected line (replacing any other list marker). */
    fun toggle(v: TextFieldValue, kind: String): TextFieldValue {
        val t = v.text; val a = lineStart(t, v.selection.min); val b = lineEnd(t, v.selection.max)
        val lines = t.substring(a, b).split('\n').filter { it.isNotBlank() }
        val all = lines.isNotEmpty() && lines.all { has(kind, it) }
        var n = 0
        return mapLines(v) { _, line ->
            if (line.isBlank()) line else {
                val indent = line.takeWhile { it == ' ' || it == '\t' }
                val body = line.substring(indent.length).replaceFirst(markerRe, "")
                n++
                indent + if (all) "" else when (kind) { "bullet" -> "- "; "check" -> "- [ ] "; "num" -> "$n. "; else -> "> " } + body
            }
        }
    }

    fun heading(v: TextFieldValue): TextFieldValue = mapLines(v, onlyFirst = true) { _, line ->
        val n = line.takeWhile { it == '#' }.length.takeIf { it in 1..6 && line.getOrNull(it) == ' ' } ?: 0
        val body = line.substring(if (n > 0) n + 1 else 0)
        val next = (n + 1) % 4
        if (next == 0) body else "#".repeat(next) + " " + body
    }

    /** Insert a block (e.g. an image line) at the cursor, on its own line. */
    fun insertBlock(v: TextFieldValue, md: String): TextFieldValue {
        val t = v.text; val s = v.selection.min; val e = v.selection.max
        val before = if (t.substring(lineStart(t, s), s).isNotBlank()) "\n" else ""
        val ins = before + md + "\n"
        return v.copy(text = t.substring(0, s) + ins + t.substring(e), selection = TextRange(s + ins.length))
    }

    fun indent(v: TextFieldValue) = mapLines(v) { _, l -> if (l.isBlank()) l else "  $l" }
    fun outdent(v: TextFieldValue) = mapLines(v) { _, l -> if (l.startsWith("  ")) l.substring(2) else if (l.startsWith("\t") || l.startsWith(" ")) l.substring(1) else l }

    /** If the user just pressed Enter at the end of a list/quote line, continue (or end) the list. */
    fun onEnter(old: TextFieldValue, new: TextFieldValue): TextFieldValue? {
        if (!new.selection.collapsed || new.text.length != old.text.length + 1) return null
        val c = new.selection.start
        if (c < 1 || new.text[c - 1] != '\n' || new.text.removeRange(c - 1, c) != old.text) return null
        val t = new.text; val ls = lineStart(t, c - 1); val line = t.substring(ls, c - 1)
        var cont: String? = null; var empty = false
        itemRe.find(line)?.let { m ->
            empty = m.groupValues[6].isBlank()
            val marker = if (m.groupValues[3].isNotEmpty()) "${m.groupValues[3].toInt() + 1}${m.groupValues[4]}" else m.groupValues[2]
            cont = m.groupValues[1] + marker + " " + (if (m.groupValues[5].isNotEmpty()) "[ ] " else "")
        } ?: quoteRe.find(line)?.let { m -> empty = m.groupValues[2].isBlank(); cont = m.groupValues[1] }
        val ct = cont ?: return null
        return if (empty) new.copy(text = t.substring(0, ls) + t.substring(c), selection = TextRange(ls))
        else new.copy(text = t.substring(0, c) + ct + t.substring(c), selection = TextRange(c + ct.length))
    }
}

/** Editor text + undo/redo history. */
class EditorState(initial: String) {
    var value by mutableStateOf(TextFieldValue(initial, TextRange(initial.length)))
        private set
    var canUndo by mutableStateOf(false); private set
    var canRedo by mutableStateOf(false); private set
    private val undoStack = ArrayDeque<TextFieldValue>(); private val redoStack = ArrayDeque<TextFieldValue>()
    private var lastPush = 0L

    private fun flags() { canUndo = undoStack.isNotEmpty(); canRedo = redoStack.isNotEmpty() }

    /** [coalesce]: typing bursts share one undo step; toolbar actions are always their own step. */
    fun set(new: TextFieldValue, coalesce: Boolean = true) {
        if (new.text != value.text) {
            val now = SystemClock.uptimeMillis()
            if (!coalesce || now - lastPush > 800) { undoStack.addLast(value); if (undoStack.size > 200) undoStack.removeFirst() }
            lastPush = if (coalesce) now else 0
            redoStack.clear()
        }
        value = new; flags()
    }
    fun undo() { if (undoStack.isEmpty()) return; redoStack.addLast(value); value = undoStack.removeLast(); lastPush = 0; flags() }
    fun redo() { if (redoStack.isEmpty()) return; undoStack.addLast(value); value = redoStack.removeLast(); lastPush = 0; flags() }
    fun syncExternal(text: String) { if (text != value.text) { value = TextFieldValue(text, TextRange(text.length)); undoStack.clear(); redoStack.clear(); flags() } }
}

/** Colours the raw Markdown while editing (same length as the source, so cursor/selection are unaffected). */
class MdHighlighter(private val primary: Color, private val dim: Color, private val codeBg: Color, private val sizes: Boolean = true) : VisualTransformation {
    override fun filter(text: AnnotatedString) = TransformedText(highlight(text.text), OffsetMapping.Identity)

    private val bold = Regex("\\*\\*[^*\\n]+\\*\\*|__[^_\\n]+__")
    private val italic = Regex("(?<![*\\w])\\*[^*\\n]+\\*(?![*\\w])")
    private val strike = Regex("~~[^~\\n]+~~")
    private val code = Regex("`[^`\\n]+`")
    private val link = Regex("!?\\[[^\\]\\n]*]\\([^)\\n]*\\)|https?://[^\\s)]+")
    private val head = Regex("^(#{1,6})\\s")
    private val marker = Regex("^\\s*([-*+]|\\d+[.)])\\s+(\\[[ xX]]\\s)?")

    private fun highlight(src: String): AnnotatedString = buildAnnotatedString {
        append(src)
        var off = 0; var fence = false
        for (line in src.split('\n')) {
            val end = off + line.length
            fun span(st: SpanStyle, s: Int = off, e: Int = end) { if (e > s) addStyle(st, s, e) }
            if (line.trimStart().startsWith("```")) { fence = !fence; span(SpanStyle(fontFamily = FontFamily.Monospace, color = dim, background = codeBg)) }
            else if (fence) span(SpanStyle(fontFamily = FontFamily.Monospace, background = codeBg))
            else {
                val h = head.find(line)
                if (h != null) {
                    val size = when (h.groupValues[1].length) { 1 -> 24.sp; 2 -> 21.sp; 3 -> 19.sp; else -> 17.sp }
                    if (sizes) span(SpanStyle(fontWeight = FontWeight.Bold, color = primary, fontSize = size)) else span(SpanStyle(fontWeight = FontWeight.Bold, color = primary))
                } else if (line.trimStart().startsWith(">")) span(SpanStyle(fontStyle = FontStyle.Italic, color = dim))
                else marker.find(line)?.let { m -> span(SpanStyle(color = primary, fontWeight = FontWeight.Bold), off, off + m.value.length) }
                if (h == null) {
                    bold.findAll(line).forEach { span(SpanStyle(fontWeight = FontWeight.Bold), off + it.range.first, off + it.range.last + 1) }
                    italic.findAll(line).forEach { span(SpanStyle(fontStyle = FontStyle.Italic), off + it.range.first, off + it.range.last + 1) }
                    strike.findAll(line).forEach { span(SpanStyle(textDecoration = TextDecoration.LineThrough), off + it.range.first, off + it.range.last + 1) }
                    code.findAll(line).forEach { span(SpanStyle(fontFamily = FontFamily.Monospace, background = codeBg), off + it.range.first, off + it.range.last + 1) }
                    link.findAll(line).forEach { span(SpanStyle(color = primary, textDecoration = TextDecoration.Underline), off + it.range.first, off + it.range.last + 1) }
                }
            }
            off = end + 1
        }
    }
}

@Composable
fun MarkdownEditor(
    st: EditorState, onChanged: (String) -> Unit, focus: FocusRequester,
    lineNumbers: Boolean, wordWrap: Boolean, onPickImage: () -> Unit, onPickFile: () -> Unit, modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    // With a fixed line height, headings must not change size or the gutter would drift out of line.
    val hl = remember(cs.primary, cs.outline, cs.surfaceVariant, lineNumbers) { MdHighlighter(cs.primary, cs.outline, cs.surfaceVariant, sizes = !lineNumbers) }
    fun apply(v: TextFieldValue, coalesce: Boolean = false) { st.set(v, coalesce); onChanged(st.value.text) }
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val style = MaterialTheme.typography.bodyLarge.copy(color = cs.onSurface)
    val text = st.value.text

    // Gutter: one number per logical line, followed by blank rows for each extra wrapped row so it stays aligned.
    val gutter = remember(layout, text, lineNumbers, wordWrap) {
        if (!lineNumbers) "" else {
            val starts = ArrayList<Int>().apply { add(0); text.forEachIndexed { i, c -> if (c == '\n') add(i + 1) } }
            val l = layout?.takeIf { wordWrap && it.layoutInput.text.length == text.length }
            buildString {
                starts.forEachIndexed { i, s ->
                    if (i > 0) append('\n')
                    append(i + 1)
                    if (l != null) {
                        val v0 = l.getLineForOffset(s)
                        val v1 = if (i + 1 < starts.size) l.getLineForOffset(starts[i + 1]) else l.lineCount
                        repeat((v1 - v0 - 1).coerceAtLeast(0)) { append('\n') }
                    }
                }
            }
        }
    }

    Column(modifier) {
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val vh = maxHeight; val vw = maxWidth
            Row(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = 8.dp)) {
                if (lineNumbers) Text(
                    gutter, Modifier.padding(start = 8.dp, end = 4.dp), softWrap = false, textAlign = TextAlign.End,
                    style = style.copy(color = cs.outline, fontFamily = FontFamily.Monospace, fontSize = 13.sp),
                )
                val field: @Composable () -> Unit = {
                    BasicTextField(
                        value = st.value,
                        onValueChange = { nv -> apply(MdOps.onEnter(st.value, nv) ?: nv, coalesce = true) },
                        modifier = Modifier.focusRequester(focus).defaultMinSize(minHeight = vh - 16.dp)
                            .then(if (wordWrap) Modifier.fillMaxWidth() else Modifier.defaultMinSize(minWidth = (vw - 64.dp).coerceAtLeast(0.dp))),
                        textStyle = style,
                        cursorBrush = SolidColor(cs.primary),
                        visualTransformation = hl,
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                        onTextLayout = { layout = it },
                        decorationBox = { inner -> Box { if (text.isEmpty()) Text("Start writing…", style = style, color = cs.outline); inner() } },
                    )
                }
                // Without wrapping the field gets unbounded width inside a horizontal scroller, so lines never break.
                if (wordWrap) Box(Modifier.weight(1f).padding(horizontal = 12.dp)) { field() }
                else Box(Modifier.weight(1f).horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp)) { field() }
            }
        }
        Surface(tonalElevation = 3.dp) {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp)) {
                @Composable fun btn(icon: ImageVector, desc: String, enabled: Boolean = true, onClick: () -> Unit) =
                    IconButton(onClick, enabled = enabled) { Icon(icon, desc) }
                val v = st.value
                btn(Icons.AutoMirrored.Filled.Undo, "Undo", st.canUndo) { st.undo(); onChanged(st.value.text) }
                btn(Icons.AutoMirrored.Filled.Redo, "Redo", st.canRedo) { st.redo(); onChanged(st.value.text) }
                btn(Icons.Default.Title, "Heading") { apply(MdOps.heading(v)) }
                btn(Icons.Default.FormatBold, "Bold") { apply(MdOps.wrap(v, "**")) }
                btn(Icons.Default.FormatItalic, "Italic") { apply(MdOps.wrap(v, "*")) }
                btn(Icons.Default.StrikethroughS, "Strikethrough") { apply(MdOps.wrap(v, "~~")) }
                btn(Icons.Default.FormatListBulleted, "Bullet list") { apply(MdOps.toggle(v, "bullet")) }
                btn(Icons.Default.FormatListNumbered, "Numbered list") { apply(MdOps.toggle(v, "num")) }
                btn(Icons.Default.CheckBox, "Checklist") { apply(MdOps.toggle(v, "check")) }
                btn(Icons.Default.FormatQuote, "Quote") { apply(MdOps.toggle(v, "quote")) }
                btn(Icons.Default.Code, "Code") { apply(MdOps.code(v)) }
                btn(Icons.Default.Link, "Link") { apply(MdOps.link(v)) }
                btn(Icons.Default.AddPhotoAlternate, "Add image", onClick = onPickImage)
                btn(Icons.Default.AttachFile, "Attach file", onClick = onPickFile)
                btn(Icons.Default.FormatIndentIncrease, "Indent") { apply(MdOps.indent(v)) }
                btn(Icons.Default.FormatIndentDecrease, "Outdent") { apply(MdOps.outdent(v)) }
            }
        }
    }
}
