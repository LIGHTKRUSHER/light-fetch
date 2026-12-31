package com.lightkrusher.fetch

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import coil.load
import com.yausername.youtubedl_android.YoutubeDL
import java.io.File
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var prefs: Prefs
    private val splashHandler = Handler(Looper.getMainLooper())
    private val audioFadeHandler = Handler(Looper.getMainLooper())

    private lateinit var etUrl: EditText
    private lateinit var btnPaste: TextView
    private lateinit var btnClear: TextView
    private lateinit var btnFetch: TextView
    private lateinit var llFetchStatus: View
    private lateinit var pbFetch: View
    private lateinit var tvFetchStatus: TextView
    private lateinit var llInfoCard: View
    private lateinit var ivThumb: ImageView
    private lateinit var tvMediaTitle: TextView
    private lateinit var tvMediaMeta: TextView
    private lateinit var tvModeVideo: TextView
    private lateinit var tvModeAudio: TextView
    private lateinit var chips: List<TextView>
    private lateinit var btnDownload: TextView
    private lateinit var llProgressCard: View
    private lateinit var tvProgressTitle: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var tvProgressStatus: TextView
    private lateinit var btnCancelDownload: TextView
    private lateinit var tvHistoryEmpty: TextView
    private lateinit var llHistory: LinearLayout
    private lateinit var btnClearHistory: TextView
    private lateinit var tvEngineVersion: TextView
    private lateinit var btnUpdateEngine: TextView
    private lateinit var tvAboutVersion: TextView
    private lateinit var loadingOverlay: FrameLayout
    private lateinit var kiraImage: ImageView

    private var kiraDrawable: Drawable? = null
    private var kiraPlayer: MediaPlayer? = null
    private var fadingPlayer: MediaPlayer? = null
    private var splashFinished = false
    private var pendingSharedUrl: String? = null
    private var pendingDownloadUrl: String? = null

    private var fetching = false
    private var fetchToken = 0
    private var mediaInfo: MediaInfo? = null
    private var mode: String = Engine.MODE_VIDEO
    private var videoQuality: String = Engine.QUALITY_BEST
    private var audioQuality: String = "320"
    private var updatingEngine = false

    private data class MediaInfo(
        val title: String,
        val uploader: String,
        val duration: Long,
        val thumbnail: String,
        val extractor: String,
        val sourceUrl: String
    )

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    private val storagePermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            val url = pendingDownloadUrl
            pendingDownloadUrl = null
            if (granted && !url.isNullOrBlank()) {
                startDownloadNow(url)
            } else {
                toast(R.string.toast_permission_denied)
            }
        }

    private val downloadListener = object : DownloadService.Listener {
        override fun onProgress(progress: Int, etaSeconds: Long, preparing: Boolean) {
            val pct = progress.coerceIn(0, 100)
            progressBar.progress = pct
            tvProgressStatus.text = when {
                pct <= 0 -> getString(R.string.preparing_engine)
                pct >= 100 -> getString(R.string.processing_media)
                etaSeconds > 0 -> getString(
                    R.string.progress_eta,
                    pct,
                    Engine.formatEta(etaSeconds)
                )
                else -> getString(R.string.progress_eta_none, pct)
            }
        }

        override fun onFinished(success: Boolean, path: String?, error: String?, canceled: Boolean) {
            llProgressCard.visibility = View.GONE
            btnDownload.visibility = View.VISIBLE
            when {
                success -> {
                    toast(R.string.notif_done_title)
                    renderHistory()
                }
                canceled -> toast(R.string.notif_canceled_title)
                else -> {
                    val msg = error?.takeIf { it.isNotBlank() }
                        ?: getString(R.string.error_unknown)
                    Toast.makeText(
                        this@MainActivity,
                        getString(R.string.notif_failed_title) + ": " + msg,
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        prefs = Prefs(this)

        bindViews()
        tvAboutVersion.text = getString(R.string.about_version, BuildConfig.VERSION_NAME)
        setMode(Engine.MODE_VIDEO)
        setupClicks()
        renderHistory()
        refreshEngineVersion()
        setupSplash()

        DownloadService.addListener(downloadListener)
        if (DownloadService.isRunning) {
            showProgressUi(DownloadService.companionTitle)
        }
        handleShareIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShareIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        renderHistory()
        refreshEngineVersion()
    }

    override fun onDestroy() {
        DownloadService.removeListener(downloadListener)
        splashHandler.removeCallbacksAndMessages(null)
        audioFadeHandler.removeCallbacksAndMessages(null)
        stopKiraAnimation()
        try {
            kiraPlayer?.stop()
        } catch (_: Throwable) {
        }
        try {
            kiraPlayer?.release()
        } catch (_: Throwable) {
        }
        kiraPlayer = null
        try {
            fadingPlayer?.stop()
        } catch (_: Throwable) {
        }
        try {
            fadingPlayer?.release()
        } catch (_: Throwable) {
        }
        fadingPlayer = null
        super.onDestroy()
    }

    private fun bindViews() {
        etUrl = findViewById(R.id.etUrl)
        btnPaste = findViewById(R.id.btnPaste)
        btnClear = findViewById(R.id.btnClear)
        btnFetch = findViewById(R.id.btnFetch)
        llFetchStatus = findViewById(R.id.llFetchStatus)
        pbFetch = findViewById(R.id.pbFetch)
        tvFetchStatus = findViewById(R.id.tvFetchStatus)
        llInfoCard = findViewById(R.id.llInfoCard)
        ivThumb = findViewById(R.id.ivThumb)
        tvMediaTitle = findViewById(R.id.tvMediaTitle)
        tvMediaMeta = findViewById(R.id.tvMediaMeta)
        tvModeVideo = findViewById(R.id.tvModeVideo)
        tvModeAudio = findViewById(R.id.tvModeAudio)
        chips = listOf(
            findViewById(R.id.chip1),
            findViewById(R.id.chip2),
            findViewById(R.id.chip3),
            findViewById(R.id.chip4)
        )
        btnDownload = findViewById(R.id.btnDownload)
        llProgressCard = findViewById(R.id.llProgressCard)
        tvProgressTitle = findViewById(R.id.tvProgressTitle)
        progressBar = findViewById(R.id.progressBar)
        tvProgressStatus = findViewById(R.id.tvProgressStatus)
        btnCancelDownload = findViewById(R.id.btnCancelDownload)
        tvHistoryEmpty = findViewById(R.id.tvHistoryEmpty)
        llHistory = findViewById(R.id.llHistory)
        btnClearHistory = findViewById(R.id.btnClearHistory)
        tvEngineVersion = findViewById(R.id.tvEngineVersion)
        btnUpdateEngine = findViewById(R.id.btnUpdateEngine)
        tvAboutVersion = findViewById(R.id.tvAboutVersion)
        loadingOverlay = findViewById(R.id.loadingOverlay)
        kiraImage = findViewById(R.id.kiraImage)
    }

    // ---------------- Splash ----------------

    private fun setupSplash() {
        loadingOverlay.setOnClickListener { hideSplash() }
        startKiraAnimation()
        try {
            kiraPlayer = MediaPlayer.create(this, R.raw.kira_laugh_edit11_audio)?.also {
                it.setVolume(0.9f, 0.9f)
                it.start()
            }
        } catch (_: Throwable) {
            kiraPlayer = null
        }

        if (prefs.firstLaunch) {
            splashHandler.postDelayed({ hideSplash() }, 11_500L)
            splashHandler.postDelayed({ hideSplash() }, 12_000L)
        } else {
            splashHandler.postDelayed({ hideSplash() }, 2_000L)
            splashHandler.postDelayed({ hideSplash() }, 4_000L)
        }
    }

    private fun startKiraAnimation() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            startKiraAnimationApi28()
        } else {
            kiraImage.setImageResource(R.drawable.kira_still)
        }
    }

    @RequiresApi(Build.VERSION_CODES.P)
    private fun startKiraAnimationApi28() {
        try {
            val drawable = ImageDecoder.decodeDrawable(
                ImageDecoder.createSource(resources, R.raw.kira_laugh_body_edit11_loop)
            )
            kiraImage.setImageDrawable(drawable)
            if (drawable is AnimatedImageDrawable) {
                drawable.repeatCount = 0
                drawable.start()
                kiraDrawable = drawable
            }
        } catch (_: Throwable) {
            kiraImage.setImageResource(R.drawable.kira_still)
            kiraDrawable = null
        }
    }

    private fun stopKiraAnimation() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            (kiraDrawable as? AnimatedImageDrawable)?.stop()
        }
        kiraDrawable = null
    }

    private fun hideSplash() {
        if (splashFinished || isFinishing || isDestroyed) return
        splashFinished = true
        prefs.firstLaunch = false
        splashHandler.removeCallbacksAndMessages(null)

        loadingOverlay.isClickable = false
        loadingOverlay.animate()
            .alpha(0f)
            .setDuration(350L)
            .withEndAction {
                loadingOverlay.visibility = View.GONE
                loadingOverlay.alpha = 1f
            }
            .start()

        stopKiraAnimation()
        fadeOutKiraAudio()
        askNotificationPermission()

        val shared = pendingSharedUrl
        pendingSharedUrl = null
        if (shared != null) {
            etUrl.setText(shared)
            fetchInfo(shared)
        }
        renderHistory()
    }

    private fun fadeOutKiraAudio() {
        val mp = kiraPlayer ?: return
        kiraPlayer = null
        fadingPlayer = mp
        val steps = 12
        var step = 0
        val runnable = object : Runnable {
            override fun run() {
                step++
                val vol = (0.9f * (1f - step.toFloat() / steps.toFloat())).coerceAtLeast(0f)
                try {
                    mp.setVolume(vol, vol)
                } catch (_: Throwable) {
                }
                if (step < steps) {
                    audioFadeHandler.postDelayed(this, 30L)
                } else {
                    try {
                        mp.stop()
                    } catch (_: Throwable) {
                    }
                    try {
                        mp.release()
                    } catch (_: Throwable) {
                    }
                    if (fadingPlayer === mp) fadingPlayer = null
                }
            }
        }
        audioFadeHandler.postDelayed(runnable, 30L)
    }

    private fun askNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    // ---------------- Share intent ----------------

    private fun handleShareIntent(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND) return
        if (intent.type?.startsWith("text/") != true) return
        val text = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim().orEmpty()
        if (text.isEmpty()) return
        val url = extractUrl(text) ?: return
        etUrl.setText(url)
        if (splashFinished && !isFinishing && !isDestroyed) {
            fetchInfo(url)
        } else {
            pendingSharedUrl = url
        }
    }

    private fun extractUrl(text: String): String? {
        val match = Regex("https?://[^\\s]+").find(text) ?: return null
        return match.value.trimEnd('.', ',', ')', ']', ';', '"', '\'')
    }

    // ---------------- Click handlers ----------------

    private fun setupClicks() {
        btnPaste.setOnClickListener { pasteAndFetch() }
        btnClear.setOnClickListener { clearInput() }
        btnFetch.setOnClickListener { fetchInfo(etUrl.text.toString()) }
        etUrl.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_DONE) {
                fetchInfo(etUrl.text.toString())
                true
            } else {
                false
            }
        }

        tvModeVideo.setOnClickListener { setMode(Engine.MODE_VIDEO) }
        tvModeAudio.setOnClickListener { setMode(Engine.MODE_AUDIO) }
        chips.forEachIndexed { index, chip ->
            chip.setOnClickListener { selectChip(index) }
        }

        btnDownload.setOnClickListener { onDownloadClicked() }
        btnCancelDownload.setOnClickListener { DownloadService.cancel(this) }
        btnClearHistory.setOnClickListener {
            prefs.clearHistory()
            renderHistory()
        }
        btnUpdateEngine.setOnClickListener { updateEngine() }

        findViewById<View>(R.id.btnLinkTelegram).setOnClickListener { openUrl(TELEGRAM_URL) }
        findViewById<View>(R.id.btnLinkWebsite).setOnClickListener { openUrl(WEBSITE_URL) }
        findViewById<View>(R.id.btnLinkGithub).setOnClickListener { openUrl(GITHUB_URL) }
    }

    private fun pasteAndFetch() {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = cm.primaryClip
        val text = if (clip != null && clip.itemCount > 0) {
            clip.getItemAt(0).coerceToText(this)?.toString()?.trim().orEmpty()
        } else {
            ""
        }
        if (text.isEmpty()) {
            toast(R.string.toast_clipboard_empty)
            return
        }
        val url = extractUrl(text) ?: text
        etUrl.setText(url)
        etUrl.setSelection(etUrl.text.length)
        fetchInfo(url)
    }

    private fun clearInput() {
        fetchToken++
        fetching = false
        btnFetch.isEnabled = true
        btnFetch.alpha = 1f
        llFetchStatus.visibility = View.GONE
        llInfoCard.visibility = View.GONE
        mediaInfo = null
        etUrl.setText("")
    }

    private fun normalizeUrl(raw: String): String? {
        val s = raw.trim()
        if (s.isEmpty()) return null
        val candidate = when {
            s.startsWith("http://", true) || s.startsWith("https://", true) -> s
            !s.contains(" ") && s.contains(".") -> "https://$s"
            else -> s
        }
        return try {
            val uri = Uri.parse(candidate)
            val scheme = uri.scheme?.lowercase(Locale.US)
            val host = uri.host
            if ((scheme == "http" || scheme == "https") && !host.isNullOrBlank() && !host.contains(" ")) {
                candidate
            } else {
                null
            }
        } catch (_: Throwable) {
            null
        }
    }

    // ---------------- Mode + quality ----------------

    private fun setMode(newMode: String) {
        mode = newMode
        val selectedColor = ContextCompat.getColor(this, R.color.white)
        val normalColor = ContextCompat.getColor(this, R.color.text_secondary)
        if (newMode == Engine.MODE_AUDIO) {
            tvModeVideo.background = null
            tvModeAudio.setBackgroundResource(R.drawable.bg_chip_selected)
            tvModeVideo.setTextColor(normalColor)
            tvModeAudio.setTextColor(selectedColor)
        } else {
            tvModeAudio.background = null
            tvModeVideo.setBackgroundResource(R.drawable.bg_chip_selected)
            tvModeAudio.setTextColor(normalColor)
            tvModeVideo.setTextColor(selectedColor)
        }
        renderModeOptions()
    }

    private fun renderModeOptions() {
        val isAudio = mode == Engine.MODE_AUDIO
        val labels = if (isAudio) {
            listOf(R.string.audio_320, R.string.audio_192, R.string.audio_128)
        } else {
            listOf(
                R.string.quality_best,
                R.string.quality_1080,
                R.string.quality_720,
                R.string.quality_480
            )
        }
        val qualities = if (isAudio) {
            listOf("320", "192", "128")
        } else {
            listOf(Engine.QUALITY_BEST, "1080", "720", "480")
        }
        val selected = qualities.indexOf(if (isAudio) audioQuality else videoQuality)
        val selectedColor = ContextCompat.getColor(this, R.color.white)
        val normalColor = ContextCompat.getColor(this, R.color.text_secondary)
        chips.forEachIndexed { index, chip ->
            if (index < labels.size) {
                chip.visibility = View.VISIBLE
                chip.text = getString(labels[index])
                val isSelected = index == selected
                chip.setBackgroundResource(
                    if (isSelected) R.drawable.bg_chip_selected else R.drawable.bg_chip_default
                )
                chip.setTextColor(if (isSelected) selectedColor else normalColor)
            } else {
                chip.visibility = View.GONE
            }
        }
    }

    private fun selectChip(index: Int) {
        if (mode == Engine.MODE_AUDIO) {
            audioQuality = when (index) {
                1 -> "192"
                2 -> "128"
                else -> "320"
            }
        } else {
            videoQuality = when (index) {
                1 -> "1080"
                2 -> "720"
                3 -> "480"
                else -> Engine.QUALITY_BEST
            }
        }
        renderModeOptions()
    }

    // ---------------- Fetch info ----------------

    private fun fetchInfo(raw: String) {
        val url = normalizeUrl(raw)
        if (url == null) {
            toast(R.string.toast_invalid_url)
            return
        }
        etUrl.setText(url)
        fetchToken++
        val token = fetchToken
        fetching = true
        mediaInfo = null
        llInfoCard.visibility = View.GONE
        llFetchStatus.visibility = View.VISIBLE
        pbFetch.visibility = View.VISIBLE
        tvFetchStatus.text = getString(R.string.fetching_info)
        btnFetch.isEnabled = false
        btnFetch.alpha = 0.6f
        ivThumb.setImageDrawable(null)

        Thread {
            val result = runCatching {
                Engine.ensureInit(applicationContext)
                val req = Engine.buildInfoRequest(url)
                val info = YoutubeDL.getInstance().getInfo(req)
                val title = info.title?.takeIf { it.isNotBlank() }
                    ?: info.fulltitle?.takeIf { it.isNotBlank() }
                    ?: url
                MediaInfo(
                    title = title,
                    uploader = info.uploader.orEmpty(),
                    duration = info.duration.toLong(),
                    thumbnail = info.thumbnail.orEmpty(),
                    extractor = info.extractorKey?.takeIf { it.isNotBlank() }
                        ?: info.extractor.orEmpty(),
                    sourceUrl = url
                )
            }
            runOnUiThread {
                if (isFinishing || isDestroyed || token != fetchToken) return@runOnUiThread
                fetching = false
                btnFetch.isEnabled = true
                btnFetch.alpha = 1f
                pbFetch.visibility = View.GONE
                result.onSuccess { info ->
                    mediaInfo = info
                    llFetchStatus.visibility = View.GONE
                    bindInfo(info)
                }.onFailure { err ->
                    llInfoCard.visibility = View.GONE
                    tvFetchStatus.text =
                        getString(R.string.fetch_error_detail, shortError(err))
                }
            }
        }.apply { name = "fetch-info" }.start()
    }

    private fun bindInfo(info: MediaInfo) {
        llInfoCard.visibility = View.VISIBLE
        tvMediaTitle.text = info.title
        val uploader = info.uploader.ifBlank { getString(R.string.unknown_uploader) }
        val duration = Engine.formatDuration(info.duration, getString(R.string.duration_unknown))
        val source = info.extractor.ifBlank { "—" }
        tvMediaMeta.text = getString(R.string.info_meta, uploader, duration, source)
        if (info.thumbnail.isNotBlank()) {
            ivThumb.load(info.thumbnail) {
                crossfade(true)
                placeholder(R.drawable.bg_thumb)
                error(R.drawable.bg_thumb)
            }
        } else {
            ivThumb.setImageResource(R.drawable.bg_thumb)
        }
    }

    private fun shortError(err: Throwable): String {
        val raw = err.message?.takeIf { it.isNotBlank() } ?: return getString(R.string.error_unknown)
        val line = raw.lines().map { it.trim() }.firstOrNull { it.isNotEmpty() }
            ?: return getString(R.string.error_unknown)
        return if (line.length > 200) line.substring(0, 200) + "…" else line
    }

    // ---------------- Download ----------------

    private fun onDownloadClicked() {
        val url = normalizeUrl(etUrl.text.toString())
        if (url == null) {
            toast(R.string.toast_invalid_url)
            return
        }
        if (DownloadService.isRunning) {
            toast(R.string.toast_busy)
            return
        }
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.Q &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            pendingDownloadUrl = url
            storagePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            return
        }
        startDownloadNow(url)
    }

    private fun startDownloadNow(url: String) {
        if (DownloadService.isRunning) {
            toast(R.string.toast_busy)
            return
        }
        val title = mediaInfo?.takeIf { it.sourceUrl == url }?.title?.takeIf { it.isNotBlank() }
            ?: url
        val quality = if (mode == Engine.MODE_AUDIO) audioQuality else videoQuality
        showProgressUi(title)
        DownloadService.start(this, url, title, mode, quality)
        toast(R.string.toast_started)
    }

    private fun showProgressUi(title: String) {
        tvProgressTitle.text = title
        progressBar.progress = 0
        tvProgressStatus.text = getString(R.string.preparing_engine)
        llProgressCard.visibility = View.VISIBLE
        btnDownload.visibility = View.GONE
    }

    // ---------------- History ----------------

    private fun renderHistory() {
        val items = prefs.history()
        llHistory.removeAllViews()
        tvHistoryEmpty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
        btnClearHistory.visibility = if (items.isEmpty()) View.GONE else View.VISIBLE

        for (item in items) {
            val row = layoutInflater.inflate(R.layout.item_history, llHistory, false)
            val isAudio = item.type == Engine.MODE_AUDIO
            val badge = row.findViewById<TextView>(R.id.tvHistoryBadge)
            badge.text = getString(
                if (isAudio) R.string.history_badge_audio else R.string.history_badge_video
            )
            badge.setBackgroundResource(
                if (isAudio) R.drawable.bg_badge_audio else R.drawable.bg_badge_video
            )
            row.findViewById<TextView>(R.id.tvHistoryTitle).text = item.title
            row.findViewById<TextView>(R.id.tvHistoryFile).text = File(item.path).name
            row.setOnClickListener { openFile(item) }
            row.findViewById<View>(R.id.btnHistoryOpen).setOnClickListener { openFile(item) }
            row.findViewById<View>(R.id.btnHistoryShare).setOnClickListener { shareFile(item) }
            row.findViewById<View>(R.id.btnHistoryRemove).setOnClickListener {
                prefs.removeHistory(item.path)
                renderHistory()
            }
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.topMargin = dp(10)
            row.layoutParams = lp
            llHistory.addView(row)
        }
    }

    private fun fileUri(item: HistoryItem): Uri? {
        val file = File(item.path)
        return try {
            FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
        } catch (_: Throwable) {
            null
        }
    }

    private fun openFile(item: HistoryItem) {
        val file = File(item.path)
        if (!file.exists()) {
            toast(R.string.toast_file_missing)
            prefs.removeHistory(item.path)
            renderHistory()
            return
        }
        val uri = fileUri(item)
        if (uri == null) {
            toast(R.string.toast_file_missing)
            return
        }
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, Engine.mimeFor(file.name))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            toast(R.string.toast_no_app)
        } catch (_: Throwable) {
            toast(R.string.toast_no_app)
        }
    }

    private fun shareFile(item: HistoryItem) {
        val file = File(item.path)
        if (!file.exists()) {
            toast(R.string.toast_file_missing)
            return
        }
        val uri = fileUri(item)
        if (uri == null) {
            toast(R.string.toast_file_missing)
            return
        }
        val intent = Intent(Intent.ACTION_SEND)
            .setType(Engine.mimeFor(file.name))
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            startActivity(Intent.createChooser(intent, getString(R.string.history_share)))
        } catch (_: Throwable) {
            toast(R.string.toast_no_app)
        }
    }

    // ---------------- Engine / About ----------------

    private fun refreshEngineVersion() {
        val name = runCatching {
            val ytdl = YoutubeDL.getInstance()
            ytdl.versionName(applicationContext) ?: ytdl.version(applicationContext)
        }.getOrNull()
        tvEngineVersion.text = getString(
            R.string.engine_version,
            name?.takeIf { it.isNotBlank() } ?: getString(R.string.engine_bundled)
        )
    }

    private fun updateEngine() {
        if (updatingEngine) return
        if (DownloadService.isRunning) {
            toast(R.string.toast_busy)
            return
        }
        updatingEngine = true
        btnUpdateEngine.isEnabled = false
        btnUpdateEngine.alpha = 0.6f
        btnUpdateEngine.text = getString(R.string.updating_engine)

        Thread {
            val result = runCatching {
                Engine.ensureInit(applicationContext)
                YoutubeDL.getInstance()
                    .updateYoutubeDL(applicationContext, YoutubeDL.UpdateChannel.STABLE)
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                updatingEngine = false
                btnUpdateEngine.isEnabled = true
                btnUpdateEngine.alpha = 1f
                btnUpdateEngine.text = getString(R.string.btn_update_engine)
                result.onSuccess { status ->
                    if (status == YoutubeDL.UpdateStatus.DONE) {
                        toast(R.string.toast_engine_updated)
                    } else {
                        toast(R.string.toast_engine_latest)
                    }
                }.onFailure {
                    toast(R.string.toast_engine_failed)
                }
                refreshEngineVersion()
            }
        }.apply { name = "fetch-engine-update" }.start()
    }

    private fun openUrl(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: Throwable) {
        }
    }

    private fun dp(value: Int): Int {
        return (value * resources.displayMetrics.density + 0.5f).toInt()
    }

    private fun toast(resId: Int) {
        Toast.makeText(this, resId, Toast.LENGTH_SHORT).show()
    }

    companion object {
        private const val TELEGRAM_URL = "https://t.me/lightkrushercommunity"
        private const val WEBSITE_URL = "https://www.magiskmodule.com/author/lightkrusher"
        private const val GITHUB_URL = "https://github.com/LIGHTKRUSHER"
    }
}
