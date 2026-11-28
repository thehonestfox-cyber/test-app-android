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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Proxy HTTP locale (127.0.0.1) ad alta stabilità per dirette IPTV (.m3u8 e .ts):
 *
 * - Modalità HLS → MPEG-TS continuo (/hls/<id>/stream.ts):
 *   Scarica in anticipo i segmenti HLS in un buffer RAM (~10 MB = 10-35 s di scorta),
 *   rinnova automaticamente i redirect 302 / token scaduti dall'URL originale in background
 *   e li cuce in un UNICO flusso MPEG-TS continuo verso il player.
 *   Triplo blocco anti-salti indietro: URL già visti + #EXT-X-MEDIA-SEQUENCE strettamente
 *   crescente + controllo timestamp PTS video a 33 bit dentro i pacchetti TS.
 *   Il player (VLC o ExoPlayer) legge puro video/mp2t da 127.0.0.1: niente demuxer HLS
 *   adaptive che resetta o salta il playhead, niente errori BEHIND_LIVE_WINDOW.
 *
 * - Modalità MPEG-TS continuo (/ts/<id>/live.ts):
 *   Buffer locale in RAM (~10 MB) + riconnessione silenziosa su chiusura TCP del server
 *   con taglio dei pacchetti duplicati tramite PTS video a 33 bit e ripartenza pulita su
 *   keyframe IDR (random_access_indicator) con PAT/PMT aggiornati.
 */
class LiveStreamProxy {

    sealed class HlsStartResult {
        data class ProxiedTs(val localUrl: String) : HlsStartResult()
        object BypassDirectHls : HlsStartResult()
        object Failed : HlsStartResult()
    }

    companion object {
        private const val HLS_SEEN_MAX = 200
        private const val TS_PACKET_SIZE = 188
        private const val HLS_QUEUE_CHUNKS = 320 // ~10 MB di scorta in RAM (10-35 s in base al bitrate)
        private const val TS_QUEUE_CHUNKS = 320  // ~10 MB di scorta in RAM
        private const val CHUNK_SIZE = 32 * 1024
        private const val PTS_CLOCK = 90_000L
        private const val PTS_MASK = 0x1FFFFFFFFL
        private const val PTS_HALF = 0x100000000L
        private const val PTS_WRAP = 0x200000000L
        private const val MAX_DROP_BYTES_ON_RECONNECT = 24L * 1024L * 1024L

        private val VOD_EXTS = setOf(".mp4", ".mkv", ".avi", ".mov", ".webm", ".flv", ".m4v", ".mp3", ".aac", ".mpd")
        private val NON_TS_SEG_EXTS = listOf(".m4s", ".mp4", ".m4a", ".aac", ".mp3", ".vtt", ".webvtt")
        private val BYPASS_HOSTS = listOf("mediaset.net", "rai.it", "raiplay", "akamaized.net", "cloudfront.net", "sky.it")
        private val FALLBACK_UAS = listOf(
            "VLC/3.0.20 LibVLC/3.0.20",
            "TiviMate/4.7.0 (Linux; Android 11)",
            "IPTVSmartersPro",
            "Lavf/60.16.100"
        )
        private val BW_RE = Regex("""BANDWIDTH=(\d+)""", RegexOption.IGNORE_CASE)

        private fun isValidMpegTs(bytes: ByteArray): Boolean {
            if (bytes.size < TS_PACKET_SIZE * 2) return false
            val limit = minOf(bytes.size - TS_PACKET_SIZE - 1, 1024)
            var i = 0
            while (i <= limit) {
                if (bytes[i].toInt() == 0x47 && bytes[i + TS_PACKET_SIZE].toInt() == 0x47) return true
                i++
            }
            return false
        }

        private fun buildUaRing(primary: String): List<String> {
            val out = ArrayList<String>(FALLBACK_UAS.size + 1)
            if (primary.isNotBlank()) out.add(primary)
            for (u in FALLBACK_UAS) {
                if (u !in out) out.add(u)
            }
            return out
        }

        fun shouldProxy(url: String, isHls: Boolean): Boolean {
            val low = url.substringBefore('?').lowercase(Locale.ROOT)
            if (!low.startsWith("http://") && !low.startsWith("https://")) return false
            if (VOD_EXTS.any { low.endsWith(it) }) return false
            if (".isml/" in low) return false
            val host = try { (URI(url).host ?: "").lowercase(Locale.ROOT) } catch (_: Exception) { "" }
            if (BYPASS_HOSTS.any { host.endsWith(it) }) return false
            return isHls || low.endsWith(".m3u8") || low.endsWith(".ts") || low.contains("/live/")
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
            // Fallback per encoder che non impostano il bit random_access_indicator:
            // cerca SPS/IDR H.264 (NAL 5/7) o VPS/SPS/IDR HEVC (NAL 19/20/21/32) all'inizio del PES video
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
                if (buf[p].toInt() == 0 && buf[p + 1].toInt() == 0 && buf[p + 2].toInt() == 1) {
                    val b = buf[p + 3].toInt() and 0xFF
                    val h264Nal = b and 0x1F
                    val hevcNal = (b ushr 1) and 0x3F
                    if (h264Nal == 5 || h264Nal == 7 || hevcNal in 19..21 || hevcNal == 32) return true
                    p += 3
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
            if ((buf[pos].toInt() and 0xFF) != 0x00) return -1 // table_id PAT = 0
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
            if ((b1 and 0x40) == 0) return -1L // payload_unit_start_indicator = 1
            val afc = (buf[off + 3].toInt() ushr 4) and 0x03
            if (afc == 0 || afc == 2) return -1L
            var pos = off + 4
            if (afc == 3) {
                if (pos >= off + TS_PACKET_SIZE) return -1L
                val afLen = buf[pos].toInt() and 0xFF
                pos += 1 + afLen
            }
            if (pos + 14 > off + TS_PACKET_SIZE) return -1L
            if (buf[pos].toInt() != 0 || buf[pos + 1].toInt() != 0 || buf[pos + 2].toInt() != 1) return -1L
            val streamId = buf[pos + 3].toInt() and 0xFF
            if (streamId !in 0xE0..0xEF) return -1L // solo PES video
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

        /** Trova il primo sync 0x47 valido e restituisce (firstVideoPts, maxVideoPts) del segmento TS. */
        private fun scanSegmentPts(bytes: ByteArray): Pair<Long, Long> {
            val n = bytes.size
            var off = 0
            while (off + TS_PACKET_SIZE < n) {
                if (bytes[off].toInt() == 0x47 && bytes[off + TS_PACKET_SIZE].toInt() == 0x47) break
                off++
            }
            var firstPts = -1L
            var maxPts = -1L
            while (off + TS_PACKET_SIZE <= n) {
                if (bytes[off].toInt() != 0x47) {
                    off++
                    continue
                }
                val pts = extractVideoPts(bytes, off)
                if (pts >= 0L) {
                    if (firstPts < 0L) firstPts = pts
                    if (maxPts < 0L || ptsDiff(pts, maxPts) > 0L) maxPts = pts
                }
                off += TS_PACKET_SIZE
            }
            return firstPts to maxPts
        }

        /**
         * Taglia pacchetti iniziali sovrapposti (PTS <= minPts) preferendo una ripartenza pulita
         * su keyframe IDR (random_access_indicator). Se non c'è un IDR dopo minPts restituisce vuoto
         * così lo stitcher passa pulitamente al segmento successivo (che inizia sempre con PAT+PMT+IDR).
         */
        private fun trimSegmentBeforePts(bytes: ByteArray, minPts: Long): ByteArray {
            val n = bytes.size
            var off = 0
            while (off + TS_PACKET_SIZE < n) {
                if (bytes[off].toInt() == 0x47 && bytes[off + TS_PACKET_SIZE].toInt() == 0x47) break
                off++
            }
            var patPkt: ByteArray? = null
            var pmtPid = -1
            var pmtPkt: ByteArray? = null
            var passedMinPts = false
            var cutOff = -1
            var cur = off
            while (cur + TS_PACKET_SIZE <= n) {
                if (bytes[cur].toInt() != 0x47) {
                    cur++
                    continue
                }
                val pid = packetPid(bytes, cur)
                if (pid == 0 && patPkt == null) {
                    patPkt = bytes.copyOfRange(cur, cur + TS_PACKET_SIZE)
                    val found = extractPmtPidFromPat(bytes, cur)
                    if (found > 0) pmtPid = found
                } else if (pmtPid > 0 && pid == pmtPid && pmtPkt == null) {
                    pmtPkt = bytes.copyOfRange(cur, cur + TS_PACKET_SIZE)
                }
                val pts = extractVideoPts(bytes, cur)
                if (pts >= 0L && ptsDiff(pts, minPts) > 0L) {
                    passedMinPts = true
                    if (isRandomAccess(bytes, cur)) {
                        cutOff = cur
                        break
                    }
                } else if (passedMinPts && isRandomAccess(bytes, cur)) {
                    cutOff = cur
                    break
                }
                cur += TS_PACKET_SIZE
            }
            if (cutOff < 0 || cutOff >= n) return ByteArray(0)
            if (cutOff == off) return bytes
            val baos = ByteArrayOutputStream((n - cutOff) + TS_PACKET_SIZE * 2)
            patPkt?.let { baos.write(it) }
            pmtPkt?.let { baos.write(it) }
            baos.write(bytes, cutOff, n - cutOff)
            return baos.toByteArray()
        }

        private fun contentFingerprint(bytes: ByteArray): Long {
            var h = -3750763034362895579L xor bytes.size.toLong()
            fun mixRange(start: Int, len: Int) {
                val end = minOf(bytes.size, start + len)
                var i = start
                while (i < end) {
                    h = (h xor (bytes[i].toLong() and 0xFFL)) * 1099511628211L
                    i += 4
                }
            }
            mixRange(0, 4096)
            if (bytes.size > 8192) mixRange(bytes.size / 2, 4096)
            if (bytes.size > 4096) mixRange(bytes.size - 4096, 4096)
            return h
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
    }

    private data class OpenResp(val conn: HttpURLConnection, val finalUrl: String, val code: Int)

    private data class ParsedPlaylist(
        val finalUrl: String,
        val targetDurationSec: Int,
        val mediaSequence: Long,
        val segments: List<String>
    )

    private fun openFollowingRedirects(
        startUrl: String,
        ua: String,
        headers: Map<String, String>,
        cookies: CookieManager,
        connectMs: Int,
        readMs: Int,
        accept: String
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
                    setRequestProperty("Accept-Encoding", "identity")
                    setRequestProperty("Cache-Control", "no-cache")
                    setRequestProperty("Pragma", "no-cache")
                    setRequestProperty("Connection", "keep-alive")
                    for ((k, v) in headers) {
                        if (!k.equals("User-Agent", ignoreCase = true)) setRequestProperty(k, v)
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

    private fun readTextBounded(inp: InputStream, stopCheck: () -> Boolean, maxBytes: Int = 512 * 1024): String {
        val baos = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        while (!stopCheck() && total < maxBytes) {
            val n = inp.read(buf)
            if (n <= 0) break
            baos.write(buf, 0, n)
            total += n
        }
        return baos.toString("UTF-8")
    }

    private fun pickBestVariant(body: String, baseUrl: String): String? {
        var bestUrl: String? = null
        var bestBw = -1L
        var pendingBw = -1L
        for (rawLine in body.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("#EXT-X-STREAM-INF", ignoreCase = true)) {
                val m = BW_RE.find(line)
                pendingBw = m?.groupValues?.get(1)?.toLongOrNull() ?: 0L
            } else if (!line.startsWith("#") && pendingBw >= 0L) {
                if (pendingBw >= bestBw) {
                    bestBw = pendingBw
                    bestUrl = resolveUri(baseUrl, line)
                }
                pendingBw = -1L
            }
        }
        return bestUrl
    }

    private fun parseMediaPlaylist(body: String, finalUrl: String, fallbackTd: Int = 6): ParsedPlaylist {
        var td = fallbackTd
        var seq = -1L
        val segs = ArrayList<String>()
        var expectUri = false
        for (rawLine in body.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            when {
                line.startsWith("#EXT-X-TARGETDURATION:", ignoreCase = true) -> {
                    td = line.substringAfter(':').trim().toDoubleOrNull()?.toInt()?.coerceIn(2, 15) ?: td
                }
                line.startsWith("#EXT-X-MEDIA-SEQUENCE:", ignoreCase = true) -> {
                    seq = line.substringAfter(':').trim().toLongOrNull() ?: seq
                }
                line.startsWith("#EXTINF:", ignoreCase = true) -> {
                    expectUri = true
                }
                !line.startsWith("#") && expectUri -> {
                    segs.add(resolveUri(finalUrl, line))
                    expectUri = false
                }
            }
        }
        return ParsedPlaylist(finalUrl, td, seq, segs)
    }

    private fun shouldBypassPlaylist(body: String): Boolean =
        body.contains("#EXT-X-KEY", ignoreCase = true) ||
            body.contains("#EXT-X-MAP", ignoreCase = true) ||
            body.contains("#EXT-X-BYTERANGE", ignoreCase = true) ||
            body.contains("#EXT-X-ENDLIST", ignoreCase = true) ||
            (body.contains("#EXT-X-MEDIA:", ignoreCase = true) && body.contains("TYPE=AUDIO", ignoreCase = true))

    private interface Session {
        val id: String
        fun start()
        fun stop()
        fun handle(method: String, path: String, out: OutputStream)
    }

    /**
     * Sessione HLS → MPEG-TS continuo:
     * scarica e verifica i segmenti HLS in ordine strettamente crescente (URL + Media-Sequence + PTS video)
     * e li immette in un flusso video/mp2t continuo con buffer RAM fino a ~20 MB.
     */
    private inner class HlsToTsSession(
        override val id: String,
        private val entryUrl: String,
        primaryUa: String,
        private val headers: Map<String, String>,
        private val cookies: CookieManager,
        private val initialPlaylist: ParsedPlaylist
    ) : Session {
        @Volatile private var stopped = false
        @Volatile private var upstreamDead = false
        @Volatile private var activeConn: HttpURLConnection? = null
        @Volatile private var servedClientCount = 0
        @Volatile private var cachedPat: ByteArray? = null
        @Volatile private var cachedPmt: ByteArray? = null
        private var worker: Thread? = null

        private val uaRing = buildUaRing(primaryUa)
        private var uaIdx = 0
        private val curUa: String get() = uaRing[uaIdx % uaRing.size]
        private fun rotateUa() { uaIdx = (uaIdx + 1) % uaRing.size }

        private val queue = LinkedBlockingQueue<ByteArray>(HLS_QUEUE_CHUNKS)
        private val firstDataLatch = CountDownLatch(1)
        private val seenExactUrls = LinkedHashSet<String>()
        private val seenHashes = LinkedHashSet<Long>()

        private fun capturePatPmt(bytes: ByteArray) {
            val n = minOf(bytes.size, TS_PACKET_SIZE * 64)
            var off = 0
            while (off + TS_PACKET_SIZE < n) {
                if (bytes[off].toInt() == 0x47 && bytes[off + TS_PACKET_SIZE].toInt() == 0x47) break
                off++
            }
            var pmtPid = -1
            while (off + TS_PACKET_SIZE <= n) {
                if (bytes[off].toInt() != 0x47) { off++; continue }
                val pid = packetPid(bytes, off)
                if (pid == 0) {
                    cachedPat = bytes.copyOfRange(off, off + TS_PACKET_SIZE)
                    val found = extractPmtPidFromPat(bytes, off)
                    if (found > 0) pmtPid = found
                } else if (pmtPid > 0 && pid == pmtPid) {
                    cachedPmt = bytes.copyOfRange(off, off + TS_PACKET_SIZE)
                    return
                }
                off += TS_PACKET_SIZE
            }
        }

        override fun start() {
            worker = Thread({ runProducer() }, "pez8-hls2ts-$id").apply {
                isDaemon = true
                priority = Thread.NORM_PRIORITY
                start()
            }
        }

        override fun stop() {
            stopped = true
            try { activeConn?.disconnect() } catch (_: Throwable) {}
            worker?.interrupt()
            queue.clear()
            firstDataLatch.countDown()
        }

        private fun rememberUrl(u: String) {
            seenExactUrls.add(u)
            if (seenExactUrls.size > HLS_SEEN_MAX) seenExactUrls.iterator().let { it.next(); it.remove() }
        }

        private fun rememberHash(h: Long) {
            seenHashes.add(h)
            if (seenHashes.size > HLS_SEEN_MAX) seenHashes.iterator().let { it.next(); it.remove() }
        }

        private fun enqueueBytes(bytes: ByteArray) {
            if (bytes.isEmpty() || stopped) return
            var off = 0
            while (off < bytes.size && !stopped) {
                val end = minOf(bytes.size, off + CHUNK_SIZE)
                val chunk = bytes.copyOfRange(off, end)
                firstDataLatch.countDown()
                while (!stopped) {
                    if (queue.offer(chunk, 250, TimeUnit.MILLISECONDS)) break
                }
                off = end
            }
        }

        private fun readBytes(inp: InputStream, maxBytes: Int = 16 * 1024 * 1024): ByteArray? {
            val baos = ByteArrayOutputStream(256 * 1024)
            val buf = ByteArray(16 * 1024)
            var total = 0
            while (!stopped) {
                val n = inp.read(buf)
                if (n <= 0) break
                total += n
                if (total > maxBytes) return null
                baos.write(buf, 0, n)
            }
            return if (stopped || total == 0) null else baos.toByteArray()
        }

        private fun downloadSegment(url: String): Pair<Int, ByteArray?> {
            val resp = openFollowingRedirects(
                url, curUa, headers, cookies,
                connectMs = 5_000, readMs = 8_000, accept = "*/*"
            ) ?: return 0 to null
            activeConn = resp.conn
            return try {
                if (resp.code !in 200..299) {
                    resp.code to null
                } else {
                    val data = resp.conn.inputStream.use { readBytes(it) }
                    resp.code to data
                }
            } catch (_: Throwable) {
                resp.code to null
            } finally {
                try { resp.conn.disconnect() } catch (_: Throwable) {}
                activeConn = null
            }
        }

        private fun fetchPlaylist(url: String, fallbackTd: Int): Pair<Int, ParsedPlaylist?> {
            var cur = url
            for (hop in 0..2) {
                val resp = openFollowingRedirects(
                    cur, curUa, headers, cookies,
                    connectMs = 5_000, readMs = 7_000,
                    accept = "application/vnd.apple.mpegurl, application/x-mpegURL, */*"
                ) ?: return 0 to null
                activeConn = resp.conn
                val code = resp.code
                val finalUrl = resp.finalUrl
                val body = try {
                    if (code in 200..299) resp.conn.inputStream.use { readTextBounded(it, { stopped }) } else ""
                } catch (_: Throwable) {
                    ""
                } finally {
                    try { resp.conn.disconnect() } catch (_: Throwable) {}
                    activeConn = null
                }
                if (code !in 200..299 || !body.contains("#EXTM3U", ignoreCase = true)) {
                    return code to null
                }
                if (body.contains("#EXT-X-STREAM-INF", ignoreCase = true)) {
                    val best = pickBestVariant(body, finalUrl) ?: return code to null
                    cur = best
                    continue
                }
                return code to parseMediaPlaylist(body, finalUrl, fallbackTd)
            }
            return 0 to null
        }

        private fun runProducer() {
            var variantUrl: String? = initialPlaylist.finalUrl
            var targetDurationSec = initialPlaylist.targetDurationSec
            var pendingInitial: ParsedPlaylist? = initialPlaylist
            var forceReResolve = false
            var justReResolved = false
            var highestMediaSeq = -1L
            var lastDeliveredVideoPts = -1L
            var deliveredAny = false
            var lastNewSegAt = System.currentTimeMillis()
            var lastSuccessAt = System.currentTimeMillis()
            var consecSegErrors = 0

            while (!stopped) {
                // Se abbiamo già >= 75% della coda piena (~7.5 MB in anticipo), aspetta che il player dreni un po'
                if (pendingInitial == null && queue.size >= (HLS_QUEUE_CHUNKS * 3) / 4) {
                    try { Thread.sleep(350) } catch (_: InterruptedException) { break }
                    continue
                }

                val pl: ParsedPlaylist?
                if (pendingInitial != null) {
                    pl = pendingInitial
                    pendingInitial = null
                } else {
                    val fetchUrl = if (forceReResolve || variantUrl == null) entryUrl else variantUrl
                    val wasRoot = (fetchUrl == entryUrl)
                    val (code, fetched) = fetchPlaylist(fetchUrl, targetDurationSec)
                    if (fetched == null || fetched.segments.isEmpty()) {
                        if (code in listOf(401, 403, 404, 410, 429, 509)) {
                            try { cookies.cookieStore.removeAll() } catch (_: Throwable) {}
                        }
                        if (code in listOf(403, 429, 509)) rotateUa()
                        if (!wasRoot) {
                            variantUrl = null
                            forceReResolve = true
                            continue
                        }
                        if (System.currentTimeMillis() - lastSuccessAt > 25_000L) {
                            upstreamDead = true
                            break
                        }
                        try { Thread.sleep(600) } catch (_: InterruptedException) { break }
                        continue
                    }
                    variantUrl = fetched.finalUrl
                    justReResolved = forceReResolve
                    forceReResolve = false
                    pl = fetched
                }

                lastSuccessAt = System.currentTimeMillis()
                targetDurationSec = pl.targetDurationSec
                val segs = pl.segments
                val baseSeq = pl.mediaSequence

                // Selezione rigorosa dell'indice di partenza:
                // 1) al primo avvio partiamo dagli ultimi 3 segmenti e MARCAMO SUBITO come già visti quelli precedenti
                // 2) dopo un cambio route/encoder con reset di #EXT-X-MEDIA-SEQUENCE prendiamo solo gli ultimi 2 (live edge)
                val startIdx = when {
                    !deliveredAny && segs.size > 3 -> {
                        val s = segs.size - 3
                        for (k in 0 until s) rememberUrl(segs[k])
                        if (baseSeq >= 0L) highestMediaSeq = baseSeq + s - 1L
                        s
                    }
                    justReResolved && baseSeq >= 0L && highestMediaSeq >= 0L &&
                        kotlin.math.abs((baseSeq + segs.size - 1L) - highestMediaSeq) > 40L -> {
                        val s = (segs.size - 2).coerceAtLeast(0)
                        for (k in 0 until s) rememberUrl(segs[k])
                        highestMediaSeq = baseSeq + s - 1L
                        s
                    }
                    else -> 0
                }
                val sameSeqSpace = baseSeq >= 0L && highestMediaSeq >= 0L &&
                    kotlin.math.abs((baseSeq + segs.size - 1L) - highestMediaSeq) <= 40L

                var added = 0
                var authErrorOnSeg = false

                for (i in startIdx until segs.size) {
                    if (stopped) break
                    val segUrl = segs[i]
                    val segSeq = if (baseSeq >= 0L) baseSeq + i else -1L

                    // Blocco 1: URL esatto già elaborato
                    if (segUrl in seenExactUrls) continue
                    // Blocco 2: #EXT-X-MEDIA-SEQUENCE strettamente crescente (mai tornare indietro!)
                    if (sameSeqSpace && segSeq >= 0L && segSeq <= highestMediaSeq) {
                        rememberUrl(segUrl)
                        continue
                    }

                    val (segCode, rawBytes) = downloadSegment(segUrl)
                    if (rawBytes == null || rawBytes.isEmpty()) {
                        if (segCode == 404 || segCode == 410) {
                            rememberUrl(segUrl)
                            if (i < segs.lastIndex) continue // segmento scaduto: prova subito il successivo
                            authErrorOnSeg = true
                            break
                        }
                        if (segCode in listOf(401, 403, 429, 509)) {
                            if (segCode in listOf(403, 429, 509)) rotateUa()
                            authErrorOnSeg = true
                            break
                        }
                        continue
                    }

                    // Mai iniettare pagine HTML o risposte corrotte (es. HTTP 200 di errore) dentro il demuxer TS
                    if (!isValidMpegTs(rawBytes)) {
                        rememberUrl(segUrl)
                        authErrorOnSeg = true
                        break
                    }

                    rememberUrl(segUrl)
                    if (segSeq > highestMediaSeq) highestMediaSeq = segSeq

                    // Blocco 3: impronta contenuto duplicata
                    val fp = contentFingerprint(rawBytes)
                    if (fp in seenHashes) continue
                    rememberHash(fp)

                    // Blocco 4: controllo timestamp PTS video a 33 bit dentro i pacchetti MPEG-TS
                    val (firstPts, maxPts) = scanSegmentPts(rawBytes)
                    var toSend = rawBytes
                    if (lastDeliveredVideoPts >= 0L && maxPts >= 0L) {
                        val diffEnd = ptsDiff(maxPts, lastDeliveredVideoPts)
                        if (diffEnd <= 0L && diffEnd > -(180L * PTS_CLOCK)) {
                            // Intero segmento nel passato rispetto a quanto già consegnato: scarta!
                            continue
                        }
                        if (firstPts >= 0L && diffEnd > PTS_CLOCK) {
                            val diffStart = ptsDiff(firstPts, lastDeliveredVideoPts)
                            if (diffStart < -(PTS_CLOCK / 2L) && diffStart > -(60L * PTS_CLOCK)) {
                                // Sovrapposizione parziale dopo cambio edge: taglia fino al primo IDR oltre lastDeliveredVideoPts
                                val trimmed = trimSegmentBeforePts(rawBytes, lastDeliveredVideoPts)
                                if (trimmed.size < TS_PACKET_SIZE * 20) continue
                                toSend = trimmed
                            }
                        }
                    }

                    capturePatPmt(toSend)
                    if (maxPts >= 0L) lastDeliveredVideoPts = maxPts
                    deliveredAny = true
                    consecSegErrors = 0
                    enqueueBytes(toSend)
                    added++
                    lastNewSegAt = System.currentTimeMillis()
                }

                justReResolved = false

                if (authErrorOnSeg) {
                    consecSegErrors++
                    variantUrl = null
                    forceReResolve = true
                    try { cookies.cookieStore.removeAll() } catch (_: Throwable) {}
                    if ((!deliveredAny && consecSegErrors >= 3) ||
                        consecSegErrors >= 8 ||
                        (System.currentTimeMillis() - lastNewSegAt > 25_000L)
                    ) {
                        upstreamDead = true
                        break
                    }
                    try { Thread.sleep(300) } catch (_: InterruptedException) { break }
                    continue
                }

                val staleMs = System.currentTimeMillis() - lastNewSegAt
                val staleLimit = maxOf(3_500L, targetDurationSec * 1_000L)
                if (added == 0 && staleMs >= staleLimit) {
                    // Playlist ferma / token scaduto: rinnova subito dall'URL originale mentre il buffer RAM copre l'attesa
                    variantUrl = null
                    forceReResolve = true
                    if (staleMs > 28_000L) {
                        upstreamDead = true
                        break
                    }
                    try { Thread.sleep(350) } catch (_: InterruptedException) { break }
                    continue
                }

                val sleepMs = if (added > 0) {
                    (targetDurationSec * 400L).coerceIn(800L, 2_500L)
                } else {
                    700L
                }
                try { Thread.sleep(sleepMs) } catch (_: InterruptedException) { break }
            }
            upstreamDead = true
            firstDataLatch.countDown()
        }

        override fun handle(method: String, path: String, out: OutputStream) {
            try { firstDataLatch.await(12, TimeUnit.SECONDS) } catch (_: InterruptedException) {}
            if (stopped || (upstreamDead && queue.isEmpty())) {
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
            val clientNo = ++servedClientCount
            if (clientNo > 1) {
                cachedPat?.let { out.write(it) }
                cachedPmt?.let { out.write(it) }
                out.flush()
            }
            while (!stopped) {
                val chunk = try { queue.poll(500, TimeUnit.MILLISECONDS) } catch (_: InterruptedException) { break }
                if (chunk != null) {
                    out.write(chunk)
                    out.flush()
                } else if (upstreamDead) {
                    break
                }
            }
        }
    }

    /**
     * Sessione MPEG-TS continuo (/ts/<id>/live.ts):
     * buffer locale in RAM + riconnessione silenziosa su TCP drop + deduplica su PTS video
     * con ripartenza pulita su keyframe IDR (random_access_indicator) e PAT/PMT aggiornati.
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

        override fun start() {
            worker = Thread({ runReader() }, "pez8-ts-$id").apply {
                isDaemon = true
                priority = Thread.NORM_PRIORITY
                start()
            }
        }

        override fun stop() {
            stopped = true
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
            var waitKeyframe = false
            var consecutiveErrors = 0
            var everDelivered = false

            while (!stopped) {
                val resp = openFollowingRedirects(
                    entryUrl, curUa, headers, cookies,
                    connectMs = 8_000, readMs = 10_000, accept = "*/*"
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
                    if ((!everDelivered && consecutiveErrors >= 3) || consecutiveErrors >= 10) {
                        upstreamDead = true
                        firstDataLatch.countDown()
                        break
                    }
                    try { Thread.sleep(if (consecutiveErrors <= 2) 300L else 900L) } catch (_: InterruptedException) { break }
                    continue
                }

                activeConn = resp.conn
                consecutiveErrors = 0
                var droppedOnReconnect = 0L
                var droppedWaitingKf = 0L
                val outBuf = ByteArrayOutputStream(CHUNK_SIZE + TS_PACKET_SIZE * 4)
                val readBuf = ByteArray(TS_PACKET_SIZE * 128)
                val carry = ByteArray(TS_PACKET_SIZE * 4)
                var carryLen = 0
                var gotBytesThisConn = false

                try {
                    BufferedInputStream(resp.conn.inputStream, 64 * 1024).use { inp ->
                        while (!stopped) {
                            val n = inp.read(readBuf)
                            if (n <= 0) break
                            gotBytesThisConn = true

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
                                        if (diff in -(60L * PTS_CLOCK)..0L && droppedOnReconnect < MAX_DROP_BYTES_ON_RECONNECT) {
                                            droppedOnReconnect += TS_PACKET_SIZE
                                            off += TS_PACKET_SIZE
                                            continue
                                        } else {
                                            afterReconnect = false
                                            waitKeyframe = true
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
                                        droppedWaitingKf = 0L
                                    }
                                }

                                if (waitKeyframe) {
                                    val isKf = (videoPid < 0 || pid == videoPid) && isRandomAccess(work, off)
                                    if (isKf || droppedWaitingKf >= 1_500_000L) {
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
                if (gotBytesThisConn && lastMaxVideoPts >= 0L) {
                    afterReconnect = true
                }
                if (!gotBytesThisConn) {
                    consecutiveErrors++
                    if (consecutiveErrors >= 6) {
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

        override fun handle(method: String, path: String, out: OutputStream) {
            try { firstDataLatch.await(10, TimeUnit.SECONDS) } catch (_: InterruptedException) {}
            if (stopped || (upstreamDead && queue.isEmpty())) {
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
            while (!stopped) {
                val chunk = try { queue.poll(500, TimeUnit.MILLISECONDS) } catch (_: InterruptedException) { break }
                if (chunk != null) {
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
            val ss = ServerSocket(0, 32, InetAddress.getByName("127.0.0.1"))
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
            while (true) {
                val l = readHeaderLine(inp) ?: break
                if (l.isEmpty()) break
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
            cur.handle(method, path, out)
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

    private fun writeSimple(out: OutputStream, code: Int, msg: String) {
        try {
            val hdr = "HTTP/1.1 $code $msg\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
            out.write(hdr.toByteArray(Charsets.US_ASCII))
            out.flush()
        } catch (_: Throwable) {
        }
    }

    /**
     * Sonda l'URL HLS (da chiamare fuori dal thread UI):
     * - se è HLS live standard in segmenti MPEG-TS avvia lo stitcher continuo (/hls/<sid>/stream.ts)
     * - se è cifrato/fMP4/multi-audio/VOD restituisce BypassDirectHls
     * - se il server restituisce 401/403/404/non-M3U8 fallisce subito (Failed) per passare al fallback
     */
    fun startHlsOrDirect(
        url: String,
        ua: String,
        headers: Map<String, String>,
        isCancelled: () -> Boolean = { false }
    ): HlsStartResult {
        val uaRing = buildUaRing(ua)
        var initial: ParsedPlaylist? = null
        var chosenUa = uaRing[0]
        var chosenCookies = CookieManager(null, CookiePolicy.ACCEPT_ALL)

        attemptLoop@ for (attempt in 0 until minOf(2, uaRing.size)) {
            if (closed || isCancelled()) return HlsStartResult.Failed
            val tryUa = uaRing[attempt]
            val cookies = CookieManager(null, CookiePolicy.ACCEPT_ALL)
            var cur = url
            for (hop in 0..2) {
                if (closed || isCancelled()) return HlsStartResult.Failed
                val resp = openFollowingRedirects(
                    cur, tryUa, headers, cookies,
                    connectMs = 6_000, readMs = 8_000,
                    accept = "application/vnd.apple.mpegurl, application/x-mpegURL, */*"
                ) ?: return HlsStartResult.Failed
                val code = resp.code
                val finalUrl = resp.finalUrl
                val body = try {
                    if (code in 200..299) resp.conn.inputStream.use { readTextBounded(it, { closed || isCancelled() }) } else ""
                } catch (_: Throwable) {
                    ""
                } finally {
                    try { resp.conn.disconnect() } catch (_: Throwable) {}
                }
                if (closed || isCancelled()) return HlsStartResult.Failed
                if (code in listOf(403, 429, 509) && attempt + 1 < uaRing.size) {
                    continue@attemptLoop
                }
                if (code !in 200..299 || !body.contains("#EXTM3U", ignoreCase = true)) {
                    return HlsStartResult.Failed
                }
                if (shouldBypassPlaylist(body)) return HlsStartResult.BypassDirectHls
                if (body.contains("#EXT-X-STREAM-INF", ignoreCase = true)) {
                    val best = pickBestVariant(body, finalUrl) ?: return HlsStartResult.BypassDirectHls
                    cur = best
                    continue
                }
                val parsed = parseMediaPlaylist(body, finalUrl)
                if (parsed.segments.isEmpty()) return HlsStartResult.Failed
                val hasNonTs = parsed.segments.any { seg ->
                    val low = seg.substringBefore('?').lowercase(Locale.ROOT)
                    NON_TS_SEG_EXTS.any { low.endsWith(it) }
                }
                if (hasNonTs) return HlsStartResult.BypassDirectHls
                initial = parsed
                chosenUa = tryUa
                chosenCookies = cookies
                break@attemptLoop
            }
        }
        val pl = initial ?: return HlsStartResult.Failed
        synchronized(this) {
            if (closed || isCancelled()) return HlsStartResult.Failed
            val p = ensureStarted()
            if (p <= 0) return HlsStartResult.BypassDirectHls
            activeSession?.stop()
            val sid = "s${idSeq.incrementAndGet()}"
            val session = HlsToTsSession(sid, url, chosenUa, LinkedHashMap(headers), chosenCookies, pl)
            activeSession = session
            session.start()
            return HlsStartResult.ProxiedTs("http://127.0.0.1:$p/hls/$sid/stream.ts")
        }
    }

    /** Avvia una sessione MPEG-TS continua su 127.0.0.1 (fermando l'eventuale precedente). */
    @Synchronized
    fun startTsSession(url: String, ua: String, headers: Map<String, String>): String? {
        val p = ensureStarted()
        if (p <= 0) return null
        activeSession?.stop()
        val sid = "s${idSeq.incrementAndGet()}"
        val session = TsSession(sid, url, ua, LinkedHashMap(headers))
        activeSession = session
        session.start()
        return "http://127.0.0.1:$p/ts/$sid/live.ts"
    }

    @Synchronized
    fun stopSessionIf(localUrl: String) {
        val cur = activeSession ?: return
        if (localUrl.contains("/${cur.id}/")) {
            cur.stop()
            activeSession = null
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
