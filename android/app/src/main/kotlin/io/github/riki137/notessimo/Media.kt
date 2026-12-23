package io.github.riki137.notessimo

import android.app.DownloadManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.OpenableColumns
import android.util.Base64
import android.util.LruCache
import android.webkit.MimeTypeMap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.content.FileProvider
import androidx.core.graphics.scale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import okio.buffer
import okio.sink
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.UUID
import kotlin.math.max
import kotlin.math.roundToInt

private const val THUMB = 960

/** Copies a picked, pasted or shared file into the outbox and makes its thumbnail. Null if it can't be read. */
suspend fun prepare(context: Context, uri: Uri): FileInfo? = withContext(Dispatchers.IO) {
    val resolver = context.contentResolver
    val id = UUID.randomUUID().toString()
    val original = Repo.original(id)
    try {
        resolver.openInputStream(uri)!!.use { from -> original.outputStream().use(from::copyTo) }
    } catch (_: Exception) {
        original.delete()
        return@withContext null
    }
    val shown = runCatching {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/')
    val types = MimeTypeMap.getSingleton()
    val extension = shown?.substringAfterLast('.', "")?.lowercase().orEmpty()
    val mime = resolver.getType(uri)?.takeIf { it != "application/octet-stream" && '*' !in it }
        ?: types.getMimeTypeFromExtension(extension) ?: "application/octet-stream"
    val name = when {
        shown.isNullOrBlank() -> "file.${types.getExtensionFromMimeType(mime) ?: "bin"}"
        extension.isEmpty() -> types.getExtensionFromMimeType(mime)?.let { "$shown.$it" } ?: shown
        else -> shown
    }
    val info = FileInfo(id, name, mime, original.length())
    try {
        when {
            mime == "image/svg+xml" -> info
            mime.startsWith("image/") -> picture(info, original)
            mime.startsWith("video/") -> video(info, original)
            else -> info
        }
    } catch (_: Exception) {
        info // this phone can't show it, but it is still saved, as a plain file
    }
}

private fun picture(info: FileInfo, file: File): FileInfo {
    var width = 0
    var height = 0
    val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, header, _ ->
        width = header.size.width
        height = header.size.height
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        val scale = minOf(1f, THUMB.toFloat() / max(width, height))
        decoder.setTargetSize(max(1, (width * scale).roundToInt()), max(1, (height * scale).roundToInt()))
    }
    // GIF and WebP are shown as they are, so that animations keep moving.
    val keep = info.mime != "image/gif" && info.mime != "image/webp"
    return thumbnail(info.copy(width = width, height = height), bitmap, keep)
}

private fun video(info: FileInfo, file: File): FileInfo = MediaMetadataRetriever().run {
    try {
        setDataSource(file.path)
        val seconds = extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.div(1000.0)
        val frame = getFrameAtTime(100_000) ?: return info
        val scale = minOf(1f, THUMB.toFloat() / max(frame.width, frame.height))
        val small = frame.scale((frame.width * scale).roundToInt(), (frame.height * scale).roundToInt())
        thumbnail(info.copy(width = frame.width, height = frame.height, duration = seconds), small, true)
    } finally {
        release()
    }
}

private fun thumbnail(info: FileInfo, bitmap: Bitmap, keep: Boolean): FileInfo {
    val s = minOf(1f, 100f / max(bitmap.width, bitmap.height))
    val tiny = bitmap.scale(max(1, (bitmap.width * s).toInt()), max(1, (bitmap.height * s).toInt()))
    val pixels = IntArray(tiny.width * tiny.height).also { tiny.getPixels(it, 0, tiny.width, 0, 0, tiny.width, tiny.height) }
    val hash = Base64.encodeToString(ThumbHash.encode(tiny.width, tiny.height, pixels), Base64.NO_WRAP)
    val file = Repo.thumbnail(info.id)
    if (keep) {
        @Suppress("DEPRECATION")
        val format = if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.WEBP
        file.outputStream().use { bitmap.compress(format, 80, it) }
        if (!info.isVideo && file.length() > info.size) file.delete()
    }
    return info.copy(thumbhash = hash, has_thumb = file.exists())
}

private val blurs = LruCache<String, ImageBitmap>(200)

/** The tiny blurred preview that fills the space until the picture arrives. */
fun blur(hash: String?): ImageBitmap? {
    hash ?: return null
    blurs[hash]?.let { return it }
    return runCatching {
        val i = ThumbHash.decode(Base64.decode(hash, Base64.DEFAULT))
        Bitmap.createBitmap(i.argb, i.width, i.height, Bitmap.Config.ARGB_8888).asImageBitmap()
    }.getOrNull()?.also { blurs.put(hash, it) }
}

/** Fetches the file if needed and opens it in another app. An APK goes to the system installer. False if nothing can open it. */
suspend fun openFile(context: Context, f: FileInfo): Boolean {
    val dir = File(context.cacheDir, "opened/${f.id}").apply { mkdirs() }
    val file = File(dir, f.name.replace('/', '_'))
    if (file.length() != f.size) {
        val partial = File(dir, ".partial")
        try {
            Repo.report(f.id, 0f)
            Repo.api.http.newCall(Request.Builder().url(Repo.api.file(f)).build()).run { r ->
                val from = r.checked().body.source()
                partial.sink().buffer().use { to ->
                    var done = 0L
                    while (true) {
                        val n = from.read(to.buffer, 64 * 1024)
                        if (n < 0) break
                        to.emitCompleteSegments()
                        done += n
                        Repo.report(f.id, done.toFloat() / max(1, f.size))
                    }
                }
            }
            if (!partial.renameTo(file)) throw IOException("rename failed")
        } finally {
            Repo.report(f.id, null)
        }
    }
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
    val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, f.mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    return try {
        context.startActivity(view)
        true
    } catch (_: ActivityNotFoundException) {
        false
    }
}

/** Into the Downloads folder, with the system's own progress notification. */
fun saveFile(context: Context, f: FileInfo) {
    val request = DownloadManager.Request(Uri.parse(Repo.api.openUrl(f)))
        .setTitle(f.name)
        .setMimeType(f.mime)
        .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
        .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, f.name.replace('/', '_'))
    context.getSystemService(DownloadManager::class.java).enqueue(request)
}

fun formatSize(bytes: Long): String {
    val units = listOf("B", "KB", "MB", "GB", "TB")
    var n = bytes.toDouble()
    var i = 0
    while (n >= 1024 && i < units.lastIndex) {
        n /= 1024
        i++
    }
    return if (n < 10 && i > 0) String.format(Locale.getDefault(), "%.1f %s", n, units[i]) else "${n.roundToInt()} ${units[i]}"
}

fun formatDuration(seconds: Double): String {
    val s = seconds.roundToInt()
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}
