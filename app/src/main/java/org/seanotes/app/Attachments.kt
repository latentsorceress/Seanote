package org.seanotes.app

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** True for link targets that point at a file rather than a note: a path whose last segment has an extension other than .md. */
fun isFileLink(target: String): Boolean {
    if (target.contains("://") || target.startsWith("mailto:") || target.startsWith("tel:") || target.startsWith("#")) return false
    val last = target.substringBefore('#').substringBefore('?').substringAfterLast('/')
    return last.contains('.') && !last.endsWith(".md", ignoreCase = true)
}

object Attachments {
    private fun displayName(cr: ContentResolver, uri: Uri): String? = try {
        cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    } catch (e: Exception) { null }

    private fun fileLength(cr: ContentResolver, uri: Uri): Long = try {
        cr.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
    } catch (e: Exception) { -1L }

    private fun cleanName(raw: String): String =
        raw.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").trim().trim('.').ifEmpty { "file" }.take(120)

    private fun uniqueName(name: String, taken: Set<String>): String {
        if (name !in taken) return name
        val stem = name.substringBeforeLast('.', name); val ext = name.substringAfterLast('.', "").let { if (it.isEmpty()) "" else ".$it" }
        var n = 2
        while ("$stem ($n)$ext" in taken) n++
        return "$stem ($n)$ext"
    }

    private fun encodePath(name: String) = Uri.encode(name).replace("(", "%28").replace(")", "%29")

    /**
     * Uploads any picked/shared file into `<location>/attachments/` on Seafile and returns its name plus the Markdown to insert,
     * with a path relative to a note that is [depth] folders deep. Images are resized and embedded (`![](…)`);
     * every other type keeps its own name and is inserted as a link (`[name](…)`).
     */
    fun upload(ctx: Context, prefs: Prefs, ws: Workspace, uri: Uri, depth: Int): Pair<String, String> {
        val cr = ctx.contentResolver
        val mime = cr.getType(uri) ?: "application/octet-stream"
        val api = SeafileApi(prefs.server, prefs.token)
        val base = ws.folder.trim().trim('/').let { if (it.isEmpty()) "" else "/$it" }
        val dir = "$base/attachments"
        var cur = ""
        for (seg in dir.split('/').filter { it.isNotEmpty() }) {
            cur += "/$seg"
            if (api.listDir(ws.repoId, cur) == null) api.mkdir(ws.repoId, cur)
        }
        val up = "../".repeat(depth) + "attachments/"

        if (mime.startsWith("image/")) {
            val img = ImagePrep.prepare(ctx, uri)
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmssSSS", Locale.US).format(Date())
            val name = "img-$stamp-${(System.nanoTime() % 1000).toInt().let { if (it < 0) -it else it }}.${img.ext}"
            api.uploadBytes(ws.repoId, dir, name, img.bytes, img.mime)
            return name to "![]($up$name)"
        }

        val taken = api.listDir(ws.repoId, dir)?.map { it.name }?.toSet() ?: emptySet()
        val name = uniqueName(cleanName(displayName(cr, uri) ?: "file"), taken)
        val length = fileLength(cr, uri)
        api.uploadStream(ws.repoId, dir, name, mime, length) { cr.openInputStream(uri) ?: throw IOException("Couldn't read the file") }
        return name to "[${name.replace('[', '(').replace(']', ')')}]($up${encodePath(name)})"
    }
}

private val linkTargetRe = Regex("\\]\\(\\s*<?([^)\\s>]+)>?(?:\\s+\"[^\"]*\")?\\s*\\)")

/** Paths (relative to the sync root, e.g. "attachments/report.pdf") of every attachment a note links to or embeds. */
fun attachmentRefs(noteId: String, text: String): Set<String> {
    val folder = noteId.substringBeforeLast('/', "")
    return linkTargetRe.findAll(text).mapNotNull { m ->
        val t = m.groupValues[1]
        if (t.contains("://") || t.startsWith("mailto:") || t.startsWith("tel:") || t.startsWith("#")) null
        else resolveRel(folder, Uri.decode(t.substringBefore('#').substringBefore('?')))?.takeIf { it.startsWith("attachments/") }
    }.toSet()
}

/** Where a downloaded copy of a remote file is cached (cleared whenever the file is deleted, since names can be reused). */
fun cacheDirFor(ctx: Context, repoId: String, remotePath: String): java.io.File =
    java.io.File(ctx.cacheDir, "attach/" + sha1(repoId + remotePath).take(12))

fun humanSize(b: Long): String = when {
    b < 1024 -> "$b B"
    b < 1024 * 1024 -> "%.0f KB".format(b / 1024.0)
    b < 1024L * 1024 * 1024 -> "%.1f MB".format(b / 1048576.0)
    else -> "%.2f GB".format(b / 1073741824.0)
}
