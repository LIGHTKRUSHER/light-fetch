package com.lightkrusher.fetch

import android.content.Context
import android.os.Environment
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import java.io.File
import java.util.Locale

object Engine {
    const val MODE_VIDEO = "video"
    const val MODE_AUDIO = "audio"
    const val QUALITY_BEST = "best"

    // yt-dlp release bundled in res/raw/ytdlp (overrides youtubedl-android's older copy).
    private const val BUNDLED_ENGINE_TAG = "2026.12.12"

    // Use the fast visionos player client: it skips the slow QuickJS JS challenge
    // (which took ~60s on low-end devices) and still exposes up to 1080p + audio.
    private const val YOUTUBE_EXTRACTOR_ARGS = "youtube:player_client=visionos"

    @Volatile
    private var ready = false

    @Synchronized
    fun ensureInit(ctx: Context) {
        if (ready) return
        val app = ctx.applicationContext
        refreshBundledEngine(app)
        YoutubeDL.getInstance().init(app)
        try {
            FFmpeg.getInstance().init(app)
        } catch (_: Throwable) {
        }
        ready = true
    }

    private fun refreshBundledEngine(app: Context) {
        val prefs = Prefs(app)
        if (prefs.engineBundleCode == BuildConfig.VERSION_CODE) return
        runCatching {
            val libPrefs = app.getSharedPreferences("youtubedl-android", Context.MODE_PRIVATE)
            val installed = libPrefs.getString("dlpVersion", null)
            if (installed == null || installed <= BUNDLED_ENGINE_TAG) {
                val base = File(app.noBackupFilesDir, "youtubedl-android")
                val engineDir = File(base, "yt-dlp")
                if (engineDir.exists()) engineDir.deleteRecursively()
                libPrefs.edit()
                    .putString("dlpVersion", BUNDLED_ENGINE_TAG)
                    .putString("dlpVersionName", BUNDLED_ENGINE_TAG)
                    .apply()
            }
            prefs.engineBundleCode = BuildConfig.VERSION_CODE
        }
    }

    @Suppress("DEPRECATION")
    fun outputDir(ctx: Context): File {
        val base = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        val dir = File(base, "LIGHT Fetch")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun buildInfoRequest(url: String, referer: String? = null): YoutubeDLRequest {
        val req = YoutubeDLRequest(url.trim())
        req.addOption("--no-playlist")
        req.addOption("--socket-timeout", "20")
        req.addOption("--no-warnings")
        req.addOption("--extractor-args", YOUTUBE_EXTRACTOR_ARGS)
        if (!referer.isNullOrBlank()) req.addOption("--referer", referer)
        return req
    }

    fun buildDownloadRequest(
        url: String,
        outDir: File,
        mode: String,
        quality: String,
        referer: String? = null
    ): YoutubeDLRequest {
        val req = YoutubeDLRequest(url.trim())
        req.addOption("--no-playlist")
        req.addOption("--newline")
        req.addOption("--progress")
        req.addOption("--no-warnings")
        req.addOption("--retries", "5")
        req.addOption("--fragment-retries", "5")
        req.addOption("--trim-filenames", "110")
        req.addOption("--no-mtime")
        req.addOption("--no-simulate")
        req.addOption("--print", "after_move:filepath")
        // --print implies --quiet; disable it so post-processing logs
        // ([ExtractAudio], [Merger], format count) reach the progress parser.
        req.addOption("--no-quiet")
        req.addOption("--extractor-args", YOUTUBE_EXTRACTOR_ARGS)
        if (!referer.isNullOrBlank()) req.addOption("--referer", referer)
        val template = File(outDir, "%(title)s [%(id)s].%(ext)s").absolutePath
        req.addOption("-o", template)

        if (mode == MODE_AUDIO) {
            req.addOption("-f", "ba/b")
            req.addOption("-x")
            req.addOption("--audio-format", "mp3")
            req.addOption(
                "--audio-quality",
                when (quality) {
                    "128" -> "128K"
                    "192" -> "192K"
                    else -> "320K"
                }
            )
        } else {
            req.addOption("-f", videoSelector(quality))
            req.addOption("--merge-output-format", "mp4")
        }
        return req
    }

    private fun videoSelector(quality: String): String {
        if (quality == QUALITY_BEST) {
            return "bv*[ext=mp4]+ba[ext=m4a]/b[ext=mp4]/bv*+ba/b"
        }
        val h = when (quality) {
            "1080" -> 1080
            "480" -> 480
            "720" -> 720
            else -> 720
        }
        return "bv*[height<=$h][ext=mp4]+ba[ext=m4a]/b[height<=$h][ext=mp4]/bv*[height<=$h]+ba/b[height<=$h]/b[ext=mp4]/b"
    }

    fun findOutputPath(outDir: File, stdout: String, startedAt: Long): String? {
        val dirPath = outDir.absolutePath
        val lines = stdout.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val printed = lines.lastOrNull { line ->
            (line.startsWith(dirPath) || line.startsWith("/")) && File(line).isFile
        }
        if (printed != null) return printed
        val candidates = outDir.listFiles { f ->
            f.isFile && !f.name.endsWith(".part") && !f.name.endsWith(".ytdl") &&
                !f.name.endsWith(".temp") && f.lastModified() >= startedAt - 3000L
        } ?: return null
        return candidates.maxByOrNull { it.lastModified() }?.absolutePath
    }

    fun mimeFor(fileName: String): String {
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.US)
        return when (ext) {
            "mp4", "m4v" -> "video/mp4"
            "webm" -> "video/webm"
            "mkv" -> "video/x-matroska"
            "mov" -> "video/quicktime"
            "mp3" -> "audio/mpeg"
            "m4a" -> "audio/mp4"
            "opus" -> "audio/opus"
            "ogg", "oga" -> "audio/ogg"
            "wav" -> "audio/wav"
            "flac" -> "audio/flac"
            else -> "*/*"
        }
    }

    fun formatSpeed(bytesPerSec: Long): String {
        if (bytesPerSec <= 0) return ""
        return if (bytesPerSec >= 1024L * 1024L) {
            String.format(Locale.US, "%.1f MB/s", bytesPerSec / 1048576.0)
        } else {
            String.format(Locale.US, "%d KB/s", maxOf(1L, bytesPerSec / 1024L))
        }
    }

    fun formatEta(sec: Long): String {
        if (sec <= 0) return "--:--"
        val h = sec / 3600
        val m = (sec % 3600) / 60
        val s = sec % 60
        return if (h > 0) {
            String.format(Locale.US, "%d:%02d:%02d", h, m, s)
        } else {
            String.format(Locale.US, "%02d:%02d", m, s)
        }
    }

    fun formatDuration(sec: Long, unknown: String): String {
        return if (sec <= 0) unknown else formatEta(sec)
    }
}
