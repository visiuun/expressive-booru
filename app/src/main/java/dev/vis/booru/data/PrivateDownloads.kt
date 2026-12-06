package dev.vis.booru.data

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import dev.vis.booru.Graph
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.CacheControl
import okhttp3.Call
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Downloads for private connections: the app fetches the file itself, over the same encrypted
 * connections as everything else, instead of handing the address to Android's download manager.
 * A foreground service ([PrivateDownloadService]) keeps the app alive while files are coming in.
 */
object PrivateDownloads {
    /** Temporary files start with this, so leftovers can be cleaned up. */
    const val PREFIX = "private_"

    data class Progress(val total: Int = 0, val done: Int = 0, val failed: Int = 0) {
        val active: Boolean get() = total > 0
    }

    private val pool = Executors.newFixedThreadPool(3)
    private val calls: MutableSet<Call> = ConcurrentHashMap.newKeySet()
    private val batch = AtomicInteger()
    private val ids = AtomicInteger((System.currentTimeMillis() % 1_000_000).toInt())

    private val _state = MutableStateFlow(Progress())
    val state: StateFlow<Progress> = _state.asStateFlow()

    val busy: Boolean get() = _state.value.active

    fun enqueue(context: Context, url: String, referer: String?, pending: PendingDownload) {
        val app = context.applicationContext
        val mine = batch.get()
        _state.update { it.copy(total = it.total + 1) }
        if (!PrivateDownloadService.running) PrivateDownloadService.start(app)
        pool.execute {
            if (mine != batch.get()) return@execute // stopped while waiting in line
            val file = fetch(app, url, referer, mine)
            if (mine != batch.get()) { file?.delete(); return@execute }
            // Above the system download manager's ids, which share the notification numbering.
            val saved = runCatching { SavedDownloads.settle(app, NOTIFICATION_BASE + ids.incrementAndGet().toLong(), pending, file) }.getOrDefault(false)
            file?.delete()
            _state.update { if (mine != batch.get()) it else it.copy(done = it.done + 1, failed = it.failed + if (saved) 0 else 1) }
            // "Download all" keeps adding files; the count restarts once it is over too.
            if (!BulkDownloader.running) settleIfIdle()
        }
    }

    /** Forgets the finished batch, which also lets the service stop. */
    fun settleIfIdle() {
        _state.update { if (it.active && it.done >= it.total) Progress() else it }
    }

    /** Stops every download that is waiting or running. */
    fun cancel() {
        batch.incrementAndGet()
        calls.forEach { it.cancel() }
        _state.value = Progress()
    }

    private fun fetch(context: Context, url: String, referer: String?, mine: Int): File? {
        val dir = SavedDownloads.incomingDir(context) ?: return null
        val out = File(dir, "$PREFIX${System.nanoTime()}")
        repeat(2) { attempt ->
            if (mine != batch.get()) return null
            val request = Request.Builder().url(url)
                // The file is kept as a download; a second copy in the HTTP cache would be waste.
                .cacheControl(CacheControl.Builder().noStore().build())
                .apply { if (referer != null) header("Referer", referer) }
                .build()
            val call = Graph.api.client.newCall(request)
            calls += call
            try {
                call.execute().use { r ->
                    if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
                    out.outputStream().use { o -> r.body!!.byteStream().copyTo(o, 64 * 1024) }
                }
                return out
            } catch (e: IOException) {
                out.delete()
                if (attempt == 0 && mine == batch.get()) runCatching { Thread.sleep(1500) }
            } finally {
                calls -= call
            }
        }
        return null
    }

    private const val NOTIFICATION_BASE = 1_000_000_000L
}

/** Shows download progress and keeps the app running until the queue is empty. */
class PrivateDownloadService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        scope.launch {
            PrivateDownloads.state.collect { p ->
                // Not before onStartCommand has shown the notification: Android treats a foreground
                // service that stops without ever showing one as a crash.
                if (!foreground) return@collect
                if (!p.active) finish()
                else runCatching { getSystemService(NotificationManager::class.java).notify(ID, notification(p)) }
            }
        }
    }

    private var foreground = false

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Android requires the notification within seconds of the start, whatever the start was for.
        try {
            ServiceCompat.startForeground(
                this, ID, notification(PrivateDownloads.state.value),
                if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0,
            )
            foreground = true
        } catch (e: Exception) {
            // Started from the background (Android 12+ refuses that): the downloads carry on without the service.
            finish()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_STOP) PrivateDownloads.cancel()
        if (!PrivateDownloads.state.value.active) finish()
        return START_NOT_STICKY
    }

    /** Android 15 stops data-sync services after six hours; go quietly rather than be killed for it. */
    override fun onTimeout(startId: Int, fgsType: Int) = finish()

    private fun finish() {
        running = false // a file queued from here on asks for the service again
        if (foreground) ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        foreground = false
        stopSelf()
    }

    override fun onDestroy() {
        running = false
        scope.cancel()
        super.onDestroy()
    }

    private fun notification(p: PrivateDownloads.Progress): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Downloads in progress", NotificationManager.IMPORTANCE_LOW))
        }
        val stop = PendingIntent.getService(
            this, 0, Intent(this, PrivateDownloadService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val left = (p.total - p.done).coerceAtLeast(0)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(if (p.total <= 1) "Downloading" else "Downloading ${p.total} files")
            .setContentText(if (p.total <= 1) "Over a private connection" else "$left left")
            .setProgress(p.total.coerceAtLeast(1), p.done, p.total <= 1)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(0, "Stop", stop)
            .build()
    }

    companion object {
        private const val ID = 41
        private const val CHANNEL = "downloading"
        private const val ACTION_STOP = "dev.vis.booru.STOP_DOWNLOADS"

        @Volatile var running = false
            private set

        /** Asks for the service once; "Download all" queues hundreds of files before it is even created. */
        fun start(context: Context) {
            running = true
            // Refused when the app is in the background (Android 12+): the downloads carry on without it.
            runCatching { ContextCompat.startForegroundService(context, Intent(context, PrivateDownloadService::class.java)) }
                .onFailure { running = false }
        }
    }
}
