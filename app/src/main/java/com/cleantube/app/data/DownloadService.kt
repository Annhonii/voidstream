package com.cleantube.app.data

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.cleantube.app.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Keeps downloads alive while the app is in the background.
 * Runs up to [Store.maxConcurrentDownloads] downloads in parallel, showing one live summary
 * notification and a separate "finished" / "failed" notification for every download.
 */
class DownloadService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lock = Any()
    private val notifyLock = Any()
    private var activeCount = 0
    private var lastStartId = 0
    private var destroyed = false
    private var lastNotify = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    private fun hasActiveWorkers(): Boolean = synchronized(lock) { activeCount > 0 }

    private fun runningSnapshot(): List<DownloadItem> =
        Downloads.items.toList().filter { it.status == DlStatus.RUNNING }.sortedBy { it.seq }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureChannels()

        if (intent?.action == ACTION_CANCEL) {
            val running = runningSnapshot()
            if (running.size > 1) {
                Downloads.cancelAll()
            } else {
                running.firstOrNull()?.let { Downloads.cancel(it) }
            }
            if (!hasActiveWorkers()) stopSelf(startId)
            return START_NOT_STICKY
        }

        if (intent?.action == ACTION_PAUSE) {
            val running = runningSnapshot()
            if (running.isNotEmpty()) {
                val allPaused = running.all { it.paused }
                running.forEach {
                    if (allPaused) Downloads.resume(it) else Downloads.pause(it)
                }
                notifyProgress(force = true)
            }
            if (!hasActiveWorkers()) stopSelf(startId)
            return START_NOT_STICKY
        }

        synchronized(lock) {
            lastStartId = startId
        }
        val running = runningSnapshot()
        val waiting = Downloads.items.toList().count { it.status == DlStatus.QUEUED }
        startAsForeground(buildProgress(running, waiting))
        dispatch()
        return START_NOT_STICKY
    }

    private fun dispatch() {
        var stopId = -1
        var startedAny = false
        synchronized(lock) {
            if (destroyed) return
            val limit = Graph.store.maxConcurrentDownloads.coerceIn(1, 10)
            while (activeCount < limit) {
                val next = Downloads.claimNext() ?: break
                activeCount++
                startedAny = true
                scope.launch {
                    try {
                        Downloads.run(applicationContext, next) { notifyProgress(force = false) }
                        postResult(next)
                    } finally {
                        synchronized(lock) { activeCount-- }
                        dispatch()
                        notifyProgress(force = true)
                    }
                }
            }
            if (activeCount == 0 && !Downloads.hasQueued()) {
                stopId = lastStartId
            }
        }
        if (stopId >= 0) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf(stopId)
        } else if (startedAny) {
            notifyProgress(force = true)
        }
    }

    private fun startAsForeground(n: Notification) {
        if (Build.VERSION.SDK_INT >= 29) {
            ServiceCompat.startForeground(this, NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_ID, n)
        }
    }

    private fun notifyProgress(force: Boolean = false) {
        val shouldPost = synchronized(notifyLock) {
            val now = System.currentTimeMillis()
            if (!force && now - lastNotify < 700) false else {
                lastNotify = now
                true
            }
        }
        if (!shouldPost) return
        val running = runningSnapshot()
        if (running.isEmpty() && !Downloads.hasQueued()) return
        val waiting = Downloads.items.toList().count { it.status == DlStatus.QUEUED }
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildProgress(running, waiting))
    }

    private fun openApp(): PendingIntent {
        val i = Intent(this, MainActivity::class.java)
            .putExtra(MainActivity.EXTRA_OPEN, MainActivity.OPEN_DOWNLOADS)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        return PendingIntent.getActivity(this, 0, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    /** "1:20 left  •  45%  •  12.3 MB of 27.1 MB  •  3.2 MB/s" */
    private fun progressText(item: DownloadItem): String {
        if (item.phase.isNotEmpty()) return item.phase
        val pct = (item.progress * 100).toInt()
        if (item.paused) {
            return listOf(
                "Paused", "$pct%",
                if (item.total > 0) "${formatBytes(item.bytes)} of ${formatBytes(item.total)}" else formatBytes(item.bytes)
            ).filter { it.isNotEmpty() }.joinToString("  •  ")
        }
        val eta = if (item.etaSec >= 0) "${formatEta(item.etaSec)} left" else "calculating time left…"
        // time left goes first: the collapsed notification cuts the line short, and that is the part people look for
        return listOf(
            eta,
            "$pct%",
            if (item.total > 0) "${formatBytes(item.bytes)} of ${formatBytes(item.total)}" else formatBytes(item.bytes),
            formatSpeed(item.speed)
        ).filter { it.isNotEmpty() }.joinToString("  •  ")
    }

    private fun buildProgress(running: List<DownloadItem>, waiting: Int): Notification {
        val cancel = PendingIntent.getService(
            this, 1, Intent(this, DownloadService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val pause = PendingIntent.getService(
            this, 2, Intent(this, DownloadService::class.java).setAction(ACTION_PAUSE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val b = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(openApp())
        if (waiting > 0) b.setSubText("$waiting more waiting")

        when {
            running.isEmpty() -> {
                b.setContentTitle("Starting download…")
                b.addAction(0, "Cancel", cancel)
                b.setProgress(100, 0, true)
            }
            running.size == 1 -> {
                val item = running.first()
                b.setContentTitle(item.title)
                if (item.phase.isEmpty()) b.addAction(0, if (item.paused) "Resume" else "Pause", pause)
                b.addAction(0, "Cancel", cancel)
                val text = progressText(item)
                b.setContentText(text)
                b.setStyle(NotificationCompat.BigTextStyle().bigText(text))
                val indeterminate = item.phase.isNotEmpty() || (item.progress <= 0f && !item.paused)
                b.setProgress(100, (item.progress * 100).toInt(), indeterminate)
            }
            else -> {
                val allPaused = running.all { it.paused }
                val anyPausable = running.any { it.phase.isEmpty() }
                val totalSpeed = running.filter { !it.paused && it.phase.isEmpty() }.sumOf { it.speed }
                val allTotalsKnown = running.all { it.total > 0 }
                val totalBytes = running.sumOf { it.bytes }
                val totalSize = if (allTotalsKnown) running.sumOf { it.total } else 0L
                val avgProgress = if (totalSize > 0) {
                    (totalBytes.toFloat() / totalSize).coerceIn(0f, 1f)
                } else {
                    running.map { it.progress }.average().toFloat().coerceIn(0f, 1f)
                }
                val pct = (avgProgress * 100).toInt()
                val etaSec = if (!allPaused && allTotalsKnown && totalSpeed > 1024) {
                    ((totalSize - totalBytes) / totalSpeed).coerceAtLeast(0)
                } else -1L

                b.setContentTitle(if (allPaused) "${running.size} downloads paused" else "Downloading ${running.size} videos")
                if (anyPausable) b.addAction(0, if (allPaused) "Resume all" else "Pause all", pause)
                b.addAction(0, "Cancel all", cancel)

                val summary = if (allPaused) {
                    listOf(
                        "Paused",
                        "$pct%",
                        if (totalSize > 0) "${formatBytes(totalBytes)} of ${formatBytes(totalSize)}" else formatBytes(totalBytes)
                    )
                } else {
                    listOf(
                        if (etaSec >= 0) "${formatEta(etaSec)} left" else "",
                        "$pct%",
                        if (totalSize > 0) "${formatBytes(totalBytes)} of ${formatBytes(totalSize)}" else formatBytes(totalBytes),
                        formatSpeed(totalSpeed)
                    )
                }.filter { it.isNotEmpty() }.joinToString("  •  ")

                val lines = running.take(5).map { d ->
                    val state = when {
                        d.phase.isNotEmpty() -> d.phase
                        d.paused -> "Paused • ${(d.progress * 100).toInt()}%"
                        d.progress > 0f -> "${(d.progress * 100).toInt()}%"
                        else -> "Starting…"
                    }
                    "${d.title} — $state"
                } + if (running.size > 5) listOf("…and ${running.size - 5} more") else emptyList()

                b.setContentText(summary)
                b.setStyle(NotificationCompat.BigTextStyle().bigText((listOf(summary) + lines).joinToString("\n")))
                val indeterminate = !allPaused && avgProgress <= 0f && running.all { it.phase.isNotEmpty() || it.progress <= 0f }
                b.setProgress(100, pct, indeterminate)
            }
        }
        return b.build()
    }

    /** A normal (swipe-away) notification when a download ends. */
    private fun postResult(item: DownloadItem) {
        val (title, text, icon) = when (item.status) {
            DlStatus.DONE -> Triple("Download finished", item.title, android.R.drawable.stat_sys_download_done)
            DlStatus.FAILED -> Triple("Download failed", "${item.title}\n${item.error}", android.R.drawable.stat_notify_error)
            else -> return // cancelled: nothing to announce
        }
        val n = NotificationCompat.Builder(this, CHANNEL_DONE)
            .setSmallIcon(icon)
            .setContentTitle(title)
            .setContentText(text.lineSequence().first())
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setContentIntent(openApp())
            .build()
        getSystemService(NotificationManager::class.java).notify(RESULT_BASE + (item.id.hashCode() and 0xFFFF), n)
    }

    private fun ensureChannels() {
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL) == null) {
                nm.createNotificationChannel(NotificationChannel(CHANNEL, "Download progress", NotificationManager.IMPORTANCE_LOW))
            }
            if (nm.getNotificationChannel(CHANNEL_DONE) == null) {
                nm.createNotificationChannel(NotificationChannel(CHANNEL_DONE, "Finished downloads", NotificationManager.IMPORTANCE_DEFAULT))
            }
        }
    }

    override fun onDestroy() {
        synchronized(lock) {
            destroyed = true
        }
        scope.cancel()
        super.onDestroy()
    }

    private companion object {
        const val CHANNEL = "downloads"
        const val CHANNEL_DONE = "downloads_done"
        const val NOTIF_ID = 42
        const val RESULT_BASE = 1000
        const val ACTION_CANCEL = "com.cleantube.app.CANCEL_DOWNLOAD"
        const val ACTION_PAUSE = "com.cleantube.app.PAUSE_DOWNLOAD"
    }
}
