package org.seanotes.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Lightweight Markdown: headings, emphasis, code, quotes, lists, task lists, rules, links. */
sealed interface Block {
    data class Heading(val level: Int, val text: String) : Block
    data class Para(val text: String) : Block
    data class Code(val text: String) : Block
    data class Image(val alt: String, val src: String) : Block
    data class Quote(val text: String) : Block
    data class Item(val indent: Int, val marker: String, val text: String, val line: Int, val checked: Boolean?) : Block
    data class Table(val header: List<String>, val align: List<TextAlign>, val rows: List<List<String>>) : Block
    data object Rule : Block
}

private val headingRe = Regex("^(#{1,6})\\s+(.*)$")
private val itemRe = Regex("^(\\s*)([-*+]|\\d+[.)])\\s+(?:\\[([ xX])]\\s+)?(.*)$")
private val tableSepRe = Regex("^\\s*\\|?\\s*:?-{1,}:?\\s*(\\|\\s*:?-{1,}:?\\s*)+\\|?\\s*$")
private fun cells(l: String) = l.trim().removePrefix("|").removeSuffix("|").split('|').map { it.trim() }
private val imageRe = Regex("^\\s*!\\[(.*?)]\\((.+?)\\)\\s*$")
private val ruleRe = Regex("^\\s{0,3}([-*_])(\\s*\\1){2,}\\s*$")

fun parseBlocks(src: String): List<Block> {
    val lines = src.lines(); val out = mutableListOf<Block>()
    val para = StringBuilder(); val quote = StringBuilder()
    fun flush() {
        if (para.isNotEmpty()) { out += Block.Para(para.toString().trim()); para.clear() }
        if (quote.isNotEmpty()) { out += Block.Quote(quote.toString().trim()); quote.clear() }
    }
    var i = 0
    while (i < lines.size) {
        val l = lines[i]
        when {
            l.trimStart().startsWith("```") -> {
                flush(); val code = mutableListOf<String>(); i++
                while (i < lines.size && !lines[i].trimStart().startsWith("```")) code += lines[i++]
                out += Block.Code(code.joinToString("\n"))
            }
            l.isBlank() -> flush()
            l.contains('|') && i + 1 < lines.size && tableSepRe.matches(lines[i + 1]) -> {
                flush()
                val head = cells(l)
                val align = cells(lines[i + 1]).map { c -> when { c.startsWith(":") && c.endsWith(":") -> TextAlign.Center; c.endsWith(":") -> TextAlign.End; else -> TextAlign.Start } }
                val rows = mutableListOf<List<String>>(); i += 2
                while (i < lines.size && lines[i].isNotBlank() && lines[i].contains('|')) rows += cells(lines[i++])
                i--
                out += Block.Table(head, align, rows)
            }
            ruleRe.matches(l) -> { flush(); out += Block.Rule }
            imageRe.matches(l) -> { flush(); val m = imageRe.find(l)!!; out += Block.Image(m.groupValues[1], m.groupValues[2].substringBefore(" \"").trim()) }
            headingRe.matches(l) -> { flush(); val m = headingRe.find(l)!!; out += Block.Heading(m.groupValues[1].length, m.groupValues[2].trim()) }
            l.trimStart().startsWith(">") -> {
                if (para.isNotEmpty()) flush()
                quote.append(l.trimStart().removePrefix(">").trim()).append('\n')
            }
            itemRe.matches(l) -> {
                flush(); val m = itemRe.find(l)!!
                val chk = m.groupValues[3].takeIf { it.isNotEmpty() }?.let { it != " " }
                val marker = if (m.groupValues[2][0].isDigit()) m.groupValues[2] else "•"
                out += Block.Item(m.groupValues[1].replace("\t", "    ").length, marker, m.groupValues[4], i, chk)
            }
            else -> { if (quote.isNotEmpty()) flush(); para.append(l.trim()).append('\n') }
        }
        i++
    }
    flush(); return numberItems(out)
}

/** Work out nesting depth from raw indents and (re)number ordered lists per level. */
private fun numberItems(blocks: List<Block>): List<Block> {
    val out = mutableListOf<Block>()
    val stack = ArrayDeque<Int>()             // raw indents of the open nesting levels
    val counters = HashMap<Int, Int>()        // depth -> last number used
    for (b in blocks) {
        if (b !is Block.Item) { stack.clear(); counters.clear(); out += b; continue }
        while (stack.isNotEmpty() && stack.last() > b.indent) stack.removeLast()
        if (stack.isEmpty() || stack.last() < b.indent) stack.addLast(b.indent)
        val depth = stack.size - 1
        counters.keys.filter { it > depth }.forEach { counters.remove(it) }
        val marker = if (b.marker == "•") { counters.remove(depth); "•" } else {
            val n = b.marker.dropLast(1).toIntOrNull() ?: 1
            val next = counters[depth]?.plus(1) ?: n
            counters[depth] = next
            "$next${b.marker.last()}"
        }
        out += b.copy(indent = depth, marker = marker)
    }
    return out
}

/** Flip the task checkbox on the given line of the source text. */
fun toggleTask(src: String, line: Int): String {
    val lines = src.lines().toMutableList()
    val l = lines.getOrNull(line) ?: return src
    lines[line] = when {
        l.contains("[ ]") -> l.replaceFirst("[ ]", "[x]")
        l.contains("[x]") -> l.replaceFirst("[x]", "[ ]")
        l.contains("[X]") -> l.replaceFirst("[X]", "[ ]")
        else -> l
    }
    return lines.joinToString("\n")
}

private class Inl(val code: Color, val link: Color, val nav: (String, Boolean) -> Unit)

private fun AnnotatedString.Builder.inline(s: String, st: Inl) {
    var i = 0
    fun closing(tok: String, from: Int) = s.indexOf(tok, from).takeIf { it > from }
    while (i < s.length) {
        val c = s[i]
        when {
            c == '\\' && i + 1 < s.length -> { append(s[i + 1]); i += 2 }
            c == '`' -> {
                val e = closing("`", i + 1)
                if (e == null) { append(c); i++ } else {
                    withStyle(SpanStyle(fontFamily = FontFamily.Monospace, background = st.code)) { append(s.substring(i + 1, e)) }; i = e + 1
                }
            }
            s.startsWith("**", i) || s.startsWith("__", i) -> {
                val t = s.substring(i, i + 2); val e = closing(t, i + 2)
                if (e == null) { append(c); i++ } else { withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { inline(s.substring(i + 2, e), st) }; i = e + 2 }
            }
            s.startsWith("~~", i) -> {
                val e = closing("~~", i + 2)
                if (e == null) { append(c); i++ } else { withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough)) { inline(s.substring(i + 2, e), st) }; i = e + 2 }
            }
            c == '*' -> {
                val e = closing("*", i + 1)
                if (e == null) { append(c); i++ } else { withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { inline(s.substring(i + 1, e), st) }; i = e + 1 }
            }
            c == '!' && s.startsWith("![", i) -> {
                val mid = s.indexOf("](", i); val end = if (mid > 0) s.indexOf(')', mid) else -1
                if (mid < 0 || end < 0) { append(c); i++ } else {
                    val alt = s.substring(i + 2, mid).ifBlank { "image" }
                    withLink(LinkAnnotation.Url(s.substring(mid + 2, end), TextLinkStyles(SpanStyle(color = st.link, textDecoration = TextDecoration.Underline)))) { append("🖼 $alt") }
                    i = end + 1
                }
            }
            s.startsWith("[[", i) && s.indexOf("]]", i + 2) > 0 -> {
                val end = s.indexOf("]]", i + 2)
                val inner = s.substring(i + 2, end); val target = inner.substringBefore('|').trim(); val label = inner.substringAfter('|', target).trim()
                withLink(LinkAnnotation.Clickable(target, TextLinkStyles(SpanStyle(color = st.link, textDecoration = TextDecoration.Underline))) { st.nav(target, true) }) { append(label) }
                i = end + 2
            }
            c == '[' -> {
                val mid = s.indexOf("](", i); val end = if (mid > 0) s.indexOf(')', mid) else -1
                if (mid < 0 || end < 0) { append(c); i++ } else {
                    val url = s.substring(mid + 2, end).substringBefore(" \"").trim()
                    val style = TextLinkStyles(SpanStyle(color = st.link, textDecoration = TextDecoration.Underline))
                    val external = url.contains("://") || url.startsWith("mailto:") || url.startsWith("tel:")
                    val link = if (external) LinkAnnotation.Url(url, style) else LinkAnnotation.Clickable(url, style) { st.nav(url, false) }
                    val file = !external && isFileLink(url)
                    withLink(link) { if (file) append("📎 "); inline(s.substring(i + 1, mid), st) }
                    i = end + 1
                }
            }
            s.startsWith("http://", i) || s.startsWith("https://", i) -> {
                var e = i; while (e < s.length && !s[e].isWhitespace()) e++
                val url = s.substring(i, e).trimEnd('.', ',', ')', ';')
                withLink(LinkAnnotation.Url(url, TextLinkStyles(SpanStyle(color = st.link, textDecoration = TextDecoration.Underline)))) { append(url) }
                i += url.length
            }
            else -> { append(c); i++ }
        }
    }
}

@Composable
fun MarkdownView(text: String, folder: String, onToggleTask: (Int) -> Unit, onOpenNote: (String, Boolean) -> Unit, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme; val ty = MaterialTheme.typography
    val st = Inl(cs.surfaceVariant, cs.primary, onOpenNote)
    fun md(s: String) = buildAnnotatedString { inline(s, st) }
    SelectionContainer { Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        parseBlocks(text).forEach { b ->
            when (b) {
                is Block.Heading -> Column(Modifier.padding(top = if (b.level <= 2) 8.dp else 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(md(b.text), style = when (b.level) { 1 -> ty.headlineMedium; 2 -> ty.titleLarge; 3 -> ty.titleMedium; else -> ty.titleSmall }.copy(fontWeight = FontWeight.Bold))
                    if (b.level <= 2) HorizontalDivider(color = cs.outlineVariant)
                }
                is Block.Table -> {
                    val n = b.header.size; val scroll = n > 3
                    val all = listOf(b.header) + b.rows
                    Column(Modifier.then(if (scroll) Modifier.horizontalScroll(rememberScrollState()) else Modifier.fillMaxWidth())
                        .border(1.dp, cs.outlineVariant, RoundedCornerShape(8.dp))) {
                        all.forEachIndexed { ri, row ->
                            Row(Modifier.then(if (ri == 0) Modifier.background(cs.surfaceVariant) else Modifier).height(IntrinsicSize.Min)) {
                                for (ci in 0 until n) Text(md(row.getOrElse(ci) { "" }),
                                    Modifier.then(if (scroll) Modifier.width(140.dp) else Modifier.weight(1f)).padding(8.dp),
                                    style = ty.bodyMedium.copy(fontWeight = if (ri == 0) FontWeight.Bold else null), textAlign = b.align.getOrElse(ci) { TextAlign.Start })
                            }
                            if (ri < all.lastIndex) HorizontalDivider(color = cs.outlineVariant)
                        }
                    }
                }
                is Block.Para -> Text(md(b.text), style = ty.bodyLarge)
                is Block.Image -> MdImage(b.alt, b.src, folder)
                is Block.Quote -> Row(Modifier.height(IntrinsicSize.Min)) {
                    Box(Modifier.width(4.dp).fillMaxHeight().background(cs.primary, RoundedCornerShape(2.dp)))
                    Text(md(b.text), Modifier.padding(start = 12.dp), style = ty.bodyLarge.copy(fontStyle = FontStyle.Italic), color = cs.onSurfaceVariant)
                }
                is Block.Code -> Text(b.text, Modifier.fillMaxWidth().background(cs.surfaceVariant, RoundedCornerShape(8.dp)).horizontalScroll(rememberScrollState()).padding(12.dp),
                    style = ty.bodyMedium.copy(fontFamily = FontFamily.Monospace, fontSize = 13.sp))
                Block.Rule -> HorizontalDivider(Modifier.padding(vertical = 4.dp))
                is Block.Item -> Row(Modifier.padding(start = (b.indent * 16).dp), verticalAlignment = Alignment.Top) {
                    if (b.checked != null) Checkbox(b.checked, { onToggleTask(b.line) }, Modifier.size(24.dp))
                    else Text(b.marker, Modifier.widthIn(min = 24.dp).padding(end = 4.dp), style = ty.bodyLarge)
                    Text(md(b.text), Modifier.padding(start = if (b.checked != null) 8.dp else 0.dp),
                        style = ty.bodyLarge.copy(textDecoration = if (b.checked == true) TextDecoration.LineThrough else null),
                        color = if (b.checked == true) cs.outline else Color.Unspecified)
                }
            }
        }
    } }
}
