package com.lightkrusher.fetch

import android.net.Uri
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLDecoder
import java.util.Locale

data class DirectMedia(val url: String, val referer: String?)

/**
 * Universal link helpers: extract links from shared/pasted text, unwrap known
 * redirect wrappers, follow short-link redirects, and find direct media URLs
 * inside an HTML page when yt-dlp's extractor cannot read it.
 */
object LinkUtils {
    const val CHROME_UA =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

    private const val MAX_HTML_BYTES = 1_500_000
    private const val CONNECT_TIMEOUT_MS = 8000
    private const val READ_TIMEOUT_MS = 8000

    private val URL_REGEX = Regex("""(?i)\b(?:https?://|www\.)[^\s<>"']+""")
    private val BARE_HOST_REGEX = Regex(
        """(?i)^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?(?:\.[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)+(?::\d{1,5})?(?:[/?#][^\s<>"']*)?$"""
    )
    private val TRAILING_JUNK = ".,;:!?'\")]}>»…"

    private val SHORTENER_HOSTS = setOf(
        "bit.ly", "t.co", "tinyurl.com", "goo.gl", "is.gd", "v.gd", "ow.ly", "s.id",
        "rb.gy", "cutt.ly", "shorturl.at", "surl.li", "lnk.to", "fb.me", "l.facebook.com",
        "lm.facebook.com", "l.instagram.com", "out.reddit.com", "adf.ly", "bit.do", "t.ly",
        "rebrand.ly", "bl.ink", "trib.al", "dub.sh", "shrtco.de", "t.me", "wa.me", "linktr.ee"
    )

    private val MEDIA_EXT_REGEX = Regex(
        """\.(?:m3u8|mp4|webm|mov|mp3|m4a|flv|mkv|avi|3gp)$"""
    )

    private val META_TAG_REGEX = Regex("""(?is)<meta\b[^>]*>""")
    private val ATTR_REGEX = Regex(
        """(?is)([a-zA-Z0-9:_-]+)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>]+))"""
    )
    private val VIDEO_SRC_REGEX = Regex("""(?is)<video\b[^>]*\bsrc\s*=\s*["']([^"']+)["']""")
    private val SOURCE_SRC_REGEX = Regex("""(?is)<source\b[^>]*\bsrc\s*=\s*["']([^"']+)["']""")
    private val JSON_CONTENT_URL_REGEX = Regex("(?is)\"contentUrl\"\\s*:\\s*\"([^\"]+)\"")
    private val ABS_MEDIA_REGEX = Regex(
        """(?i)https?://[^\s"'<>\\]+?\.(?:m3u8|mp4|webm|mov|mp3|m4a|flv|mkv)(?:\?[^\s"'<>\\]*)?"""
    )
    private val REL_MEDIA_REGEX = Regex(
        """(?i)["']([^"'\s<>]+?\.(?:m3u8|mp4|webm|mov|mp3|m4a|flv|mkv)(?:\?[^"'\s<>]*)?)["']"""
    )
    private val META_REFRESH_REGEX = Regex(
        """(?is)<meta[^>]+http-equiv\s*=\s*["']?refresh["']?[^>]+content\s*=\s*["'][^"']*url\s*=\s*([^"';]+)"""
    )
    private val JS_LOCATION_REGEX = Regex(
        """(?i)(?:window\.)?location(?:\.href)?\s*=\s*["']([^"']+)["']"""
    )

    private val MEDIA_META_NAMES = setOf(
        "og:video", "og:video:url", "og:video:secure_url",
        "og:audio", "og:audio:url", "og:audio:secure_url",
        "twitter:player:stream"
    )

    // ---------------- Link extraction / normalisation ----------------

    fun extractUrl(text: String): String? {
        val decoded = decodeEntities(text)
        val matches = URL_REGEX.findAll(decoded).map { it.value }.toList()
        for (m in matches) {
            val cleaned = cleanCandidate(m) ?: continue
            val withScheme = if (cleaned.startsWith("www.", true)) "https://$cleaned" else cleaned
            if (isValidHttpUrl(withScheme)) return unwrapRedirect(withScheme)
        }
        val single = decoded.trim().trim('"', '\'', ' ', '\n', '\r', '\t')
        if (!single.contains(' ') && BARE_HOST_REGEX.matches(single)) {
            val withScheme = "https://$single"
            if (isValidHttpUrl(withScheme)) return unwrapRedirect(withScheme)
        }
        return null
    }

    fun normalizeUrl(raw: String): String? {
        val extracted = extractUrl(raw) ?: return null
        return if (isValidHttpUrl(extracted)) extracted else null
    }

    fun cleanCandidate(raw: String): String? {
        var s = decodeEntities(raw.trim())
        s = s.replace("\\/", "/").replace("\\u002F", "/").replace("\\u002f", "/")
        s = s.trim('"', '\'', ' ', '\n', '\r', '\t')
        while (s.isNotEmpty() && TRAILING_JUNK.contains(s.last()) && !s.endsWith(")")) {
            s = s.dropLast(1).trim()
        }
        // Keep balanced closing parenthesis (e.g. Wikipedia style URLs)
        if (s.endsWith(")")) {
            val opens = s.count { it == '(' }
            val closes = s.count { it == ')' }
            while (s.endsWith(")") && closes > opens) {
                s = s.dropLast(1).trim()
            }
        }
        if (s.startsWith("//")) s = "https:$s"
        if (s.isEmpty()) return null
        val low = s.lowercase(Locale.US)
        if (low.startsWith("blob:") || low.startsWith("data:") || low.startsWith("javascript:")) return null
        return s
    }

    fun decodeEntities(s: String): String {
        return s
            .replace("&amp;", "&")
            .replace("&#38;", "&")
            .replace("&#x26;", "&")
            .replace("&quot;", "\"")
            .replace("&#34;", "\"")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
    }

    fun isValidHttpUrl(url: String): Boolean {
        return try {
            val uri = Uri.parse(url)
            val scheme = uri.scheme?.lowercase(Locale.US)
            val host = uri.host
            (scheme == "http" || scheme == "https") && !host.isNullOrBlank() && !host.contains(" ")
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Unwrap known redirect wrappers (Google search redirect, Facebook l.php,
     * YouTube redirect, Instagram, Reddit outbound, etc.).
     */
    fun unwrapRedirect(url: String): String {
        var current = url
        repeat(4) {
            val uri = runCatching { Uri.parse(current) }.getOrNull() ?: return current
            val host = uri.host?.lowercase(Locale.US).orEmpty()
            val path = uri.path.orEmpty()
            val param = when {
                (host.startsWith("google.") || host.startsWith("www.google.")) && path == "/url" -> "q"
                host.endsWith("google.com") && path == "/url" -> "q"
                host == "l.facebook.com" || host == "lm.facebook.com" -> "u"
                host == "l.instagram.com" -> "u"
                host == "out.reddit.com" -> "url"
                host.endsWith("youtube.com") && path == "/redirect" -> "q"
                host.endsWith("steamcommunity.com") && path == "/linkfilter" -> "url"
                else -> null
            } ?: return current
            val value = uri.getQueryParameter(param)?.takeIf { it.isNotBlank() } ?: return current
            val decoded = runCatching { URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)
            if (!decoded.startsWith("http://", true) && !decoded.startsWith("https://", true)) return current
            current = decoded
        }
        return current
    }

    // ---------------- Network helpers ----------------

    fun resolveFinalUrl(url: String): String {
        var current = unwrapRedirect(url)
        if (!needsRedirectCheck(current)) return current
        val original = current
        return try {
            var hops = 0
            while (hops < 5) {
                val conn = openConnection(current)
                conn.instanceFollowRedirects = false
                conn.setRequestProperty("Range", "bytes=0-0")
                val code = conn.responseCode
                val location = conn.getHeaderField("Location")
                if (code in 300..399 && !location.isNullOrBlank()) {
                    current = resolveAgainst(current, location)
                    conn.disconnect()
                    hops++
                    continue
                }
                if (code == 200 && isShortenerHost(Uri.parse(current).host.orEmpty())) {
                    val body = runCatching {
                        readLimited(conn.inputStream, 96_000).toString(Charsets.UTF_8)
                    }.getOrDefault("")
                    val next = META_REFRESH_REGEX.find(body)?.groupValues?.get(1)?.trim()
                        ?: JS_LOCATION_REGEX.find(body)?.groupValues?.get(1)?.trim()
                    conn.disconnect()
                    if (!next.isNullOrBlank() && next != current) {
                        current = resolveAgainst(current, next)
                        hops++
                        continue
                    }
                } else {
                    conn.disconnect()
                }
                break
            }
            current
        } catch (_: Throwable) {
            original
        }
    }

    /**
     * Try to locate direct media URLs inside a page HTML. Used as a fallback
     * when yt-dlp's extractor fails.
     */
    fun resolveMediaFromPage(pageUrl: String): List<DirectMedia> {
        return try {
            val conn = openConnection(pageUrl)
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            conn.setRequestProperty("Accept-Language", "en-US,en;q=0.9")
            val code = conn.responseCode
            if (code !in 200..299) {
                conn.disconnect()
                return emptyList()
            }
            val finalUrl = conn.url.toString()
            val html = readLimited(conn.inputStream, MAX_HTML_BYTES).toString(Charsets.UTF_8)
            conn.disconnect()
            val normalized = html
                .replace("\\/", "/")
                .replace("\\u002F", "/")
                .replace("\\u002f", "/")
            val found = LinkedHashSet<String>()

            // 1) Meta tags (og:video, twitter:player:stream, etc.)
            for (meta in META_TAG_REGEX.findAll(normalized)) {
                val attrs = parseAttributes(meta.value)
                val key = (attrs["property"] ?: attrs["name"])?.lowercase(Locale.US) ?: continue
                if (key in MEDIA_META_NAMES) {
                    attrs["content"]?.let { addCandidate(found, finalUrl, it) }
                }
            }
            // 2) <video src> / <source src>
            for (m in VIDEO_SRC_REGEX.findAll(normalized)) addCandidate(found, finalUrl, m.groupValues[1])
            for (m in SOURCE_SRC_REGEX.findAll(normalized)) addCandidate(found, finalUrl, m.groupValues[1])
            // 3) JSON-LD contentUrl
            for (m in JSON_CONTENT_URL_REGEX.findAll(normalized)) addCandidate(found, finalUrl, m.groupValues[1])
            // 4) Absolute media URLs inside scripts/attributes
            for (m in ABS_MEDIA_REGEX.findAll(normalized)) addCandidate(found, finalUrl, m.value)
            // 5) Relative media URLs inside quotes
            for (m in REL_MEDIA_REGEX.findAll(normalized)) addCandidate(found, finalUrl, m.groupValues[1])

            found.take(8).map { DirectMedia(it, finalUrl) }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    fun looksLikeMediaUrl(raw: String): Boolean {
        val u = raw.trim()
        val low = u.lowercase(Locale.US)
        if (low.startsWith("blob:") || low.startsWith("data:") || low.startsWith("javascript:")) return false
        if (!low.startsWith("http://") && !low.startsWith("https://") && !low.startsWith("//")) return false
        val absolute = if (low.startsWith("//")) "https:$low" else low
        val noQuery = absolute.substringBefore('?').substringBefore('#')
        if (MEDIA_EXT_REGEX.containsMatchIn(noQuery)) return true
        if (absolute.contains(".m3u8")) return true
        if (absolute.contains("mime_type=video") || absolute.contains("mime_type=audio")) return true
        if (absolute.contains("videoplayback")) return true
        return false
    }

    private fun addCandidate(target: LinkedHashSet<String>, baseUrl: String, raw: String) {
        val cleaned = cleanCandidate(raw) ?: return
        val absolute = resolveAgainst(baseUrl, cleaned)
        val final = cleanCandidate(absolute) ?: return
        if (!isValidHttpUrl(final)) return
        if (!looksLikeMediaUrl(final)) return
        target.add(final)
    }

    private fun parseAttributes(tag: String): Map<String, String> {
        val map = HashMap<String, String>()
        for (m in ATTR_REGEX.findAll(tag)) {
            val name = m.groupValues[1].lowercase(Locale.US)
            val value = m.groups[2]?.value ?: m.groups[3]?.value ?: m.groups[4]?.value ?: ""
            map[name] = decodeEntities(value)
        }
        return map
    }

    private fun resolveAgainst(baseUrl: String, ref: String): String {
        return try {
            URI(baseUrl).resolve(ref).toString()
        } catch (_: Throwable) {
            try {
                URL(URL(baseUrl), ref).toString()
            } catch (_: Throwable) {
                ref
            }
        }
    }

    private fun openConnection(url: String): HttpURLConnection {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = CONNECT_TIMEOUT_MS
        conn.readTimeout = READ_TIMEOUT_MS
        conn.setRequestProperty("User-Agent", CHROME_UA)
        return conn
    }

    private fun readLimited(input: InputStream, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0
        input.use { stream ->
            while (total < maxBytes) {
                val read = stream.read(buf, 0, minOf(buf.size, maxBytes - total))
                if (read <= 0) break
                out.write(buf, 0, read)
                total += read
            }
        }
        return out.toByteArray()
    }

    private fun needsRedirectCheck(url: String): Boolean {
        val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return false
        val host = uri.host?.lowercase(Locale.US).orEmpty()
        if (isShortenerHost(host)) return true
        val path = uri.path.orEmpty()
        return ((host.startsWith("google.") || host.startsWith("www.google.")) && path == "/url") ||
            (host.endsWith("youtube.com") && path == "/redirect")
    }

    private fun isShortenerHost(host: String): Boolean {
        val h = host.lowercase(Locale.US)
        return SHORTENER_HOSTS.contains(h)
    }
}
