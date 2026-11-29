package it.mio.iptv

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.CookieManager
import java.net.CookiePolicy
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.net.URL
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.GZIPInputStream

/**
 * Proxy HTTP locale (127.0.0.1) ad alta stabilità per dirette IPTV (.m3u8 e .ts):
 *
 * - Modalità HLS pass-through validante (/hls/<id>/stream.m3u8 + /hls/<id>/res/<tok>):
 *   Avvio istantaneo (< 1 ms, nessun blocco sul thread UI e nessun timeout bloccato).
 *   Mantiene intatta la struttura RFC 8216 della playlist (inclusi #EXT-X-MEDIA-SEQUENCE,
 *   #EXT-X-KEY, #EXT-X-MAP, multi-audio, fMP4, gzip), così ExoPlayer (HlsMediaSource)
 *   lavora col suo demuxer HLS nativo senza mai bloccarsi in buffering.
 *   In più:
 *   1) Anti-regressione sequenza: non restituisce MAI una playlist con #EXT-X-MEDIA-SEQUENCE
 *      minore della precedente (elimina i salti indietro).
 *   2) Rinnovo silenzioso route/token dall'URL originale su 401/403/404/410/429/509 o playlist
 *      ferma, con rotazione User-Agent per linee Xtream condivise (HTTP 509/403).
 *   3) Cache RAM LRU (~20 MB) per i segmenti già scaricati (nessuna connessione doppia
 *      su account Xtream condivisi) + supporto Range/206 per fMP4/byterange.
 *   4) Scarta pagine HTML restituite con HTTP 200 al posto dei segmenti video.
 *
 * - Modalità MPEG-TS continuo (/ts/<id>/live.ts):
 *   Buffer locale in RAM (~6 MB) + riconnessione silenziosa su chiusura TCP del server
 *   con deduplica su PTS video a 33 bit e ripartenza pulita su keyframe IDR + PAT/PMT.
 *   Rileva loop di kick su linee condivise (>= 4 drop in 30 s) per delegare il failover.
 *   Fail-fast HTTP 503 se il server non invia dati entro 8 s (mai 200 OK vuoto).
 */
class LiveStreamProxy {

    companion object {
        private const val TS_PACKET_SIZE = 188
        private const val TS_QUEUE_CHUNKS = 384 // ~6 MB di buffer RAM elastico a chunk da 16 KB
        private const val CHUNK_SIZE = 16 * 1024
        private const val PTS_CLOCK = 90_000L
        private const val PTS_MASK = 0x1FFFFFFFFL
        private const val PTS_HALF = 0x100000000L
        private const val PTS_WRAP = 0x200000000L
        private const val MAX_DROP_BYTES_ON_RECONNECT = 24L * 1024L * 1024L

        private const val MAX_RES_MAP = 512
        private const val MAX_SEG_CACHE_ITEMS = 10
        private const val MAX_SEG_CACHE_BYTES = 20 * 1024 * 1024
        private const val MAX_CACHEABLE_SEG_BYTES = 6 * 1024 * 1024

        private val VOD_EXTS = setOf(".mp4", ".mkv", ".avi", ".mov", ".webm", ".flv", ".m4v", ".mp3", ".aac", ".mpd")
        private val BYPASS_HOSTS = listOf("mediaset.net", "rai.it", "raiplay", "akamaized.net", "cloudfront.net", "sky.it")
        private val FALLBACK_UAS = listOf(
            "VLC/3.0.20 LibVLC/3.0.20",
            "TiviMate/4.7.0 (Linux; Android 12; AFTSSS Build/NS6316)",
            "IPTV Smarters Pro/3.1.5 (Linux; Android 13; SM-S918B)",
            "VegetaTV/1.0",
            "Lavf/60.16.100"
        )
        private val URI_ATTR_RE = Regex("""URI=(?:"([^"]+)"|'([^']+)')""", RegexOption.IGNORE_CASE)

        fun shouldProxy(url: String, isHls: Boolean): Boolean {
            val low = url.substringBefore('?').lowercase(Locale.ROOT)
            if (!low.startsWith("http://") && !low.startsWith("https://")) return false
            if (VOD_EXTS.any { low.endsWith(it) }) return false
            if (".isml/" in low) return false
            val host = try { (URI(url).host ?: "").lowercase(Locale.ROOT) } catch (_: Exception) { "" }
            if (BYPASS_HOSTS.any { host.endsWith(it) }) return false
            return isHls || low.endsWith(".m3u8") || low.endsWith(".ts") || low.contains("/live/")
        }

        private fun buildUaRing(primary: String): List<String> {
            val out = ArrayList<String>(FALLBACK_UAS.size + 1)
            if (primary.isNotBlank()) out.add(primary)
            for (u in FALLBACK_UAS) {
                if (u !in out) out.add(u)
            }
            return out
        }

        private fun looksLikeHtml(bytes: ByteArray, len: Int = bytes.size): Boolean {
            val n = minOf(len, 256)
            var i = 0
            while (i < n && (bytes[i] == ' '.code.toByte() || bytes[i] == '\t'.code.toByte() ||
                    bytes[i] == '\r'.code.toByte() || bytes[i] == '\n'.code.toByte())
            ) i++
            if (i >= n) return false
            val head = String(bytes, i, minOf(32, n - i), Charsets.US_ASCII).lowercase(Locale.ROOT)
            return head.startsWith("<!doctype") || head.startsWith("<html") || head.startsWith("<head") || head.startsWith("<body")
        }

        private fun ptsDiff(newPts: Long, oldPts: Long): Long {
            var d = (newPts - oldPts) and PTS_MASK
            if (d >= PTS_HALF) d -= PTS_WRAP
            return d
        }

        private fun packetPid(buf: ByteArray, off: Int): Int =
            ((buf[off + 1].toInt() and 0x1F) shl 8) or (buf[off + 2].toInt() and 0xFF)

        private fun isRandomAccess(buf: ByteArray, off: Int): Boolean {
            if (buf[off].toInt() != 0x47) return false
            val afc = (buf[off + 3].toInt() ushr 4) and 0x03
            if (afc >= 2) {
                val afLen = buf[off + 4].toInt() and 0xFF
                if (afLen >= 1 && (buf[off + 5].toInt() and 0x40) != 0) return true
            }
            // Fallback per encoder che non impostano random_access_indicator: SPS/IDR H.264 o VPS/IDR HEVC
            if ((buf[off + 1].toInt() and 0x40) == 0 || afc == 0 || afc == 2) return false
            var pos = off + 4
            if (afc == 3) {
                if (pos >= off + TS_PACKET_SIZE) return false
                pos += 1 + (buf[pos].toInt() and 0xFF)
            }
            if (pos + 12 >= off + TS_PACKET_SIZE) return false
            if (buf[pos].toInt() != 0 || buf[pos + 1].toInt() != 0 || buf[pos + 2].toInt() != 1) return false
            val streamId = buf[pos + 3].toInt() and 0xFF
            if (streamId !in 0xE0..0xEF) return false
            val pesHdrLen = buf[pos + 8].toInt() and 0xFF
            var p = pos + 9 + pesHdrLen
            val end = off + TS_PACKET_SIZE - 4
            while (p <= end) {
                if (buf[p].toInt() == 0 && buf[p + 1].toInt() == 0) {
                    val nalPos = when {
                        buf[p + 2].toInt() == 1 -> p + 3
                        p + 4 < off + TS_PACKET_SIZE && buf[p + 2].toInt() == 0 && buf[p + 3].toInt() == 1 -> p + 4
                        else -> -1
                    }
                    if (nalPos > 0 && nalPos < off + TS_PACKET_SIZE) {
                        val b = buf[nalPos].toInt() and 0xFF
                        val h264Nal = b and 0x1F
                        val hevcNal = (b ushr 1) and 0x3F
                        if (h264Nal == 5 || h264Nal == 7 || hevcNal in 19..21 || hevcNal == 32 || hevcNal == 33) {
                            return true
                        }
                        p = nalPos
                    }
                }
                p++
            }
            return false
        }

        private fun extractPmtPidFromPat(buf: ByteArray, off: Int): Int {
            if (buf[off].toInt() != 0x47 || packetPid(buf, off) != 0) return -1
            if ((buf[off + 1].toInt() and 0x40) == 0) return -1
            val afc = (buf[off + 3].toInt() ushr 4) and 0x03
            if (afc == 0 || afc == 2) return -1
            var pos = off + 4
            if (afc == 3) pos += 1 + (buf[pos].toInt() and 0xFF)
            if (pos + 1 >= off + TS_PACKET_SIZE) return -1
            val pointer = buf[pos].toInt() and 0xFF
            pos += 1 + pointer
            if (pos + 12 > off + TS_PACKET_SIZE) return -1
            if ((buf[pos].toInt() and 0xFF) != 0x00) return -1
            val secLen = ((buf[pos + 1].toInt() and 0x0F) shl 8) or (buf[pos + 2].toInt() and 0xFF)
            val end = minOf(off + TS_PACKET_SIZE, pos + 3 + secLen - 4)
            var p = pos + 8
            while (p + 4 <= end) {
                val progNum = ((buf[p].toInt() and 0xFF) shl 8) or (buf[p + 1].toInt() and 0xFF)
                val pid = ((buf[p + 2].toInt() and 0x1F) shl 8) or (buf[p + 3].toInt() and 0xFF)
                if (progNum != 0 && pid > 0) return pid
                p += 4
            }
            return -1
        }

        private fun extractVideoPts(buf: ByteArray, off: Int): Long {
            if (buf[off].toInt() != 0x47) return -1L
            val b1 = buf[off + 1].toInt() and 0xFF
            if ((b1 and 0x40) == 0) return -1L
            val afc = (buf[off + 3].toInt() ushr 4) and 0x03
            if (afc == 0 || afc == 2) return -1L
            var pos = off + 4
            if (afc == 3) {
                if (pos >= off + TS_PACKET_SIZE) return -1L
                pos += 1 + (buf[pos].toInt() and 0xFF)
            }
            if (pos + 14 > off + TS_PACKET_SIZE) return -1L
            if (buf[pos].toInt() != 0 || buf[pos + 1].toInt() != 0 || buf[pos + 2].toInt() != 1) return -1L
            val streamId = buf[pos + 3].toInt() and 0xFF
            if (streamId !in 0xE0..0xEF) return -1L
            val ptsDtsFlags = (buf[pos + 7].toInt() and 0xC0) ushr 6
            if ((ptsDtsFlags and 2) == 0) return -1L
            val p0 = buf[pos + 9].toLong() and 0xFF
            val p1 = buf[pos + 10].toLong() and 0xFF
            val p2 = buf[pos + 11].toLong() and 0xFF
            val p3 = buf[pos + 12].toLong() and 0xFF
            val p4 = buf[pos + 13].toLong() and 0xFF
            return ((p0 and 0x0E) shl 29) or
                (p1 shl 22) or
                ((p2 and 0xFE) shl 14) or
                (p3 shl 7) or
                (p4 ushr 1)
        }

        private fun resolveUri(baseUrl: String, ref: String): String = try {
            val r = ref.trim()
            when {
                r.startsWith("http://", ignoreCase = true) || r.startsWith("https://", ignoreCase = true) -> r
                r.startsWith("//") -> URI(baseUrl).scheme + ":" + r
                else -> URI(baseUrl).resolve(r).toString()
            }
        } catch (_: Exception) {
            ref.trim()
        }

        private fun segFileKey(url: String): String {
            val clean = url.substringBefore('?')
            return clean.substringAfterLast('/')
        }
    }

    private data class OpenResp(val conn: HttpURLConnection, val finalUrl: String, val code: Int)

    private fun openFollowingRedirects(
        startUrl: String,
        ua: String,
        headers: Map<String, String>,
        cookies: CookieManager,
        connectMs: Int,
        readMs: Int,
        accept: String,
        acceptEncoding: String,
        extraReqHeaders: Map<String, String> = emptyMap()
    ): OpenResp? {
        var cur = startUrl
        for (hop in 0..6) {
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(cur).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    connectTimeout = connectMs
                    readTimeout = readMs
                    setRequestProperty("User-Agent", ua)
                    setRequestProperty("Accept", accept)
                    setRequestProperty("Accept-Encoding", acceptEncoding)
                    setRequestProperty("Cache-Control", "no-cache")
                    setRequestProperty("Pragma", "no-cache")
                    setRequestProperty("Connection", "keep-alive")
                    for ((k, v) in headers) {
                        if (!k.equals("User-Agent", ignoreCase = true)) setRequestProperty(k, v)
                    }
                    for ((k, v) in extraReqHeaders) {
                        setRequestProperty(k, v)
                    }
                    try {
                        val uri = URI(cur)
                        val ck = cookies.get(uri, emptyMap())["Cookie"]
                        if (!ck.isNullOrEmpty()) setRequestProperty("Cookie", ck.joinToString("; "))
                    } catch (_: Exception) {
                    }
                }
                val code = conn.responseCode
                try {
                    cookies.put(URI(cur), conn.headerFields)
                } catch (_: Exception) {
                }
                if (code in listOf(301, 302, 303, 307, 308)) {
                    val loc = conn.getHeaderField("Location")
                    conn.disconnect()
                    if (loc.isNullOrBlank()) return null
                    cur = resolveUri(cur, loc)
                    continue
                }
                return OpenResp(conn, cur, code)
            } catch (_: Throwable) {
                try { conn?.disconnect() } catch (_: Throwable) {}
                return null
            }
        }
        return null
    }

    private fun readTextBounded(conn: HttpURLConnection, stopCheck: () -> Boolean, maxBytes: Int = 512 * 1024): String {
        val raw = conn.inputStream
        val enc = conn.contentEncoding?.lowercase(Locale.ROOT).orEmpty()
        val inp: InputStream = if ("gzip" in enc) GZIPInputStream(raw) else raw
        return inp.use { stream ->
            val baos = ByteArrayOutputStream(16 * 1024)
            val buf = ByteArray(8192)
            var total = 0
            while (!stopCheck() && total < maxBytes) {
                val n = stream.read(buf)
                if (n <= 0) break
                baos.write(buf, 0, n)
                total += n
            }
            baos.toString("UTF-8")
        }
    }

    private interface Session {
        val id: String
        fun start()
        fun stop()
        fun handle(method: String, path: String, reqHeaders: Map<String, String>, out: OutputStream)
    }

    private data class ResEntry(
        val upstreamUrl: String,
        val trackKey: String,
        val segSeq: Long,
        val isSegment: Boolean
    )

    private data class CachedSeg(val bytes: ByteArray, val contentType: String)

    private class TrackState(var upstreamUrl: String, val variantIndex: Int = -1) {
        var activeUrl: String = upstreamUrl
        var lastGoodSeq: Long = -1L
        var lastGoodEndSeq: Long = -1L
        var seqOffset: Long = 0L
        var discontinuitySeq: Int = 0
        var discontinuityAtKey: String = ""
        var lastGoodLastSegKey: String = ""
        var lastGoodBody: ByteArray? = null
        var lastTargetDurationSec: Int = 6
        var lastAdvancedAt: Long = System.currentTimeMillis()
        var isVod: Boolean = false
        // Mappa seq -> upstreamUrl e filename -> upstreamUrl dell'ultima playlist valida (per recupero 403/404 segmento)
        var latestSeqMap: Map<Long, String> = emptyMap()
        var latestNameMap: Map<String, String> = emptyMap()
    }

    private data class MediaValidation(
        val ok: Boolean,
        val isVod: Boolean,
        val targetDurationSec: Int,
        val mediaSequence: Long,
        val segUrls: List<String>,
        val rewrittenBytes: ByteArray
    )

    /**
     * Sessione HLS pass-through validante (/hls/<id>/stream.m3u8, /hls/<id>/pl/<tok>.m3u8, /hls/<id>/res/<tok>):
     * - Preserva intatti tutti i tag HLS RFC 8216 (#EXT-X-MEDIA-SEQUENCE, #EXT-X-KEY, #EXT-X-MAP, multi-audio)
     * - Blocca regressioni di sequenza (niente salti indietro!)
     * - Rinnova silenziosamente token/redirect 302 dall'URL radice su 401/403/404/410/429/509 o playlist ferma
     * - Ruota User-Agent su 403/429/509 (linee condivise)
     * - Cache RAM LRU dei segmenti già scaricati (nessuna doppia connessione)
     */
    private inner class HlsProxySession(
        override val id: String,
        private val localPort: Int,
        private val entryUrl: String,
        primaryUa: String,
        private val headers: Map<String, String>
    ) : Session {

        @Volatile private var stopped = false
        private val cookies = CookieManager(null, CookiePolicy.ACCEPT_ALL)
        private val uaRing = buildUaRing(primaryUa)
        @Volatile private var uaIdx = 0
        private val curUa: String get() = uaRing[uaIdx % uaRing.size]
        private fun rotateUa() { uaIdx = (uaIdx + 1) % uaRing.size }

        private val tokSeq = AtomicInteger(0)
        private val tracks = ConcurrentHashMap<String, TrackState>()
        private val resLock = Any()
        private val resByToken = object : LinkedHashMap<String, ResEntry>(128, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ResEntry>?): Boolean =
                size > MAX_RES_MAP
        }
        private val tokenByUrl = object : LinkedHashMap<String, String>(128, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean =
                size > MAX_RES_MAP
        }

        private val cacheLock = Any()
        private val segCache = LinkedHashMap<String, CachedSeg>(16, 0.75f, true)
        private var segCacheBytes = 0
        private val activeConns = ConcurrentHashMap.newKeySet<HttpURLConnection>()

        override fun start() {
            tracks["root"] = TrackState(entryUrl)
        }

        override fun stop() {
            stopped = true
            val it = activeConns.iterator()
            while (it.hasNext()) {
                val c = it.next()
                it.remove()
                try { c.disconnect() } catch (_: Throwable) {}
            }
            synchronized(cacheLock) {
                segCache.clear()
                segCacheBytes = 0
            }
        }

        private fun basePrefix(): String = "http://127.0.0.1:$localPort/hls/$id"

        private fun registerResource(upstreamUrl: String, trackKey: String, segSeq: Long, isSegment: Boolean): String {
            synchronized(resLock) {
                val existing = tokenByUrl[upstreamUrl]
                if (existing != null) {
                    resByToken[existing] = ResEntry(upstreamUrl, trackKey, segSeq, isSegment)
                    return existing
                }
                val tok = "r${tokSeq.incrementAndGet()}"
                tokenByUrl[upstreamUrl] = tok
                resByToken[tok] = ResEntry(upstreamUrl, trackKey, segSeq, isSegment)
                return tok
            }
        }

        private fun registerSubPlaylist(upstreamUrl: String, variantIndex: Int = -1): String {
            synchronized(resLock) {
                val existing = tokenByUrl["pl:$upstreamUrl"]
                if (existing != null && tracks.containsKey(existing)) return existing
                val tok = "p${tokSeq.incrementAndGet()}"
                tokenByUrl["pl:$upstreamUrl"] = tok
                tracks[tok] = TrackState(upstreamUrl, variantIndex)
                return tok
            }
        }

        private fun lookupResource(tok: String): ResEntry? = synchronized(resLock) { resByToken[tok] }

        private fun getCachedSeg(url: String): CachedSeg? = synchronized(cacheLock) { segCache[url] }

        private fun putCachedSeg(url: String, seg: CachedSeg) {
            if (seg.bytes.size > MAX_CACHEABLE_SEG_BYTES) return
            synchronized(cacheLock) {
                segCache.remove(url)?.let { segCacheBytes -= it.bytes.size }
                segCache[url] = seg
                segCacheBytes += seg.bytes.size
                val it = segCache.entries.iterator()
                while ((segCache.size > MAX_SEG_CACHE_ITEMS || segCacheBytes > MAX_SEG_CACHE_BYTES) && it.hasNext()) {
                    val old = it.next()
                    if (old.key == url) continue
                    segCacheBytes -= old.value.bytes.size
                    it.remove()
                }
            }
        }

        private fun fetchPlaylistRaw(url: String): Triple<Int, String, String> {
            if (stopped) return Triple(0, url, "")
            val resp = openFollowingRedirects(
                startUrl = url,
                ua = curUa,
                headers = headers,
                cookies = cookies,
                connectMs = 5_000,
                readMs = 8_000,
                accept = "application/vnd.apple.mpegurl, application/x-mpegURL, */*",
                acceptEncoding = "gzip"
            ) ?: return Triple(0, url, "")
            activeConns.add(resp.conn)
            var cleanDone = false
            return try {
                val code = resp.code
                val finalUrl = resp.finalUrl
                val body = if (code in 200..299) {
                    readTextBounded(resp.conn, { stopped })
                } else {
                    try { resp.conn.errorStream?.use { it.readBytes() } } catch (_: Throwable) {}
                    ""
                }
                cleanDone = !stopped
                Triple(code, finalUrl, body)
            } catch (_: Throwable) {
                Triple(0, resp.finalUrl, "")
            } finally {
                activeConns.remove(resp.conn)
                // Non chiamare disconnect() se la risposta è stata drenata pulitamente:
                // preserva il pool TCP Keep-Alive verso il server Xtream
                if (!cleanDone) try { resp.conn.disconnect() } catch (_: Throwable) {}
            }
        }

        private fun rewriteUriAttrs(line: String, baseUrl: String, trackKey: String, asPlaylist: Boolean): String {
            return URI_ATTR_RE.replace(line) { m ->
                val rawUri = m.groupValues[1].ifEmpty { m.groupValues[2] }
                val abs = resolveUri(baseUrl, rawUri)
                val localUrl = if (asPlaylist) {
                    val tok = registerSubPlaylist(abs)
                    "${basePrefix()}/pl/$tok.m3u8"
                } else {
                    val tok = registerResource(abs, trackKey, -1L, isSegment = false)
                    "${basePrefix()}/res/$tok"
                }
                "URI=\"$localUrl\""
            }
        }

        private fun extractMasterVariants(body: String, baseUrl: String): List<String> {
            val out = ArrayList<String>()
            var nextIsVariant = false
            for (rawLine in body.lineSequence()) {
                val trimmed = rawLine.trim()
                if (trimmed.isEmpty()) continue
                when {
                    trimmed.startsWith("#EXT-X-STREAM-INF", ignoreCase = true) -> nextIsVariant = true
                    trimmed.startsWith("#") -> {}
                    nextIsVariant -> {
                        out.add(resolveUri(baseUrl, trimmed))
                        nextIsVariant = false
                    }
                }
            }
            return out
        }

        private fun refreshVariantFromMaster(variantIndex: Int): String? {
            if (variantIndex < 0) return null
            val (code, finalUrl, body) = fetchPlaylistRaw(entryUrl)
            if (code !in 200..299 || !body.contains("#EXT-X-STREAM-INF", ignoreCase = true)) return null
            val vars = extractMasterVariants(body, finalUrl)
            if (vars.isEmpty()) return null
            return vars.getOrElse(variantIndex) { vars.last() }
        }

        private fun rewriteMasterPlaylist(body: String, baseUrl: String): ByteArray {
            val sb = StringBuilder(body.length + 512)
            var nextIsVariant = false
            var varIdx = 0
            for (rawLine in body.lineSequence()) {
                val line = rawLine.trimEnd('\r')
                val trimmed = line.trim()
                if (trimmed.isEmpty()) continue
                when {
                    trimmed.startsWith("#EXT-X-STREAM-INF", ignoreCase = true) -> {
                        sb.append(trimmed).append('\n')
                        nextIsVariant = true
                    }
                    trimmed.startsWith("#EXT-X-MEDIA", ignoreCase = true) ||
                        trimmed.startsWith("#EXT-X-I-FRAME-STREAM-INF", ignoreCase = true) -> {
                        sb.append(rewriteUriAttrs(trimmed, baseUrl, "root", asPlaylist = true)).append('\n')
                        nextIsVariant = false
                    }
                    trimmed.startsWith("#") -> {
                        sb.append(trimmed).append('\n')
                    }
                    nextIsVariant -> {
                        val abs = resolveUri(baseUrl, trimmed)
                        val tok = registerSubPlaylist(abs, varIdx++)
                        sb.append("${basePrefix()}/pl/$tok.m3u8").append('\n')
                        nextIsVariant = false
                    }
                    else -> {
                        val abs = resolveUri(baseUrl, trimmed)
                        val tok = registerSubPlaylist(abs)
                        sb.append("${basePrefix()}/pl/$tok.m3u8").append('\n')
                    }
                }
            }
            return sb.toString().toByteArray(Charsets.UTF_8)
        }

        private fun parseAndRewriteMediaPlaylist(
            body: String,
            baseUrl: String,
            trackKey: String,
            seqOffset: Long = 0L,
            discontinuitySeq: Int = 0,
            discontinuityAtKey: String = ""
        ): MediaValidation {
            var td = 6
            var rawSeq = -1L
            val hasEndList = body.contains("#EXT-X-ENDLIST", ignoreCase = true)
            var isVod = hasEndList
            val segUrls = ArrayList<String>()
            val sb = StringBuilder(body.length + 1024)
            var pendingSegMeta: StringBuilder? = null
            var segIndex = 0
            var sawExtM3u = false
            var sawMediaSeq = false
            var sawDiscSeq = false
            var discInserted = false
            var prevLineWasDisc = false

            for (rawLine in body.lineSequence()) {
                val trimmed = rawLine.trim()
                if (trimmed.isEmpty()) continue
                when {
                    trimmed.startsWith("#EXTM3U", ignoreCase = true) -> {
                        sawExtM3u = true
                        prevLineWasDisc = false
                        sb.append(trimmed).append('\n')
                    }
                    // Su dirette live (senza #EXT-X-ENDLIST) ometti PLAYLIST-TYPE:EVENT e EXT-X-START:
                    // altrimenti ExoPlayer parte dall'inizio della finestra (anche 1-2 minuti indietro)
                    !hasEndList && trimmed.startsWith("#EXT-X-PLAYLIST-TYPE:", ignoreCase = true) &&
                        trimmed.contains("EVENT", ignoreCase = true) -> {
                        prevLineWasDisc = false
                    }
                    !hasEndList && trimmed.startsWith("#EXT-X-START:", ignoreCase = true) -> {
                        prevLineWasDisc = false
                    }
                    trimmed.startsWith("#EXT-X-TARGETDURATION:", ignoreCase = true) -> {
                        val v = trimmed.substringAfter(':').trim().toDoubleOrNull()?.toInt()
                        if (v != null && v in 1..60) td = v
                        prevLineWasDisc = false
                        sb.append(trimmed).append('\n')
                    }
                    trimmed.startsWith("#EXT-X-MEDIA-SEQUENCE:", ignoreCase = true) -> {
                        rawSeq = trimmed.substringAfter(':').trim().toLongOrNull() ?: rawSeq
                        sawMediaSeq = true
                        prevLineWasDisc = false
                        val outSeq = if (rawSeq >= 0L) rawSeq + seqOffset else rawSeq
                        if (outSeq >= 0L) {
                            sb.append("#EXT-X-MEDIA-SEQUENCE:").append(outSeq).append('\n')
                        } else {
                            sb.append(trimmed).append('\n')
                        }
                    }
                    trimmed.startsWith("#EXT-X-DISCONTINUITY-SEQUENCE:", ignoreCase = true) -> {
                        sawDiscSeq = true
                        prevLineWasDisc = false
                        val orig = trimmed.substringAfter(':').trim().toIntOrNull() ?: 0
                        sb.append("#EXT-X-DISCONTINUITY-SEQUENCE:").append(orig + discontinuitySeq).append('\n')
                    }
                    trimmed.startsWith("#EXT-X-ENDLIST", ignoreCase = true) -> {
                        isVod = true
                        prevLineWasDisc = false
                        sb.append(trimmed).append('\n')
                    }
                    trimmed.startsWith("#EXT-X-KEY", ignoreCase = true) ||
                        trimmed.startsWith("#EXT-X-MAP", ignoreCase = true) -> {
                        val rewritten = rewriteUriAttrs(trimmed, baseUrl, trackKey, asPlaylist = false)
                        if (pendingSegMeta != null) pendingSegMeta.append(rewritten).append('\n')
                        else sb.append(rewritten).append('\n')
                    }
                    trimmed.startsWith("#EXTINF:", ignoreCase = true) -> {
                        if (pendingSegMeta == null) pendingSegMeta = StringBuilder(128)
                        pendingSegMeta.append(trimmed).append('\n')
                    }
                    trimmed.startsWith("#") -> {
                        if (trimmed.equals("#EXT-X-DISCONTINUITY", ignoreCase = true)) {
                            prevLineWasDisc = true
                        }
                        if (pendingSegMeta != null) pendingSegMeta.append(trimmed).append('\n')
                        else sb.append(trimmed).append('\n')
                    }
                    pendingSegMeta != null -> {
                        if (!sawDiscSeq && discontinuitySeq > 0) {
                            sb.append("#EXT-X-DISCONTINUITY-SEQUENCE:").append(discontinuitySeq).append('\n')
                            sawDiscSeq = true
                        }
                        if (!sawMediaSeq && seqOffset > 0L) {
                            sb.append("#EXT-X-MEDIA-SEQUENCE:").append(seqOffset).append('\n')
                            sawMediaSeq = true
                        }
                        val abs = resolveUri(baseUrl, trimmed)
                        val effBase = if (rawSeq >= 0L) rawSeq + seqOffset else if (seqOffset > 0L) seqOffset else -1L
                        val segSeq = if (effBase >= 0L) effBase + segIndex else -1L
                        segIndex++
                        segUrls.add(abs)
                        if (!discInserted && !prevLineWasDisc && discontinuityAtKey.isNotEmpty() &&
                            segFileKey(abs) == discontinuityAtKey
                        ) {
                            sb.append("#EXT-X-DISCONTINUITY\n")
                            discInserted = true
                        }
                        prevLineWasDisc = false
                        sb.append(pendingSegMeta)
                        pendingSegMeta = null
                        val tok = registerResource(abs, trackKey, segSeq, isSegment = true)
                        sb.append("${basePrefix()}/res/$tok").append('\n')
                    }
                }
            }
            if (pendingSegMeta != null) sb.append(pendingSegMeta)
            val ok = sawExtM3u && segUrls.isNotEmpty()
            return MediaValidation(
                ok = ok,
                isVod = isVod,
                targetDurationSec = td,
                mediaSequence = rawSeq,
                segUrls = segUrls,
                rewrittenBytes = sb.toString().toByteArray(Charsets.UTF_8)
            )
        }

        /** Aggiorna una traccia playlist (con retry/root-refresh, anti-regressione e riallineamento cambio token/edge). */
        private fun refreshTrackPlaylist(trackKey: String, forceRoot: Boolean): Pair<Int, ByteArray?> {
            val st = tracks[trackKey] ?: return 404 to null
            synchronized(st) {
                var tryRoot = forceRoot
                var lastCode = 502

                for (attempt in 0..2) {
                    if (stopped) return 503 to null
                    if (tryRoot && trackKey != "root" && st.variantIndex >= 0) {
                        val freshVar = refreshVariantFromMaster(st.variantIndex)
                        if (freshVar != null) {
                            st.upstreamUrl = freshVar
                            st.activeUrl = freshVar
                        }
                    }
                    val fetchUrl = if (tryRoot) st.upstreamUrl else st.activeUrl
                    val (code, finalUrl, body) = fetchPlaylistRaw(fetchUrl)
                    lastCode = if (code > 0) code else 502

                    val validM3u = code in 200..299 && body.contains("#EXTM3U", ignoreCase = true)
                    if (!validM3u) {
                        if (code in listOf(401, 403, 404, 410, 429, 509)) {
                            try { cookies.cookieStore.removeAll() } catch (_: Throwable) {}
                        }
                        if (code in listOf(403, 429, 509)) rotateUa()
                        if (!tryRoot) {
                            tryRoot = true
                            st.activeUrl = st.upstreamUrl
                            continue
                        }
                        if (code in listOf(403, 429, 509) && attempt < 2) {
                            continue
                        }
                        // Se la playlist è già partita e ha solo un blip transitorio, serviamo l'ultima buona per <= 14 s
                        val cached = st.lastGoodBody
                        if (cached != null && !st.isVod && System.currentTimeMillis() - st.lastAdvancedAt < 14_000L) {
                            return 200 to cached
                        }
                        val retCode = if (code in listOf(401, 403, 404, 410)) code else 503
                        return retCode to null
                    }

                    // Master playlist (multi-bitrate / multi-audio): riscrivi tutte le varianti/rendition
                    if (body.contains("#EXT-X-STREAM-INF", ignoreCase = true)) {
                        st.activeUrl = finalUrl
                        return 200 to rewriteMasterPlaylist(body, finalUrl)
                    }

                    var parsed = parseAndRewriteMediaPlaylist(
                        body = body,
                        baseUrl = finalUrl,
                        trackKey = trackKey,
                        seqOffset = st.seqOffset,
                        discontinuitySeq = st.discontinuitySeq,
                        discontinuityAtKey = st.discontinuityAtKey
                    )
                    if (!parsed.ok) {
                        if (!tryRoot) {
                            tryRoot = true
                            st.activeUrl = st.upstreamUrl
                            continue
                        }
                        return 502 to null
                    }

                    val now = System.currentTimeMillis()
                    val rawSeq = parsed.mediaSequence
                    var effSeq = if (rawSeq >= 0L) rawSeq + st.seqOffset else -1L
                    val firstSegKey = segFileKey(parsed.segUrls.first())
                    val lastSegKey = segFileKey(parsed.segUrls.last())
                    var needRewrite = false

                    // Se il segmento su cui era marcata una discontinuità è uscito dalla finestra,
                    // promuovi EXT-X-DISCONTINUITY-SEQUENCE (+1) per conformità RFC 8216
                    if (st.discontinuityAtKey.isNotEmpty() &&
                        parsed.segUrls.none { segFileKey(it) == st.discontinuityAtKey }
                    ) {
                        st.discontinuitySeq++
                        st.discontinuityAtKey = ""
                        needRewrite = true
                    }

                    // GUARDIA ANTI-SALTI INDIETRO + RIALLINEAMENTO TRASPARENTE SU CAMBIO EDGE/TOKEN (~60s)
                    if (!parsed.isVod && st.lastGoodSeq >= 0L && rawSeq >= 0L && effSeq < st.lastGoodSeq) {
                        val isBrandNewSegments = lastSegKey.isNotEmpty() && lastSegKey !in st.latestNameMap
                        if (!tryRoot && !isBrandNewSegments) {
                            tryRoot = true
                            st.activeUrl = st.upstreamUrl
                            continue
                        }
                        if (isBrandNewSegments) {
                            // Il server ha ruotato token/edge resettando MEDIA-SEQUENCE con segmenti nuovi:
                            // riallinea monotonicamente la sequenza e segnala EXT-X-DISCONTINUITY (zero 503 / zero rotella!)
                            if (st.discontinuityAtKey.isNotEmpty()) st.discontinuitySeq++
                            val nextStart = maxOf(st.lastGoodEndSeq, st.lastGoodSeq + 1L)
                            st.seqOffset = nextStart - rawSeq
                            st.discontinuityAtKey = firstSegKey
                            effSeq = nextStart
                            needRewrite = true
                        } else {
                            // Vero load-balancer rimasto 1-2 segmenti indietro sugli stessi segmenti già visti
                            val regression = st.lastGoodSeq - effSeq
                            if (regression <= 25L && st.lastGoodBody != null && now - st.lastAdvancedAt < 14_000L) {
                                return 200 to st.lastGoodBody
                            }
                            if (!tryRoot) {
                                tryRoot = true
                                st.activeUrl = st.upstreamUrl
                                continue
                            }
                            return 503 to null
                        }
                    } else if (!parsed.isVod && st.lastGoodEndSeq > 0L && effSeq > st.lastGoodEndSeq + 15L &&
                        firstSegKey.isNotEmpty() && firstSegKey !in st.latestNameMap
                    ) {
                        // Cambio edge con sequenza saltata molto in avanti: inserisci EXT-X-DISCONTINUITY pulita
                        if (st.discontinuityAtKey.isNotEmpty()) st.discontinuitySeq++
                        st.discontinuityAtKey = firstSegKey
                        needRewrite = true
                    }

                    if (needRewrite) {
                        parsed = parseAndRewriteMediaPlaylist(
                            body = body,
                            baseUrl = finalUrl,
                            trackKey = trackKey,
                            seqOffset = st.seqOffset,
                            discontinuitySeq = st.discontinuitySeq,
                            discontinuityAtKey = st.discontinuityAtKey
                        )
                    }

                    // Controllo playlist ferma (token scaduto / edge congelato): rinnova da root prima che il buffer si svuoti
                    val advanced = st.lastGoodBody == null ||
                        parsed.isVod ||
                        (effSeq >= 0L && st.lastGoodSeq >= 0L && effSeq > st.lastGoodSeq) ||
                        (lastSegKey.isNotEmpty() && lastSegKey != st.lastGoodLastSegKey)

                    if (!advanced && !parsed.isVod) {
                        val staleMs = now - st.lastAdvancedAt
                        val staleTrigger = maxOf(9_000L, (st.lastTargetDurationSec * 1600L)).coerceAtMost(18_000L)
                        if (staleMs >= staleTrigger && !tryRoot) {
                            tryRoot = true
                            st.activeUrl = st.upstreamUrl
                            continue
                        }
                        if (staleMs > 30_000L) {
                            return 503 to null
                        }
                    } else {
                        st.lastAdvancedAt = now
                    }

                    // Aggiorna stato traccia + indici per recupero rapido dei segmenti su 403/404
                    st.activeUrl = finalUrl
                    st.isVod = parsed.isVod
                    st.lastTargetDurationSec = parsed.targetDurationSec
                    if (effSeq > st.lastGoodSeq) st.lastGoodSeq = effSeq
                    if (effSeq >= 0L) {
                        st.lastGoodEndSeq = maxOf(st.lastGoodEndSeq, effSeq + parsed.segUrls.size)
                    }
                    if (lastSegKey.isNotEmpty()) st.lastGoodLastSegKey = lastSegKey
                    st.lastGoodBody = parsed.rewrittenBytes

                    val seqMap = HashMap<Long, String>(parsed.segUrls.size * 2)
                    val nameMap = HashMap<String, String>(parsed.segUrls.size * 2)
                    for (i in parsed.segUrls.indices) {
                        val u = parsed.segUrls[i]
                        if (effSeq >= 0L) seqMap[effSeq + i] = u
                        val fn = segFileKey(u)
                        if (fn.isNotEmpty()) nameMap[fn] = u
                    }
                    st.latestSeqMap = seqMap
                    st.latestNameMap = nameMap
                    return 200 to parsed.rewrittenBytes
                }
                return lastCode to null
            }
        }

        private fun handleResource(
            method: String,
            tok: String,
            reqHeaders: Map<String, String>,
            out: OutputStream
        ) {
            val entry = lookupResource(tok)
            if (entry == null) {
                writeSimple(out, 404, "Not Found")
                return
            }
            val rangeHdr = reqHeaders["range"]
            val canUseCache = entry.isSegment && rangeHdr.isNullOrEmpty() && !method.equals("HEAD", ignoreCase = true)

            if (canUseCache) {
                getCachedSeg(entry.upstreamUrl)?.let { cached ->
                    writeBinaryResponse(out, 200, cached.contentType, cached.bytes)
                    return
                }
            }

            var targetUrl = entry.upstreamUrl
            for (attempt in 0..1) {
                if (stopped) return
                val extra = if (!rangeHdr.isNullOrEmpty()) mapOf("Range" to rangeHdr) else emptyMap()
                val resp = openFollowingRedirects(
                    startUrl = targetUrl,
                    ua = curUa,
                    headers = headers,
                    cookies = cookies,
                    connectMs = 5_000,
                    readMs = 12_000,
                    accept = "*/*",
                    acceptEncoding = "identity",
                    extraReqHeaders = extra
                )
                if (resp == null) {
                    if (attempt == 0 && entry.isSegment) {
                        val alt = tryRecoverSegmentUrl(entry)
                        if (alt != null) targetUrl = alt
                        try { Thread.sleep(250L) } catch (_: InterruptedException) { return }
                        continue
                    }
                    writeSimple(out, 502, "Bad Gateway")
                    return
                }
                activeConns.add(resp.conn)
                var cleanDone = false
                try {
                    val code = resp.code
                    if (code !in 200..299) {
                        try { resp.conn.errorStream?.use { it.readBytes() } } catch (_: Throwable) {}
                        cleanDone = !stopped
                        if (attempt == 0 && entry.isSegment &&
                            code in listOf(401, 403, 404, 410, 429, 500, 502, 503, 504, 509)
                        ) {
                            if (code in listOf(403, 429, 509)) rotateUa()
                            val alt = tryRecoverSegmentUrl(entry)
                            if (alt != null) {
                                targetUrl = alt
                                continue
                            }
                            if (code in listOf(403, 429, 500, 502, 503, 504, 509)) {
                                try { Thread.sleep(250L) } catch (_: InterruptedException) { return }
                                continue
                            }
                        }
                        // Se il canale era già in riproduzione e un singolo segmento è scaduto durante
                        // il rinnovo token/playlist (~60s), rispondi 503 così HlsMediaSource ricarica la
                        // playlist aggiornata invece di abortire la sessione
                        val alreadyPlaying = entry.isSegment && tracks[entry.trackKey]?.lastGoodBody != null
                        val outCode = when {
                            alreadyPlaying && code in listOf(401, 403, 404, 410) -> 503
                            code in 400..599 -> code
                            else -> 502
                        }
                        writeSimple(out, outCode, statusMessage(outCode))
                        return
                    }

                    val ct = resp.conn.contentType ?: if (entry.isSegment) "video/mp2t" else "application/octet-stream"
                    val contentRange = resp.conn.getHeaderField("Content-Range")
                    val acceptRanges = resp.conn.getHeaderField("Accept-Ranges")
                    val contentLen = resp.conn.contentLengthLong

                    if (method.equals("HEAD", ignoreCase = true)) {
                        try { resp.conn.inputStream?.close() } catch (_: Throwable) {}
                        cleanDone = !stopped
                        val sb = StringBuilder(256)
                        sb.append("HTTP/1.1 ").append(code).append(' ').append(statusMessage(code)).append("\r\n")
                        sb.append("Content-Type: ").append(ct).append("\r\n")
                        if (contentLen >= 0L) sb.append("Content-Length: ").append(contentLen).append("\r\n")
                        if (!contentRange.isNullOrEmpty()) sb.append("Content-Range: ").append(contentRange).append("\r\n")
                        if (!acceptRanges.isNullOrEmpty()) sb.append("Accept-Ranges: ").append(acceptRanges).append("\r\n")
                        sb.append("Cache-Control: no-store\r\nConnection: close\r\n\r\n")
                        out.write(sb.toString().toByteArray(Charsets.US_ASCII))
                        out.flush()
                        return
                    }

                    // Leggi il primo blocco prima di inviare HTTP 200 così possiamo respingere eventuali HTML-200
                    val firstBuf = ByteArray(16 * 1024)
                    resp.conn.inputStream.use { inp ->
                        val firstRead = inp.read(firstBuf)
                        if (firstRead <= 0) {
                            cleanDone = !stopped
                            if (attempt == 0 && entry.isSegment) {
                                try { Thread.sleep(200L) } catch (_: InterruptedException) { return }
                                return@use
                            }
                            writeSimple(out, 502, "Empty Upstream")
                            return
                        }
                        if (entry.isSegment && looksLikeHtml(firstBuf, firstRead)) {
                            if (attempt == 0) {
                                rotateUa()
                                val alt = tryRecoverSegmentUrl(entry)
                                if (alt != null) { targetUrl = alt; return@use }
                            }
                            writeSimple(out, 502, "Invalid Segment")
                            return
                        }

                        val sb = StringBuilder(256)
                        sb.append("HTTP/1.1 ").append(code).append(' ').append(statusMessage(code)).append("\r\n")
                        sb.append("Content-Type: ").append(ct).append("\r\n")
                        if (contentLen >= 0L) sb.append("Content-Length: ").append(contentLen).append("\r\n")
                        if (!contentRange.isNullOrEmpty()) sb.append("Content-Range: ").append(contentRange).append("\r\n")
                        if (!acceptRanges.isNullOrEmpty()) sb.append("Accept-Ranges: ").append(acceptRanges).append("\r\n")
                        sb.append("Cache-Control: no-store\r\nConnection: close\r\n\r\n")
                        out.write(sb.toString().toByteArray(Charsets.US_ASCII))
                        out.write(firstBuf, 0, firstRead)

                        val cacheBuf = if (canUseCache) ByteArrayOutputStream(maxOf(firstRead, 128 * 1024)).apply {
                            write(firstBuf, 0, firstRead)
                        } else null
                        var cacheOverflow = false
                        var total = firstRead

                        val buf = ByteArray(32 * 1024)
                        while (!stopped) {
                            val n = inp.read(buf)
                            if (n <= 0) {
                                cleanDone = true
                                break
                            }
                            out.write(buf, 0, n)
                            total += n
                            if (cacheBuf != null && !cacheOverflow) {
                                if (total <= MAX_CACHEABLE_SEG_BYTES) cacheBuf.write(buf, 0, n)
                                else cacheOverflow = true
                            }
                        }
                        out.flush()
                        if (cacheBuf != null && !cacheOverflow && !stopped) {
                            putCachedSeg(entry.upstreamUrl, CachedSeg(cacheBuf.toByteArray(), ct))
                        }
                        return
                    }
                } catch (_: Throwable) {
                    return
                } finally {
                    activeConns.remove(resp.conn)
                    // Preserva Keep-Alive TCP su EOF completato pulitamente; disconnetti solo su errori/interruzione
                    if (!cleanDone) try { resp.conn.disconnect() } catch (_: Throwable) {}
                }
            }
        }

        private fun tryRecoverSegmentUrl(entry: ResEntry): String? {
            val (code, _) = refreshTrackPlaylist(entry.trackKey, forceRoot = true)
            if (code != 200) return null
            val st = tracks[entry.trackKey] ?: return null
            if (entry.segSeq >= 0L) {
                st.latestSeqMap[entry.segSeq]?.let { if (it != entry.upstreamUrl) return it }
            }
            val fn = segFileKey(entry.upstreamUrl)
            if (fn.isNotEmpty()) {
                st.latestNameMap[fn]?.let { if (it != entry.upstreamUrl) return it }
            }
            return null
        }

        private fun writeBinaryResponse(out: OutputStream, code: Int, contentType: String, bytes: ByteArray) {
            val hdr = "HTTP/1.1 $code ${statusMessage(code)}\r\n" +
                "Content-Type: $contentType\r\n" +
                "Content-Length: ${bytes.size}\r\n" +
                "Cache-Control: no-store\r\n" +
                "Connection: close\r\n\r\n"
            out.write(hdr.toByteArray(Charsets.US_ASCII))
            out.write(bytes)
            out.flush()
        }

        override fun handle(method: String, path: String, reqHeaders: Map<String, String>, out: OutputStream) {
            val parts = path.trimStart('/').split('/')
            // /hls/<sid>/stream.m3u8
            if (parts.size == 3 && parts[2] == "stream.m3u8") {
                val (code, body) = refreshTrackPlaylist("root", forceRoot = false)
                if (code != 200 || body == null) {
                    writeSimple(out, code, statusMessage(code))
                    return
                }
                val hdr = "HTTP/1.1 200 OK\r\n" +
                    "Content-Type: application/vnd.apple.mpegurl; charset=utf-8\r\n" +
                    "Content-Length: ${body.size}\r\n" +
                    "Cache-Control: no-cache\r\n" +
                    "Connection: close\r\n\r\n"
                out.write(hdr.toByteArray(Charsets.US_ASCII))
                if (!method.equals("HEAD", ignoreCase = true)) out.write(body)
                out.flush()
                return
            }
            // /hls/<sid>/pl/<tok>.m3u8
            if (parts.size == 4 && parts[2] == "pl") {
                val tok = parts[3].removeSuffix(".m3u8")
                val (code, body) = refreshTrackPlaylist(tok, forceRoot = false)
                if (code != 200 || body == null) {
                    writeSimple(out, code, statusMessage(code))
                    return
                }
                val hdr = "HTTP/1.1 200 OK\r\n" +
                    "Content-Type: application/vnd.apple.mpegurl; charset=utf-8\r\n" +
                    "Content-Length: ${body.size}\r\n" +
                    "Cache-Control: no-cache\r\n" +
                    "Connection: close\r\n\r\n"
                out.write(hdr.toByteArray(Charsets.US_ASCII))
                if (!method.equals("HEAD", ignoreCase = true)) out.write(body)
                out.flush()
                return
            }
            // /hls/<sid>/res/<tok>
            if (parts.size == 4 && parts[2] == "res") {
                handleResource(method, parts[3], reqHeaders, out)
                return
            }
            writeSimple(out, 404, "Not Found")
        }
    }

    /**
     * Sessione MPEG-TS continuo (/ts/<id>/live.ts):
     * buffer locale in RAM + riconnessione silenziosa su TCP drop + deduplica su PTS video
     * con ripartenza pulita su keyframe IDR (random_access_indicator / NAL H.264-HEVC) e PAT/PMT.
     */
    private inner class TsSession(
        override val id: String,
        private val entryUrl: String,
        primaryUa: String,
        private val headers: Map<String, String>
    ) : Session {
        @Volatile private var stopped = false
        @Volatile private var upstreamDead = false
        @Volatile private var activeConn: HttpURLConnection? = null
        private var worker: Thread? = null

        private val uaRing = buildUaRing(primaryUa)
        private var uaIdx = 0
        private val curUa: String get() = uaRing[uaIdx % uaRing.size]
        private fun rotateUa() { uaIdx = (uaIdx + 1) % uaRing.size }

        private val cookies = CookieManager(null, CookiePolicy.ACCEPT_ALL)
        private val queue = LinkedBlockingQueue<ByteArray>(TS_QUEUE_CHUNKS)
        private val firstDataLatch = CountDownLatch(1)
        private val clientSeq = AtomicInteger(0)

        override fun start() {
            worker = Thread({ runReader() }, "pez8-ts-$id").apply {
                isDaemon = true
                priority = Thread.NORM_PRIORITY
                start()
            }
        }

        override fun stop() {
            stopped = true
            clientSeq.incrementAndGet()
            try { activeConn?.disconnect() } catch (_: Throwable) {}
            worker?.interrupt()
            queue.clear()
            firstDataLatch.countDown()
        }

        private fun enqueueChunk(data: ByteArray) {
            firstDataLatch.countDown()
            while (!stopped) {
                if (queue.offer(data, 200, TimeUnit.MILLISECONDS)) return
            }
        }

        private fun runReader() {
            var lastMaxVideoPts = -1L
            var videoPid = -1
            var pmtPid = -1
            var latestPat: ByteArray? = null
            var latestPmt: ByteArray? = null
            var afterReconnect = false
            // Parti sempre da PAT/PMT + keyframe IDR pulito (evita macroblocchi all'avvio su ExoPlayer!)
            var waitKeyframe = true
            var waitKfSince = System.currentTimeMillis()
            var consecutiveErrors = 0
            var everDelivered = false
            val reconnectTimes = ArrayDeque<Long>()

            while (!stopped) {
                val resp = openFollowingRedirects(
                    startUrl = entryUrl,
                    ua = curUa,
                    headers = headers,
                    cookies = cookies,
                    connectMs = 6_000,
                    readMs = 15_000,
                    accept = "*/*",
                    acceptEncoding = "identity"
                )
                if (resp == null || resp.code !in 200..299) {
                    val code = resp?.code ?: 0
                    try { resp?.conn?.disconnect() } catch (_: Throwable) {}
                    if (code in listOf(403, 429, 509)) {
                        try { cookies.cookieStore.removeAll() } catch (_: Throwable) {}
                        rotateUa()
                    }
                    if (!everDelivered && code in listOf(401, 404, 410)) {
                        upstreamDead = true
                        firstDataLatch.countDown()
                        break
                    }
                    consecutiveErrors++
                    if ((!everDelivered && consecutiveErrors >= 3) || consecutiveErrors >= 8) {
                        upstreamDead = true
                        firstDataLatch.countDown()
                        break
                    }
                    try { Thread.sleep(if (consecutiveErrors <= 2) 300L else 800L) } catch (_: InterruptedException) { break }
                    continue
                }

                activeConn = resp.conn
                consecutiveErrors = 0
                var droppedOnReconnect = 0L
                var droppedWaitingKf = 0L
                if (waitKeyframe) waitKfSince = System.currentTimeMillis()
                // All'avvio drena per max 450 ms l'eventuale burst storico del ring-buffer Xtream (10-20 s vecchi)
                // mantenendo solo l'ultimo GOP fresco (PAT/PMT + ultimo keyframe IDR)
                var startupDrainActive = !everDelivered
                var firstByteAt = 0L
                var startupBytesRead = 0L
                var startupHasKf = false
                val startupBuf = if (startupDrainActive) ByteArrayOutputStream(512 * 1024) else null
                val outBuf = ByteArrayOutputStream(CHUNK_SIZE + TS_PACKET_SIZE * 4)
                val readBuf = ByteArray(TS_PACKET_SIZE * 128)
                val carry = ByteArray(TS_PACKET_SIZE * 4)
                var carryLen = 0
                var gotBytesThisConn = false

                fun flushStartupBuf() {
                    val buf = startupBuf ?: return
                    if (buf.size() <= 0) return
                    val arr = buf.toByteArray()
                    buf.reset()
                    everDelivered = true
                    var pos = 0
                    while (pos < arr.size && !stopped) {
                        val end = minOf(pos + CHUNK_SIZE, arr.size)
                        enqueueChunk(arr.copyOfRange(pos, end))
                        pos = end
                    }
                }

                try {
                    BufferedInputStream(resp.conn.inputStream, 64 * 1024).use { inp ->
                        while (!stopped) {
                            val n = inp.read(readBuf)
                            if (n <= 0) break
                            gotBytesThisConn = true
                            if (firstByteAt == 0L) firstByteAt = System.currentTimeMillis()
                            startupBytesRead += n

                            val work: ByteArray
                            val workLen: Int
                            if (carryLen > 0) {
                                work = ByteArray(carryLen + n)
                                System.arraycopy(carry, 0, work, 0, carryLen)
                                System.arraycopy(readBuf, 0, work, carryLen, n)
                                workLen = carryLen + n
                                carryLen = 0
                            } else {
                                work = readBuf
                                workLen = n
                            }

                            var off = 0
                            while (off + TS_PACKET_SIZE <= workLen) {
                                if (work[off].toInt() != 0x47) {
                                    var sync = -1
                                    var s = off + 1
                                    while (s + TS_PACKET_SIZE < workLen) {
                                        if (work[s].toInt() == 0x47 && work[s + TS_PACKET_SIZE].toInt() == 0x47) {
                                            sync = s
                                            break
                                        }
                                        s++
                                    }
                                    if (sync < 0) {
                                        off = workLen
                                        break
                                    }
                                    off = sync
                                }

                                val pid = packetPid(work, off)
                                if (pid == 0) {
                                    latestPat = work.copyOfRange(off, off + TS_PACKET_SIZE)
                                    val found = extractPmtPidFromPat(work, off)
                                    if (found > 0) pmtPid = found
                                } else if (pmtPid > 0 && pid == pmtPid) {
                                    latestPmt = work.copyOfRange(off, off + TS_PACKET_SIZE)
                                }

                                val pts = extractVideoPts(work, off)
                                if (pts >= 0L && videoPid < 0) videoPid = pid

                                if (afterReconnect) {
                                    if (pts >= 0L && lastMaxVideoPts >= 0L) {
                                        val diff = ptsDiff(pts, lastMaxVideoPts)
                                        val isKfHere = (videoPid < 0 || pid == videoPid) && isRandomAccess(work, off)
                                        if (isKfHere && diff in -45_000L..(60L * PTS_CLOCK)) {
                                            // Keyframe già allineato vicino al punto di taglio (entro 0,5 s):
                                            // riparti subito senza buttare un intero GOP (+2 s)
                                            afterReconnect = false
                                            waitKeyframe = false
                                            if (diff > 0L) lastMaxVideoPts = pts
                                            latestPat?.let { outBuf.write(it) }
                                            latestPmt?.let { outBuf.write(it) }
                                        } else if (diff in -(60L * PTS_CLOCK)..0L && droppedOnReconnect < MAX_DROP_BYTES_ON_RECONNECT) {
                                            droppedOnReconnect += TS_PACKET_SIZE
                                            off += TS_PACKET_SIZE
                                            continue
                                        } else {
                                            afterReconnect = false
                                            waitKeyframe = true
                                            waitKfSince = System.currentTimeMillis()
                                            droppedWaitingKf = 0L
                                            lastMaxVideoPts = pts
                                        }
                                    } else if (droppedOnReconnect < MAX_DROP_BYTES_ON_RECONNECT) {
                                        droppedOnReconnect += TS_PACKET_SIZE
                                        off += TS_PACKET_SIZE
                                        continue
                                    } else {
                                        afterReconnect = false
                                        waitKeyframe = true
                                        waitKfSince = System.currentTimeMillis()
                                        droppedWaitingKf = 0L
                                    }
                                }

                                if (startupDrainActive && startupBuf != null) {
                                    val elapsed = System.currentTimeMillis() - firstByteAt
                                    val isKf = (videoPid < 0 || pid == videoPid) && isRandomAccess(work, off)
                                    if (elapsed >= 450L || startupBuf.size() >= 3 * 1024 * 1024) {
                                        startupDrainActive = false
                                        if (startupHasKf) {
                                            waitKeyframe = false
                                            flushStartupBuf()
                                        }
                                    } else if (isKf) {
                                        if (!startupHasKf || startupBytesRead >= 512L * 1024L) {
                                            // Scarta il pre-buffer storico del burst Xtream e riparti dall'ultimo keyframe IDR fresco
                                            startupBuf.reset()
                                            latestPat?.let { startupBuf.write(it) }
                                            latestPmt?.let { startupBuf.write(it) }
                                            startupBuf.write(work, off, TS_PACKET_SIZE)
                                            startupHasKf = true
                                            waitKeyframe = false
                                            if (pts >= 0L) lastMaxVideoPts = pts
                                            off += TS_PACKET_SIZE
                                            continue
                                        } else {
                                            // Flusso già a 1.0x reale (nessun burst): consegna subito senza attendere 450 ms
                                            startupDrainActive = false
                                            waitKeyframe = false
                                            flushStartupBuf()
                                        }
                                    } else if (startupHasKf) {
                                        startupBuf.write(work, off, TS_PACKET_SIZE)
                                        if (pts >= 0L && (lastMaxVideoPts < 0L || ptsDiff(pts, lastMaxVideoPts) > 0L)) {
                                            lastMaxVideoPts = pts
                                        }
                                        off += TS_PACKET_SIZE
                                        continue
                                    } else {
                                        droppedWaitingKf += TS_PACKET_SIZE
                                        off += TS_PACKET_SIZE
                                        continue
                                    }
                                }

                                if (waitKeyframe) {
                                    val isKf = (videoPid < 0 || pid == videoPid) && isRandomAccess(work, off)
                                    val waitedTooLong = droppedWaitingKf >= 2_500_000L ||
                                        (System.currentTimeMillis() - waitKfSince >= 2_200L && droppedWaitingKf >= 350_000L)
                                    if (isKf || waitedTooLong) {
                                        waitKeyframe = false
                                        latestPat?.let { outBuf.write(it) }
                                        latestPmt?.let { outBuf.write(it) }
                                    } else {
                                        droppedWaitingKf += TS_PACKET_SIZE
                                        off += TS_PACKET_SIZE
                                        continue
                                    }
                                }

                                if (pts >= 0L && (lastMaxVideoPts < 0L || ptsDiff(pts, lastMaxVideoPts) > 0L)) {
                                    lastMaxVideoPts = pts
                                }

                                outBuf.write(work, off, TS_PACKET_SIZE)
                                off += TS_PACKET_SIZE
                                if (outBuf.size() >= CHUNK_SIZE) {
                                    everDelivered = true
                                    enqueueChunk(outBuf.toByteArray())
                                    outBuf.reset()
                                }
                            }

                            val rem = workLen - off
                            if (rem > 0 && rem <= carry.size) {
                                System.arraycopy(work, off, carry, 0, rem)
                                carryLen = rem
                            }
                            if (outBuf.size() > 0 && !everDelivered) {
                                everDelivered = true
                                enqueueChunk(outBuf.toByteArray())
                                outBuf.reset()
                            }
                        }
                    }
                } catch (_: Throwable) {
                } finally {
                    try { resp.conn.disconnect() } catch (_: Throwable) {}
                    activeConn = null
                }

                if (outBuf.size() > 0 && !stopped) {
                    everDelivered = true
                    enqueueChunk(outBuf.toByteArray())
                }

                if (stopped) break
                if (gotBytesThisConn) {
                    val nowMs = System.currentTimeMillis()
                    reconnectTimes.addLast(nowMs)
                    while (reconnectTimes.isNotEmpty() && nowMs - reconnectTimes.first() > 30_000L) {
                        reconnectTimes.removeFirst()
                    }
                    // Se il server .ts chiude la connessione >= 4 volte in 30 s (linea condivisa satura),
                    // smetti di mascherare i kick con salti +2 s e lascia a MainActivity il failover su server sano o HLS
                    if (reconnectTimes.size >= 4) {
                        upstreamDead = true
                        firstDataLatch.countDown()
                        break
                    }
                    if (lastMaxVideoPts >= 0L) {
                        afterReconnect = true
                    }
                }
                if (!gotBytesThisConn) {
                    consecutiveErrors++
                    if (consecutiveErrors >= 5) {
                        upstreamDead = true
                        firstDataLatch.countDown()
                        break
                    }
                }
                try { Thread.sleep(250) } catch (_: InterruptedException) { break }
            }
            upstreamDead = true
            firstDataLatch.countDown()
        }

        override fun handle(method: String, path: String, reqHeaders: Map<String, String>, out: OutputStream) {
            val ready = try { firstDataLatch.await(8, TimeUnit.SECONDS) } catch (_: InterruptedException) { false }
            if (!ready || stopped || (upstreamDead && queue.isEmpty())) {
                writeSimple(out, 503, "Service Unavailable")
                return
            }
            val hdr = "HTTP/1.1 200 OK\r\n" +
                "Content-Type: video/mp2t\r\n" +
                "Cache-Control: no-store\r\n" +
                "Connection: close\r\n\r\n"
            out.write(hdr.toByteArray(Charsets.US_ASCII))
            out.flush()
            if (method.equals("HEAD", ignoreCase = true)) return
            // Un solo consumer attivo alla volta: evita che due socket si rubino chunk TS corrompendo il flusso
            val myClient = clientSeq.incrementAndGet()
            while (!stopped && clientSeq.get() == myClient) {
                val chunk = try { queue.poll(500, TimeUnit.MILLISECONDS) } catch (_: InterruptedException) { break }
                if (chunk != null) {
                    if (clientSeq.get() != myClient) break
                    out.write(chunk)
                    out.flush()
                } else if (upstreamDead) {
                    break
                }
            }
        }
    }

    private val idSeq = AtomicInteger(0)
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private val clientPool = Executors.newCachedThreadPool { r ->
        Thread(r, "pez8-proxy-client").apply { isDaemon = true }
    }
    @Volatile private var port = 0
    @Volatile private var closed = false
    @Volatile private var activeSession: Session? = null

    @Synchronized
    private fun ensureStarted(): Int {
        if (closed) return 0
        if (port > 0 && serverSocket != null && !serverSocket!!.isClosed) return port
        return try {
            val ss = ServerSocket(0, 64, InetAddress.getByName("127.0.0.1"))
            serverSocket = ss
            port = ss.localPort
            acceptThread = Thread({
                while (!closed && !ss.isClosed) {
                    val sock = try { ss.accept() } catch (_: Throwable) { break }
                    clientPool.execute { serveClient(sock) }
                }
            }, "pez8-proxy-accept").apply {
                isDaemon = true
                start()
            }
            port
        } catch (_: Throwable) {
            0
        }
    }

    private fun serveClient(sock: Socket) {
        try {
            sock.soTimeout = 15_000
            sock.tcpNoDelay = true
            val inp = sock.getInputStream()
            val out = sock.getOutputStream()
            val reqLine = readHeaderLine(inp) ?: return
            val reqHeaders = HashMap<String, String>()
            while (true) {
                val l = readHeaderLine(inp) ?: break
                if (l.isEmpty()) break
                val colon = l.indexOf(':')
                if (colon > 0) {
                    reqHeaders[l.substring(0, colon).trim().lowercase(Locale.ROOT)] = l.substring(colon + 1).trim()
                }
            }
            val parts = reqLine.split(' ')
            if (parts.size < 2) {
                writeSimple(out, 400, "Bad Request")
                return
            }
            val method = parts[0]
            val path = parts[1].substringBefore('?')
            val segs = path.trimStart('/').split('/')
            if (segs.size < 3) {
                writeSimple(out, 404, "Not Found")
                return
            }
            val sessionId = segs[1]
            val cur = activeSession
            if (cur == null || cur.id != sessionId) {
                writeSimple(out, 404, "Session Closed")
                return
            }
            cur.handle(method, path, reqHeaders, out)
        } catch (_: Throwable) {
        } finally {
            try { sock.close() } catch (_: Throwable) {}
        }
    }

    private fun readHeaderLine(inp: InputStream): String? {
        val sb = StringBuilder(128)
        var c = inp.read()
        if (c < 0) return null
        while (c >= 0) {
            if (c == '\n'.code) break
            if (c != '\r'.code) sb.append(c.toChar())
            if (sb.length > 4096) break
            c = inp.read()
        }
        return sb.toString()
    }

    private fun statusMessage(code: Int): String = when (code) {
        200 -> "OK"
        206 -> "Partial Content"
        400 -> "Bad Request"
        401 -> "Unauthorized"
        403 -> "Forbidden"
        404 -> "Not Found"
        410 -> "Gone"
        429 -> "Too Many Requests"
        502 -> "Bad Gateway"
        503 -> "Service Unavailable"
        else -> "HTTP $code"
    }

    private fun writeSimple(out: OutputStream, code: Int, msg: String) {
        try {
            val hdr = "HTTP/1.1 $code $msg\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
            out.write(hdr.toByteArray(Charsets.US_ASCII))
            out.flush()
        } catch (_: Throwable) {
        }
    }

    /** Avvia istantaneamente una sessione proxy locale su 127.0.0.1 (< 1 ms, nessun I/O bloccante). */
    @Synchronized
    fun startSession(url: String, isHls: Boolean, ua: String, headers: Map<String, String>): String? {
        val p = ensureStarted()
        if (p <= 0) return null
        activeSession?.stop()
        val sid = "s${idSeq.incrementAndGet()}"
        val session: Session = if (isHls) {
            HlsProxySession(sid, p, url, ua, LinkedHashMap(headers))
        } else {
            TsSession(sid, url, ua, LinkedHashMap(headers))
        }
        activeSession = session
        session.start()
        return if (isHls) {
            "http://127.0.0.1:$p/hls/$sid/stream.m3u8"
        } else {
            "http://127.0.0.1:$p/ts/$sid/live.ts"
        }
    }

    @Synchronized
    fun stopSession() {
        activeSession?.stop()
        activeSession = null
    }

    @Synchronized
    fun shutdown() {
        closed = true
        stopSession()
        try { serverSocket?.close() } catch (_: Throwable) {}
        serverSocket = null
        port = 0
        try { clientPool.shutdownNow() } catch (_: Throwable) {}
    }
}
