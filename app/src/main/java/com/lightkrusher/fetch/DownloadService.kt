package com.lightkrusher.fetch

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.yausername.youtubedl_android.YoutubeDL
import java.io.File
import java.util.concurrent.CopyOnWriteArraySet

class DownloadService : Service() {

    interface Listener {
        fun onProgress(progress: Int, etaSeconds: Long, speedBytesPerSec: Long, stage: Int)
        fun onFinished(success: Boolean, path: String?, error: String?, canceled: Boolean)
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var notifManager: NotificationManager? = null
    private var worker: Thread? = null
    private var cachedIcon: Bitmap? = null

    @Volatile
    private var downloading = false
    @Volatile
    private var cancelRequested = false
    private var currentTitle = ""
    private var currentUrl = ""
    private var currentReferer: String? = null
    private var activeProcessId = ""
    private var lastNotifyTime = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        notifManager = getSystemService(NotificationManager::class.java)
        createChannels()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CANCEL -> cancelCurrent()
            ACTION_START -> {
                val url = intent.getStringExtra(EXTRA_URL).orEmpty()
                val title = intent.getStringExtra(EXTRA_TITLE).orEmpty()
                val mode = intent.getStringExtra(EXTRA_MODE) ?: Engine.MODE_VIDEO
                val quality = intent.getStringExtra(EXTRA_QUALITY) ?: Engine.QUALITY_BEST
                val referer = intent.getStringExtra(EXTRA_REFERER)
                if (url.isBlank() || downloading) {
                    if (!downloading) stopSelf()
                    return START_NOT_STICKY
                }
                startDownload(url, title, mode, quality, referer)
            }
            else -> stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun createChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = notifManager ?: return
        val progressChannel = NotificationChannel(
            CHANNEL_PROGRESS,
            getString(R.string.notif_channel_progress),
            NotificationManager.IMPORTANCE_LOW
        ).apply { setShowBadge(false) }
        val doneChannel = NotificationChannel(
            CHANNEL_DONE,
            getString(R.string.notif_channel_done),
            NotificationManager.IMPORTANCE_DEFAULT
        )
        nm.createNotificationChannel(progressChannel)
        nm.createNotificationChannel(doneChannel)
    }

    private fun startDownload(url: String, title: String, mode: String, quality: String, referer: String?) {
        downloading = true
        cancelRequested = false
        currentUrl = url
        currentReferer = referer
        currentTitle = title.ifBlank { url }
        activeProcessId = "fetch-" + System.currentTimeMillis()
        isRunning = true
        companionTitle = currentTitle
        lastNotifyTime = 0L

        val initial = buildProgressNotification(
            currentTitle,
            0,
            true,
            getString(R.string.notif_preparing)
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceCompat.startForeground(
                this,
                NOTIF_PROGRESS,
                initial,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            ServiceCompat.startForeground(this, NOTIF_PROGRESS, initial, 0)
        }

        worker = Thread { runDownload(mode, quality) }.apply {
            name = "fetch-download"
            start()
        }
    }

    private fun runDownload(mode: String, quality: String) {
        val startedAt = System.currentTimeMillis()
        try {
            Engine.ensureInit(applicationContext)
            if (cancelRequested) {
                finishCanceled()
                return
            }
            val outDir = Engine.outputDir(this)
            val request = Engine.buildDownloadRequest(currentUrl, outDir, mode, quality, currentReferer)
            var speed = 0L
            var lastStage = STAGE_PREPARING
            var postProcessing = false
            var totalStreams = 0
            var streamsDone = 0
            val response = YoutubeDL.getInstance().execute(request, activeProcessId) { progress, eta, line ->
                val now = System.currentTimeMillis()
                val pct = progress.toInt().coerceIn(0, 100)
                SPEED_REGEX.find(line)?.let { m ->
                    val value = m.groupValues[1].toDoubleOrNull() ?: 0.0
                    val unit = when (m.groupValues[2]) {
                        "KiB", "KB" -> 1024.0
                        "MiB", "MB" -> 1048576.0
                        else -> 1073741824.0
                    }
                    speed = (value * unit).toLong()
                }
                if (!postProcessing) {
                    FORMATS_REGEX.find(line)?.let { m ->
                        val spec = m.groupValues[1]
                        totalStreams = spec.split('+').count { it.isNotBlank() }
                    }
                    if (STREAM_DONE_REGEX.containsMatchIn(line)) {
                        streamsDone++
                        val expected = when {
                            totalStreams > 0 -> totalStreams
                            mode == Engine.MODE_AUDIO -> 1
                            else -> Int.MAX_VALUE
                        }
                        if (streamsDone >= expected) postProcessing = true
                    }
                    if (line.contains("[ExtractAudio]") ||
                        line.contains("[Merger]") ||
                        line.contains("[VideoConvertor]") ||
                        line.contains("[Fixup") ||
                        line.contains("[MoveFiles]")
                    ) {
                        postProcessing = true
                    }
                }
                val stage = when {
                    postProcessing -> if (mode == Engine.MODE_AUDIO) STAGE_PROCESSING_AUDIO else STAGE_PROCESSING_VIDEO
                    pct > 0 || speed > 0 -> STAGE_DOWNLOADING
                    else -> STAGE_PREPARING
                }
                val stageChanged = stage >= STAGE_PROCESSING_AUDIO && stage != lastStage
                if (now - lastNotifyTime >= 400 || stageChanged) {
                    lastNotifyTime = now
                    lastStage = stage
                    publishProgress(pct, eta, speed, stage)
                }
            }
            if (cancelRequested) {
                finishCanceled()
                return
            }
            val path = Engine.findOutputPath(outDir, response.out, startedAt)
            if (path != null) {
                MediaScannerConnection.scanFile(applicationContext, arrayOf(path), null, null)
                runCatching {
                    Prefs(this).addHistory(
                        HistoryItem(
                            title = currentTitle,
                            path = path,
                            url = currentUrl,
                            type = mode,
                            time = System.currentTimeMillis()
                        )
                    )
                }
            }
            downloading = false
            isRunning = false
            postFinished(true, path, null, false)
            showResultNotification(true, path, null)
            stopForegroundAndSelf()
        } catch (_: YoutubeDL.CanceledException) {
            finishCanceled()
        } catch (e: Throwable) {
            if (cancelRequested) {
                finishCanceled()
            } else {
                downloading = false
                isRunning = false
                val msg = errorLine(e)
                postFinished(false, null, msg, false)
                showResultNotification(false, null, msg)
                stopForegroundAndSelf()
            }
        }
    }

    private fun cancelCurrent() {
        if (!downloading) {
            stopSelf()
            return
        }
        cancelRequested = true
        val pid = activeProcessId
        if (pid.isNotEmpty()) {
            runCatching { YoutubeDL.getInstance().destroyProcessById(pid) }
        }
    }

    private fun finishCanceled() {
        downloading = false
        isRunning = false
        runCatching { notifManager?.cancel(NOTIF_PROGRESS) }
        postFinished(false, null, null, true)
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun stopForegroundAndSelf() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun publishProgress(pct: Int, etaSec: Long, speedBytesPerSec: Long, stage: Int) {
        val processing = stage >= STAGE_PROCESSING_AUDIO
        val indeterminate = pct <= 0 || processing
        val speedText = Engine.formatSpeed(speedBytesPerSec)
        val text = when {
            stage == STAGE_PROCESSING_AUDIO -> getString(R.string.processing_audio)
            stage == STAGE_PROCESSING_VIDEO -> getString(R.string.processing_video)
            pct <= 0 -> getString(R.string.notif_preparing)
            speedText.isNotEmpty() -> getString(
                R.string.notif_progress_speed,
                pct,
                speedText,
                Engine.formatEta(etaSec)
            )
            else -> getString(R.string.notif_progress, pct, Engine.formatEta(etaSec))
        }
        runCatching {
            notifManager?.notify(
                NOTIF_PROGRESS,
                buildProgressNotification(currentTitle, pct, indeterminate, text)
            )
        }
        val listeners = listenersSet.toList()
        mainHandler.post {
            for (l in listeners) l.onProgress(pct, etaSec, speedBytesPerSec, stage)
        }
    }

    private fun postFinished(success: Boolean, path: String?, error: String?, canceled: Boolean) {
        val listeners = listenersSet.toList()
        mainHandler.post {
            for (l in listeners) l.onFinished(success, path, error, canceled)
        }
    }

    private fun buildProgressNotification(
        title: String,
        pct: Int,
        indeterminate: Boolean,
        text: String
    ): Notification {
        val cancelIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, DownloadService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = NotificationCompat.Builder(this, CHANNEL_PROGRESS)
            .setSmallIcon(R.drawable.ic_notification)
            .setLargeIcon(appIcon())
            .setColor(ContextCompat.getColor(this, R.color.accent))
            .setContentTitle(getString(R.string.notif_downloading, shorten(title)))
            .setContentText(text)
            .setContentIntent(mainPendingIntent())
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(0, getString(R.string.notif_action_cancel), cancelIntent)
        if (indeterminate) {
            builder.setProgress(0, 0, true)
        } else {
            builder.setProgress(100, pct.coerceIn(0, 100), false)
        }
        return builder.build()
    }

    private fun showResultNotification(success: Boolean, path: String?, error: String?) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val builder = NotificationCompat.Builder(this, CHANNEL_DONE)
            .setSmallIcon(R.drawable.ic_notification)
            .setLargeIcon(appIcon())
            .setColor(ContextCompat.getColor(this, R.color.accent))
            .setAutoCancel(true)
            .setContentIntent(mainPendingIntent())
            .setCategory(NotificationCompat.CATEGORY_STATUS)
        if (success) {
            builder.setContentTitle(getString(R.string.notif_done_title))
                .setContentText(getString(R.string.notif_done_text))
            val openIntent = path?.let { openFileIntent(it) }
            if (openIntent != null) {
                val pi = PendingIntent.getActivity(
                    this,
                    3,
                    openIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                builder.setContentIntent(pi)
                builder.addAction(0, getString(R.string.notif_action_open), pi)
            }
        } else {
            builder.setContentTitle(getString(R.string.notif_failed_title))
                .setContentText(getString(R.string.notif_failed_text))
        }
        runCatching { notifManager?.notify(NOTIF_RESULT, builder.build()) }
    }

    private fun mainPendingIntent(): PendingIntent {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(
            this,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun openFileIntent(path: String): Intent? {
        val file = File(path)
        if (!file.exists()) return null
        val uri = try {
            FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
        } catch (_: Throwable) {
            return null
        }
        return Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, Engine.mimeFor(file.name))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    private fun appIcon(): Bitmap? {
        cachedIcon?.let { return it }
        val bmp = try {
            BitmapFactory.decodeResource(resources, R.drawable.ic_app_icon)
        } catch (_: Throwable) {
            null
        }
        if (bmp != null) cachedIcon = bmp
        return bmp
    }

    private fun shorten(text: String): String {
        val t = text.trim()
        return if (t.length <= 42) t else t.substring(0, 40).trimEnd() + "…"
    }

    private fun errorLine(e: Throwable): String {
        val raw = e.message?.takeIf { it.isNotBlank() } ?: return getString(R.string.error_unknown)
        val lines = raw.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val err = lines.firstOrNull { it.startsWith("ERROR:", true) }
            ?: lines.firstOrNull()
            ?: return getString(R.string.error_unknown)
        return if (err.length > 220) err.substring(0, 220) + "…" else err
    }

    override fun onDestroy() {
        if (downloading) {
            val pid = activeProcessId
            if (pid.isNotEmpty()) {
                runCatching { YoutubeDL.getInstance().destroyProcessById(pid) }
            }
        }
        downloading = false
        isRunning = false
        mainHandler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.lightkrusher.fetch.action.START"
        const val ACTION_CANCEL = "com.lightkrusher.fetch.action.CANCEL"
        const val EXTRA_URL = "extra_url"
        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_MODE = "extra_mode"
        const val EXTRA_QUALITY = "extra_quality"
        const val EXTRA_REFERER = "extra_referer"
        const val STAGE_PREPARING = 0
        const val STAGE_DOWNLOADING = 1
        const val STAGE_PROCESSING_AUDIO = 2
        const val STAGE_PROCESSING_VIDEO = 3
        private const val CHANNEL_PROGRESS = "fetch_progress"
        private const val CHANNEL_DONE = "fetch_done"
        private const val NOTIF_PROGRESS = 2001
        private const val NOTIF_RESULT = 2002
        private val SPEED_REGEX = Regex("""at\s+([0-9.]+)\s*(KiB|MiB|GiB|KB|MB|GB)/s""")
        private val FORMATS_REGEX = Regex("""Downloading \d+ format\(s\):\s*(\S+)""")
        private val STREAM_DONE_REGEX = Regex("""^\[download\]\s+100% of\s""")

        @Volatile
        var isRunning = false
            internal set

        @Volatile
        var companionTitle = ""
            internal set

        internal val listenersSet = CopyOnWriteArraySet<Listener>()

        fun addListener(listener: Listener) {
            listenersSet.add(listener)
        }

        fun removeListener(listener: Listener) {
            listenersSet.remove(listener)
        }

        fun start(
            context: Context,
            url: String,
            title: String,
            mode: String,
            quality: String,
            referer: String? = null
        ) {
            isRunning = true
            companionTitle = title
            val intent = Intent(context, DownloadService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_URL, url)
                .putExtra(EXTRA_TITLE, title)
                .putExtra(EXTRA_MODE, mode)
                .putExtra(EXTRA_QUALITY, quality)
            if (!referer.isNullOrBlank()) intent.putExtra(EXTRA_REFERER, referer)
            ContextCompat.startForegroundService(context, intent)
        }

        fun cancel(context: Context) {
            val intent = Intent(context, DownloadService::class.java).setAction(ACTION_CANCEL)
            try {
                context.startService(intent)
            } catch (_: Throwable) {
            }
        }
    }
}
