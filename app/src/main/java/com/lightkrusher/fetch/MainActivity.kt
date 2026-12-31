package com.lightkrusher.fetch

import android.Manifest
import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import coil.load
import com.yausername.youtubedl_android.YoutubeDL
import org.json.JSONArray
import org.json.JSONTokener
import java.io.ByteArrayInputStream
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

class MainActivity : AppCompatActivity() {

    private lateinit var prefs: Prefs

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

    private var pendingDownloadUrl: String? = null

    private var fetching = false
    private var fetchToken = 0
    private var mediaInfo: MediaInfo? = null
    private var mode: String = Engine.MODE_VIDEO
    private var videoQuality: String = Engine.QUALITY_BEST
    private var audioQuality: String = "320"
    private var updatingEngine = false
    private var sniffWebView: WebView? = null
    private var sniffHandler: Handler? = null

    private data class MediaInfo(
        val title: String,
        val uploader: String,
        val duration: Long,
        val thumbnail: String,
        val extractor: String,
        val sourceUrl: String,
        val referer: String? = null,
        val pageUrl: String? = null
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
        override fun onProgress(
            progress: Int,
            etaSeconds: Long,
            speedBytesPerSec: Long,
            stage: Int
        ) {
            val pct = progress.coerceIn(0, 100)
            progressBar.progress = pct
            tvProgressStatus.text = when (stage) {
                DownloadService.STAGE_PROCESSING_AUDIO -> getString(R.string.processing_audio)
                DownloadService.STAGE_PROCESSING_VIDEO -> getString(R.string.processing_video)
                else -> {
                    if (pct <= 0) {
                        getString(R.string.preparing_engine)
                    } else {
                        val speed = Engine.formatSpeed(speedBytesPerSec)
                        when {
                            speed.isNotEmpty() && etaSeconds > 0 -> getString(
                                R.string.progress_speed,
                                pct,
                                speed,
                                Engine.formatEta(etaSeconds)
                            )
                            speed.isNotEmpty() -> getString(R.string.progress_speed_none, pct, speed)
                            etaSeconds > 0 -> getString(
                                R.string.progress_eta,
                                pct,
                                Engine.formatEta(etaSeconds)
                            )
                            else -> getString(R.string.progress_eta_none, pct)
                        }
                    }
                }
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
        askNotificationPermission()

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
        cancelSniffer()
        DownloadService.removeListener(downloadListener)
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
        if (!isFinishing && !isDestroyed) {
            fetchInfo(url)
        }
    }

    private fun extractUrl(text: String): String? = LinkUtils.extractUrl(text)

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

    private fun normalizeUrl(raw: String): String? = LinkUtils.normalizeUrl(raw)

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
        cancelSniffer()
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
            try {
                Engine.ensureInit(applicationContext)
                val finalUrl = runCatching { LinkUtils.resolveFinalUrl(url) }.getOrDefault(url)
                if (finalUrl != url) {
                    runOnUiThread {
                        if (!isFinishing && token == fetchToken) etUrl.setText(finalUrl)
                    }
                }
                var lastError: Throwable? = null

                // 1) Direct yt-dlp extraction
                val direct = fetchInfoOnce(finalUrl, null)
                if (direct.isSuccess) {
                    finishFetchSuccess(token, direct.getOrThrow().copy(pageUrl = finalUrl))
                    return@Thread
                }
                lastError = direct.exceptionOrNull()

                // 2) Static HTML fallback (og:video, <video>, m3u8/mp4 in page source)
                val pageMedia = runCatching { LinkUtils.resolveMediaFromPage(finalUrl) }
                    .getOrDefault(emptyList())
                for (cand in pageMedia) {
                    val r = fetchInfoOnce(cand.url, cand.referer)
                    if (r.isSuccess) {
                        finishFetchSuccess(token, r.getOrThrow().copy(pageUrl = finalUrl))
                        return@Thread
                    }
                    lastError = r.exceptionOrNull() ?: lastError
                }

                // 3) Hidden WebView sniffer for JS-rendered pages
                val sniffError = lastError
                runOnUiThread {
                    if (isFinishing || isDestroyed || token != fetchToken) return@runOnUiThread
                    tvFetchStatus.text = getString(R.string.fetch_sniffing)
                    startSniffer(finalUrl, token, sniffError)
                }
            } catch (e: Throwable) {
                finishFetchFailure(token, e)
            }
        }.apply { name = "fetch-info" }.start()
    }

    private fun fetchInfoOnce(url: String, referer: String?): Result<MediaInfo> = runCatching {
        val info = YoutubeDL.getInstance().getInfo(Engine.buildInfoRequest(url, referer))
        MediaInfo(
            title = info.title?.takeIf { it.isNotBlank() }
                ?: info.fulltitle?.takeIf { it.isNotBlank() }
                ?: url,
            uploader = info.uploader.orEmpty(),
            duration = info.duration.toLong(),
            thumbnail = info.thumbnail.orEmpty(),
            extractor = info.extractorKey?.takeIf { it.isNotBlank() }
                ?: info.extractor.orEmpty(),
            sourceUrl = url,
            referer = referer
        )
    }

    private fun finishFetchSuccess(token: Int, info: MediaInfo) {
        runOnUiThread {
            if (isFinishing || isDestroyed || token != fetchToken) return@runOnUiThread
            fetching = false
            btnFetch.isEnabled = true
            btnFetch.alpha = 1f
            pbFetch.visibility = View.GONE
            mediaInfo = info
            llFetchStatus.visibility = View.GONE
            bindInfo(info)
        }
    }

    private fun finishFetchFailure(token: Int, err: Throwable?) {
        runOnUiThread {
            if (isFinishing || isDestroyed || token != fetchToken) return@runOnUiThread
            fetching = false
            btnFetch.isEnabled = true
            btnFetch.alpha = 1f
            pbFetch.visibility = View.GONE
            llFetchStatus.visibility = View.VISIBLE
            llInfoCard.visibility = View.GONE
            tvFetchStatus.text = getString(R.string.fetch_error_detail, friendlyError(err))
        }
    }

    private val sniffJs = """(function(){try{var out=[];var add=function(u){if(u&&typeof u==='string')out.push(u)};document.querySelectorAll('video,audio').forEach(function(v){add(v.currentSrc);add(v.src);v.querySelectorAll('source').forEach(function(s){add(s.src)})});document.querySelectorAll('meta[property="og:video"],meta[property="og:video:url"],meta[property="og:video:secure_url"],meta[property="og:audio"],meta[property="og:audio:url"],meta[name="twitter:player:stream"]').forEach(function(m){add(m.content)});if(performance.getEntriesByType){performance.getEntriesByType('resource').forEach(function(r){add(r.name)})}return JSON.stringify(out.slice(-40))}catch(e){return '[]'}})()"""

    @SuppressLint("SetJavaScriptEnabled")
    private fun startSniffer(pageUrl: String, token: Int, lastError: Throwable?) {
        cancelSniffer()
        val handler = Handler(Looper.getMainLooper())
        sniffHandler = handler
        val finished = AtomicBoolean(false)
        val candidates = java.util.Collections.synchronizedList(mutableListOf<String>())

        val web = WebView(this)
        sniffWebView = web
        web.setBackgroundColor(0x00000000)
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = true
            userAgentString = LinkUtils.CHROME_UA
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
        }

        fun addCandidate(raw: String?) {
            val rawUrl = raw ?: return
            val cleaned = LinkUtils.cleanCandidate(rawUrl) ?: return
            if (!LinkUtils.looksLikeMediaUrl(cleaned)) return
            synchronized(candidates) {
                if (candidates.size < 12 && !candidates.contains(cleaned)) candidates.add(cleaned)
            }
        }

        fun finishWith(list: List<String>) {
            if (!finished.compareAndSet(false, true)) return
            cancelSniffer()
            if (token != fetchToken) return
            tvFetchStatus.text = getString(R.string.fetching_info)
            Thread {
                var ok: MediaInfo? = null
                for (cand in list.take(6)) {
                    val r = fetchInfoOnce(cand, pageUrl)
                    if (r.isSuccess) {
                        ok = r.getOrThrow().copy(pageUrl = pageUrl)
                        break
                    }
                }
                val found = ok
                if (found != null) finishFetchSuccess(token, found)
                else finishFetchFailure(token, lastError)
            }.apply { name = "fetch-info-sniff" }.start()
        }

        fun finishEmpty() {
            if (!finished.compareAndSet(false, true)) return
            cancelSniffer()
            finishFetchFailure(token, lastError)
        }

        fun collectFromJs(result: String?) {
            parseJsUrls(result).forEach { addCandidate(it) }
        }

        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?
            ): WebResourceResponse? {
                val u = request?.url?.toString() ?: return null
                if (LinkUtils.looksLikeMediaUrl(u)) {
                    addCandidate(u)
                    // Block the huge media stream inside the hidden WebView.
                    return WebResourceResponse(
                        "text/plain",
                        "utf-8",
                        ByteArrayInputStream(ByteArray(0))
                    )
                }
                return null
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                view?.evaluateJavascript(sniffJs) { result -> collectFromJs(result) }
            }
        }

        val root = findViewById<ViewGroup>(android.R.id.content)
        root.addView(web, ViewGroup.LayoutParams(1, 1))

        fun poll() {
            if (finished.get() || token != fetchToken || sniffWebView == null) return
            val list = synchronized(candidates) { candidates.toList() }
            if (list.isNotEmpty()) {
                finishWith(list)
                return
            }
            web.evaluateJavascript(sniffJs) { result -> collectFromJs(result) }
            handler.postDelayed({
                if (finished.get()) return@postDelayed
                val now = synchronized(candidates) { candidates.toList() }
                if (now.isNotEmpty()) finishWith(now) else poll()
            }, 750)
        }

        handler.postDelayed({
            if (!finished.get()) runCatching { web.loadUrl(pageUrl) }
        }, 50)
        handler.postDelayed({ poll() }, 1200)
        handler.postDelayed({
            if (!finished.get()) {
                val now = synchronized(candidates) { candidates.toList() }
                if (now.isNotEmpty()) finishWith(now) else finishEmpty()
            }
        }, 15000)
    }

    private fun parseJsUrls(result: String?): List<String> {
        if (result.isNullOrBlank() || result == "null") return emptyList()
        return runCatching {
            val raw = JSONTokener(result).nextValue() as? String ?: return emptyList()
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                arr.optString(i).takeIf { it.isNotBlank() }
            }
        }.getOrDefault(emptyList())
    }

    private fun cancelSniffer() {
        sniffHandler?.removeCallbacksAndMessages(null)
        sniffHandler = null
        val web = sniffWebView
        sniffWebView = null
        if (web != null) {
            runCatching { web.stopLoading() }
            runCatching { (web.parent as? ViewGroup)?.removeView(web) }
            runCatching { web.destroy() }
        }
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

    private fun friendlyError(err: Throwable?): String {
        val raw = err?.message.orEmpty()
        val s = raw.lowercase(Locale.US)
        return when {
            s.isBlank() -> getString(R.string.error_unknown)
            s.contains("unsupported url") || s.contains("no suitable extractor") ||
                s.contains("is not a valid url") -> getString(R.string.error_unsupported)
            s.contains("requested format") -> getString(R.string.error_format)
            s.contains("sign in") || s.contains("login") || s.contains("logged in") ||
                s.contains("cookies") || s.contains("authorization failed") ||
                s.contains("age") || s.contains("verify") -> getString(R.string.error_login)
            s.contains("404") || s.contains("not found") || s.contains("does not exist") ||
                s.contains("removed") || s.contains("unavailable") -> getString(R.string.error_not_found)
            s.contains("403") || s.contains("forbidden") || s.contains("blocked") ||
                s.contains("429") -> getString(R.string.error_blocked)
            s.contains("geo") || s.contains("not available in your country") ||
                s.contains("region") -> getString(R.string.error_geo)
            s.contains("drm") || s.contains("protected") -> getString(R.string.error_drm)
            s.contains("timed out") || s.contains("timeout") || s.contains("connection") ||
                s.contains("network") || s.contains("unable to download webpage") ||
                s.contains("resolve host") -> getString(R.string.error_network)
            s.contains("unable to extract") || s.contains("failed to parse") ->
                getString(R.string.error_extract)
            else -> shortError(err ?: Throwable())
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
        val typed = normalizeUrl(etUrl.text.toString())
        val info = mediaInfo
        val url = when {
            info != null && typed != null && (typed == info.sourceUrl || typed == info.pageUrl) ->
                info.sourceUrl
            typed != null -> typed
            else -> null
        }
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
        val info = mediaInfo?.takeIf { it.sourceUrl == url }
        val title = info?.title?.takeIf { it.isNotBlank() } ?: url
        val quality = if (mode == Engine.MODE_AUDIO) audioQuality else videoQuality
        showProgressUi(title)
        DownloadService.start(this, url, title, mode, quality, info?.referer)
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
