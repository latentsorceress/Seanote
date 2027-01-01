package org.seanotes.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Resolve [target] (relative to [folder], or rooted at the sync root if it starts with "/") to a
 * normalised path relative to the sync root. Returns null if it would escape the root.
 */
fun resolveRel(folder: String, target: String): String? {
    val parts = ArrayDeque<String>()
    if (!target.startsWith("/")) folder.split('/').filter { it.isNotEmpty() }.forEach { parts.addLast(it) }
    for (seg in target.split('/')) when (seg) {
        "", "." -> {}
        ".." -> if (parts.isEmpty()) return null else parts.removeLast()
        else -> parts.addLast(seg)
    }
    return parts.joinToString("/").ifEmpty { null }
}

/** Loads images for the preview: http(s) URLs, or paths inside the synced Seafile location (with the user's token). */
object Images {
    private val mem = object : LruCache<String, Bitmap>(48 * 1024 * 1024) { override fun sizeOf(key: String, value: Bitmap) = value.byteCount }
    private const val MAX_W = 1600
    private const val TTL_MS = 24 * 3600 * 1000L

    suspend fun load(ctx: Context, src: String, folder: String): Bitmap? = withContext(Dispatchers.IO) {
        try {
            val prefs = Prefs(ctx)
            val api = SeafileApi(prefs.server, prefs.token)
            val key: String; val fetch: () -> ByteArray
            if (src.startsWith("http://") || src.startsWith("https://")) {
                key = "u:$src"; fetch = { api.fetchBytes(src) }
            } else {
                if (!prefs.configured) return@withContext null
                val rel = resolveRel(folder, android.net.Uri.decode(src.substringBefore('#').substringBefore('?'))) ?: return@withContext null
                val base = prefs.folder.trim().trim('/').let { if (it.isEmpty()) "" else "/$it" }
                val path = "$base/$rel"
                key = "r:${prefs.repoId}:$path"; fetch = { api.downloadBytes(prefs.repoId, path) }
            }
            mem.get(key)?.let { return@withContext it }
            val disk = File(File(ctx.cacheDir, "img").apply { mkdirs() }, sha1(key))
            val bytes = if (disk.isFile && System.currentTimeMillis() - disk.lastModified() < TTL_MS) disk.readBytes()
                        else fetch().also { disk.writeBytes(it) }
            decode(bytes)?.also { mem.put(key, it) }
        } catch (e: Exception) { null }
    }

    private fun decode(b: ByteArray): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(b, 0, b.size, o)
        var sample = 1; while (o.outWidth / sample > MAX_W) sample *= 2
        val bmp = BitmapFactory.decodeByteArray(b, 0, b.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        val degrees = try {
            when (android.media.ExifInterface(java.io.ByteArrayInputStream(b)).getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1)) {
                3 -> 180f; 6 -> 90f; 8 -> 270f; else -> 0f
            }
        } catch (e: Exception) { 0f }
        if (degrees == 0f) return bmp
        return Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, android.graphics.Matrix().apply { postRotate(degrees) }, true)
    }
}

@Composable
fun MdImage(alt: String, src: String, folder: String) {
    val ctx = LocalContext.current.applicationContext
    val res = produceState<Any?>(null, src, folder) { value = Images.load(ctx, src, folder)?.asImageBitmap() ?: false }.value
    val cs = MaterialTheme.colorScheme
    when (res) {
        null -> Box(Modifier.fillMaxWidth().height(120.dp).background(cs.surfaceVariant, RoundedCornerShape(8.dp)), Alignment.Center) {
            CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
        }
        is ImageBitmap -> Image(res, alt.ifBlank { null }, Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)), contentScale = ContentScale.FillWidth)
        else -> Text("🖼 ${alt.ifBlank { "image" }} — couldn't load", color = cs.error, style = MaterialTheme.typography.bodySmall)
    }
}

class PreparedImage(val bytes: ByteArray, val ext: String, val mime: String)

/** Turns a picked image into upload bytes: PNG/GIF/WebP are kept as-is; photos are made upright, capped at 2560px and saved as JPEG. */
object ImagePrep {
    private const val MAX_SIDE = 2560

    fun prepare(ctx: Context, uri: android.net.Uri): PreparedImage {
        val cr = ctx.contentResolver
        val mime = cr.getType(uri) ?: "image/jpeg"
        val raw = cr.openInputStream(uri)?.use { it.readBytes() } ?: throw java.io.IOException("Couldn't read the image")
        when (mime) {
            "image/png" -> return PreparedImage(raw, "png", mime)
            "image/gif" -> return PreparedImage(raw, "gif", mime)
            "image/webp" -> return PreparedImage(raw, "webp", mime)
        }
        if (android.os.Build.VERSION.SDK_INT < 28) return PreparedImage(raw, "jpg", "image/jpeg")
        val bmp = android.graphics.ImageDecoder.decodeBitmap(android.graphics.ImageDecoder.createSource(java.nio.ByteBuffer.wrap(raw))) { dec, info, _ ->
            val longest = maxOf(info.size.width, info.size.height)
            if (longest > MAX_SIDE) {
                val f = MAX_SIDE.toFloat() / longest
                dec.setTargetSize((info.size.width * f).toInt().coerceAtLeast(1), (info.size.height * f).toInt().coerceAtLeast(1))
            }
            dec.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE   // ImageDecoder applies EXIF rotation itself
        }
        val out = java.io.ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 90, out)
        return PreparedImage(out.toByteArray(), "jpg", "image/jpeg")
    }
}
