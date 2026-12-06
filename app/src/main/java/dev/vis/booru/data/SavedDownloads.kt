package dev.vis.booru.data

import android.app.DownloadManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import kotlinx.serialization.Serializable
import java.io.File
import java.util.concurrent.Executors

/** A download in flight: what to call it and what to write into it once it lands. */
@Serializable
data class PendingDownload(
    val name: String,
    val tags: List<String>,
    val artists: List<String>,
    val postUrl: String?,
    /** Where the file came from, to fetch it again through the app if the system download got something else. */
    val url: String? = null,
)

/**
 * Downloads land in the app's own folder first (where the app may edit them), get the post's
 * tags written in, and are then moved to Downloads/Expressive Booru through MediaStore.
 */
object SavedDownloads {
    const val FOLDER = "Expressive Booru"
    private const val PREFS = "pending_downloads"
    private const val CHANNEL = "saved"
    private const val MAX_TAGGED_BYTES = 80L * 1024 * 1024

    private val worker = Executors.newSingleThreadExecutor()

    fun incomingDir(context: Context): File? = context.getExternalFilesDir("incoming")

    fun remember(context: Context, id: Long, p: PendingDownload) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(id.toString(), AppJson.encodeToString(PendingDownload.serializer(), p)).apply()
    }

    private fun take(context: Context, id: Long): PendingDownload? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val raw = prefs.getString(id.toString(), null) ?: return null
        prefs.edit().remove(id.toString()).apply()
        return runCatching { AppJson.decodeFromString(PendingDownload.serializer(), raw) }.getOrNull()
    }

    /** Finishes downloads whose completion broadcast was missed (e.g. the app was force-stopped). */
    fun sweep(context: Context) {
        val app = context.applicationContext
        worker.execute {
            // Half-finished files from in-app downloads that were cut short (the app was killed).
            if (!PrivateDownloads.busy) runCatching {
                incomingDir(app)?.listFiles { f -> f.name.startsWith(PrivateDownloads.PREFIX) }?.forEach { it.delete() }
            }
            val ids = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).all.keys.mapNotNull { it.toLongOrNull() }
            if (ids.isEmpty()) return@execute
            val dm = app.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            val finished = dm.query(DownloadManager.Query().setFilterById(*ids.toLongArray())).use { c ->
                buildMap {
                    while (c.moveToNext()) put(c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_ID)), c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)))
                }
            }
            for (id in ids) {
                val status = finished[id]
                // Gone from the download manager entirely, or done: either way it's time to settle it.
                if (status == null || status == DownloadManager.STATUS_SUCCESSFUL || status == DownloadManager.STATUS_FAILED) {
                    runCatching { finish(app, id) }
                }
            }
        }
    }

    fun onComplete(context: Context, id: Long, done: () -> Unit) {
        val app = context.applicationContext
        worker.execute {
            try { finish(app, id) } catch (_: Exception) { } finally { done() }
        }
    }

    private fun finish(context: Context, id: Long) {
        val pending = take(context, id) ?: return // not ours, or a download from an older version
        val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val (status, local) = dm.query(DownloadManager.Query().setFilterById(id)).use { c ->
            if (!c.moveToFirst()) return
            c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)) to c.getString(c.getColumnIndexOrThrow(DownloadManager.COLUMN_LOCAL_URI))
        }
        val downloaded = local?.let { Uri.parse(it).path }?.let(::File)
            ?.takeIf { status == DownloadManager.STATUS_SUCCESSFUL && it.exists() }
        // The system downloader sends its own headers and no cookies; some sites answer that with an
        // error or hotlink page (saved as a "corrupted" image) or refuse it. Fetch it again the way the
        // app loads images, which works wherever the post shows in the app.
        val file = downloaded?.takeIf { !MediaSniffer.isPage(it) }
            ?: pending.url?.let { refetch(context, it) }
        if (file == null) {
            dm.remove(id)
            notifyFailed(context, id, pending.name)
            return
        }
        // The file's real type decides the extension (a ".jpg" that is really a PNG or WebP won't open everywhere).
        val name = MediaSniffer.ext(file)?.let { real -> MediaSniffer.withExt(pending.name, real) } ?: pending.name
        if (file != downloaded) dm.remove(id)
        finishFile(context, id, pending.copy(name = name), file)
        if (file != downloaded) file.delete()
    }

    /** Downloads [url] through the app's HTTP client into the incoming folder; null unless it is real media. */
    private fun refetch(context: Context, url: String): File? = runCatching {
        val dir = incomingDir(context) ?: return null
        val out = File(dir, "refetch_${System.nanoTime()}")
        dev.vis.booru.Graph.api.client.newCall(okhttp3.Request.Builder().url(url).build()).execute().use { r ->
            if (!r.isSuccessful) return null
            out.outputStream().use { o -> r.body!!.byteStream().copyTo(o) }
        }
        if (!MediaSniffer.isPage(out)) out else { out.delete(); null }
    }.getOrNull()

    private fun finishFile(context: Context, id: Long, pending: PendingDownload, file: File) {
        val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val (saved, mime) = store(context, pending, file)
        dm.remove(id) // drops the temporary copy and its notification
        if (saved != null) notifySaved(context, id, pending.name, saved, mime)
    }

    /**
     * Finishes a file the app downloaded itself ([PrivateDownloads]): tags it, moves it to Downloads
     * and says so. [file] is null, or not real media, when the download didn't work. Returns whether it was saved.
     */
    fun settle(context: Context, id: Long, pending: PendingDownload, file: File?): Boolean {
        val real = file?.takeIf { it.exists() && !MediaSniffer.isPage(it) }
        if (real == null) {
            notifyFailed(context, id, pending.name)
            return false
        }
        val name = MediaSniffer.ext(real)?.let { MediaSniffer.withExt(pending.name, it) } ?: pending.name
        return try {
            val (saved, mime) = store(context, pending.copy(name = name), real)
            if (saved != null) notifySaved(context, id, name, saved, mime)
            true
        } catch (e: Exception) {
            notifyFailed(context, id, pending.name)
            false
        }
    }

    /** Writes the post's tags into [file] where the format allows and publishes it; returns its URI and type. */
    private fun store(context: Context, pending: PendingDownload, file: File): Pair<Uri?, String> {
        val ext = pending.name.substringAfterLast('.', "").lowercase()
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
        val tagged = if (ext in TAGGABLE && file.length() <= MAX_TAGGED_BYTES) {
            MetadataWriter.write(file.readBytes(), ImageMeta(pending.tags, pending.artists, pending.postUrl))
        } else null

        val saved = publish(context, pending.name, mime) { out ->
            if (tagged != null) out.write(tagged) else file.inputStream().use { it.copyTo(out) }
        }
        return saved to mime
    }

    /** Writes into Downloads/Expressive Booru; returns a content URI to open it, when there is one. */
    private fun publish(context: Context, name: String, mime: String, write: (java.io.OutputStream) -> Unit): Uri? {
        if (Build.VERSION.SDK_INT >= 29) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, mime)
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$FOLDER")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
            try {
                resolver.openOutputStream(uri)!!.use(write)
                resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
            } catch (e: Exception) {
                resolver.delete(uri, null, null)
                throw e
            }
            return uri
        }
        // Android 8–9: plain file in the public Downloads folder (needs storage permission, asked on first download).
        val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), FOLDER).apply { mkdirs() }
        var target = File(dir, name)
        var n = 1
        while (target.exists()) target = File(dir, "${name.substringBeforeLast('.')} ($n).${name.substringAfterLast('.')}").also { n++ }
        target.outputStream().use(write)
        MediaScannerConnection.scanFile(context, arrayOf(target.path), null, null)
        return null
    }

    private fun notifySaved(context: Context, id: Long, name: String, uri: Uri, mime: String) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val nm = context.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Saved downloads", NotificationManager.IMPORTANCE_LOW))
        }
        val open = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        val tap = PendingIntent.getActivity(context, id.toInt(), open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("Saved to Downloads")
            .setContentText(name)
            .setContentIntent(tap)
            .setAutoCancel(true)
            .setGroup("saved")
            .build()
        runCatching { NotificationManagerCompat.from(context).notify(id.toInt(), n) }
    }

    private fun notifyFailed(context: Context, id: Long, name: String) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val nm = context.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Saved downloads", NotificationManager.IMPORTANCE_LOW))
        }
        val n = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentTitle("Download failed")
            .setContentText("$name: the site didn't send the file")
            .setAutoCancel(true)
            .setGroup("saved")
            .build()
        runCatching { NotificationManagerCompat.from(context).notify(id.toInt(), n) }
    }

    private val TAGGABLE = setOf("jpg", "jpeg", "png", "webp")
}

/** Tells media apart from error pages by the file's first bytes, and names its real type. */
object MediaSniffer {
    /** Empty, or an HTML / JSON / text answer (an error, sign-in or hotlink page) instead of a file. */
    fun isPage(file: File): Boolean = runCatching {
        if (file.length() == 0L) return true
        val head = ByteArray(512)
        val n = file.inputStream().use { it.read(head) }
        isPage(head.copyOf(maxOf(n, 0)))
    }.getOrDefault(true)

    fun isPage(b: ByteArray): Boolean {
        if (b.isEmpty()) return true
        if (ext(b) != null) return false
        // Skip a UTF-8 byte order mark (EF BB BF, read here as three Latin-1 characters) and whitespace.
        val text = String(b, Charsets.ISO_8859_1).trimStart { it == '\u00EF' || it == '\u00BB' || it == '\u00BF' || it.isWhitespace() }
        if ("<svg" in text.take(512)) return false // an SVG image is XML too
        return text.startsWith("<") || text.startsWith("{") || text.startsWith("[")
    }

    fun ext(file: File): String? = runCatching {
        val head = ByteArray(32)
        val n = file.inputStream().use { it.read(head) }
        if (n < 12) null else ext(head)
    }.getOrNull()

    fun ext(b: ByteArray): String? {
        fun ascii(at: Int, len: Int) = if (b.size >= at + len) String(b, at, len, Charsets.ISO_8859_1) else ""
        fun u(i: Int) = b[i].toInt() and 0xFF
        return when {
            b.size < 12 -> null
            u(0) == 0xFF && u(1) == 0xD8 && u(2) == 0xFF -> "jpg"
            u(0) == 0x89 && ascii(1, 3) == "PNG" -> "png"
            ascii(0, 4) == "GIF8" -> "gif"
            ascii(0, 4) == "RIFF" && ascii(8, 4) == "WEBP" -> "webp"
            u(0) == 0x1A && u(1) == 0x45 && u(2) == 0xDF && u(3) == 0xA3 -> "webm"
            ascii(4, 4) == "ftyp" -> when (ascii(8, 4)) {
                "avif", "avis" -> "avif"
                "heic", "heix", "mif1", "msf1" -> "heic"
                "qt  " -> "mov"
                else -> "mp4"
            }
            ascii(0, 4) == "OggS" -> "ogg"
            ascii(0, 3) == "ID3" || (u(0) == 0xFF && (u(1) and 0xE0) == 0xE0) -> "mp3"
            u(0) == 0x46 && u(1) == 0x57 && u(2) == 0x53 || ascii(0, 3) == "CWS" || ascii(0, 3) == "ZWS" -> "swf"
            ascii(0, 2) == "BM" -> "bmp"
            u(0) == 0x50 && u(1) == 0x4B && u(2) == 0x03 && u(3) == 0x04 -> "zip"
            else -> null
        }
    }

    /** [name] with the extension of its real type; "jpeg" and "jpg", "mkv" and "webm" count as the same. */
    fun withExt(name: String, real: String): String {
        val current = name.substringAfterLast('.', "").lowercase()
        val same = current == real || (current == "jpeg" && real == "jpg") || (current == "mkv" && real == "webm") || (current == "m4v" && real == "mp4")
        return if (same) name else name.substringBeforeLast('.', name) + "." + real
    }
}

/** Called by the system download manager when one of our downloads finishes (or fails). */
class DownloadCompleteReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != DownloadManager.ACTION_DOWNLOAD_COMPLETE) return
        val id = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1)
        if (id < 0) return
        val result = goAsync()
        SavedDownloads.onComplete(context, id) { result.finish() }
    }
}
