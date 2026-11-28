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
 * Proxy HTTP locale (127.0.0.1) per dirette IPTV (.m3u8 e .ts) senza blocchi né salti:
 *
 * - Modalità HLS (.m3u8): pre-carica i segmenti in RAM, rinnova automaticamente i redirect/token
 *   scaduti dall'URL originale prima che il buffer si svuoti e scarta ogni segmento duplicato
 *   (per nome e impronta contenuto), impedendo blocchi a 30s e salti indietro/avanti.
 *
 * - Modalità MPEG-TS (.ts): mantiene un buffer locale in RAM (~7 MB) e, se il server chiude la
 *   connessione TCP a metà diretta, riconnette in silenzio scartando i pacchetti già inviati
 *   tramite confronto del PTS video a 33 bit: il player non vede né EOF né salti indietro.
 */
class LiveStreamProxy {

    companion object {
        private const val HLS_WINDOW_SIZE = 6
        private const val HLS_KEEP_SEGMENTS = 16
        private const val HLS_SEEN_MAX = 140
        private const val TS_PACKET_SIZE = 188
        private const val TS_QUEUE_CHUNKS = 180
        private const val TS_CHUNK_TARGET = 32 * 1024
        private const val PTS_CLOCK = 90_000L
        private const val PTS_MASK = 0x1FFFFFFFFL
        private const val PTS_HALF = 0x100000000L
        private const val PTS_WRAP = 0x200000000L
        private const val MAX_DROP_BYTES_ON_RECONNECT = 24L * 1024L * 1024L

        private val VOD_EXTS = setOf(".mp4", ".mkv", ".avi", ".mov", ".webm", ".flv", ".m4v", ".mp3", ".aac", ".mpd")
        private val BYPASS_HOSTS = listOf("mediaset.net", "rai.it", "raiplay", "akamaized.net", "cloudfront.net", "sky.it")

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

        private fun extractVideoPts(buf: ByteArray, off: Int): Long {
            if (buf[off].toInt() != 0x47) return -1L
            val b1 = buf[off + 1].toInt() and 0xFF
            if ((b1 and 0x40) == 0) return -1L // serve payload_unit_start_indicator = 1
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

    private interface Session {
        val id: String
        fun start()
        fun stop()
        fun handle(method: String, path: String, out: OutputStream)
    }

    private data class HlsSeg(
        val seq: Long,
        val duration: Double,
        val bytes: ByteArray,
        val discontinuity: Boolean
    )

    private data class ParsedSeg(
        val duration: Double,
        val url: String,
        val discontinuity: Boolean
    )

    private inner class HlsSession(
        override val id: String,
        private val entryUrl: String,
        private val ua: String,
        private val headers: Map<String, String>
    ) : Session {
        @Volatile private var stopped = false
        @Volatile private var bypassToDirect = false
        @Volatile private var fatalFailed = false
        @Volatile private var activeConn: HttpURLConnection? = null
        private var worker: Thread? = null

        private val lock = Object()
        private val readyLatch = CountDownLatch(1)
        private val cookies = CookieManager(null, CookiePolicy.ACCEPT_ALL)
        private val segStore = LinkedHashMap<Long, HlsSeg>()
        private val windowOrder = ArrayDeque<Long>()
        private val seenExactUrls = LinkedHashSet<String>()
        private val seenHashes = LinkedHashSet<Long>()
        private var nextLocalSeq = 1L
        private var discontinuitySeq = 0L
        private var targetDurationSec = 6

        override fun start() {
            worker = Thread({ runProducer() }, "pez8-hls-$id").apply {
                isDaemon = true
                priority = Thread.NORM_PRIORITY
                start()
            }
        }

        override fun stop() {
            stopped = true
            try { activeConn?.disconnect() } catch (_: Throwable) {}
            worker?.interrupt()
            synchronized(lock) {
                segStore.clear()
                windowOrder.clear()
                lock.notifyAll()
            }
            readyLatch.countDown()
        }

        private fun readText(inp: InputStream, maxBytes: Int = 512 * 1024): String {
            val baos = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            var total = 0
            while (!stopped && total < maxBytes) {
                val n = inp.read(buf)
                if (n <= 0) break
                baos.write(buf, 0, n)
                total += n
            }
            return baos.toString("UTF-8")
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
                url, ua, headers, cookies,
                connectMs = 6_000, readMs = 9_000, accept = "*/*"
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

        private fun pickBestVariant(body: String, baseUrl: String): String? {
            var bestUrl: String? = null
            var bestBw = -1L
            var pendingBw = -1L
            for (rawLine in body.lineSequence()) {
                val line = rawLine.trim()
                if (line.isEmpty()) continue
                if (line.startsWith("#EXT-X-STREAM-INF", ignoreCase = true)) {
                    val m = Regex("""BANDWIDTH=(\d+)""", RegexOption.IGNORE_CASE).find(line)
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

        private fun runProducer() {
            var variantUrl: String? = null
            var forceReResolve = true
            var lastNewSegAt = System.currentTimeMillis()
            var lastSuccessAt = System.currentTimeMillis()
            var needDiscontinuity = false
            var initBadBodies = 0

            while (!stopped) {
                val fetchUrl = if (forceReResolve || variantUrl == null) entryUrl else variantUrl
                val resp = openFollowingRedirects(
                    fetchUrl, ua, headers, cookies,
                    connectMs = 6_000, readMs = 8_000,
                    accept = "application/vnd.apple.mpegurl, application/x-mpegURL, */*"
                )
                if (resp == null) {
                    if (fetchUrl != entryUrl) {
                        variantUrl = null
                        forceReResolve = true
                        continue
                    }
                    if (nextLocalSeq == 1L && System.currentTimeMillis() - lastSuccessAt > 10_000L) {
                        fatalFailed = true
                        readyLatch.countDown()
                        break
                    }
                    if (System.currentTimeMillis() - lastSuccessAt > 20_000L) {
                        fatalFailed = true
                        readyLatch.countDown()
                        break
                    }
                    needDiscontinuity = true
                    try { Thread.sleep(600) } catch (_: InterruptedException) { break }
                    continue
                }

                activeConn = resp.conn
                val code = resp.code
                val finalUrl = resp.finalUrl
                val body = try {
                    if (code in 200..299) resp.conn.inputStream.use { readText(it) } else ""
                } catch (_: Throwable) {
                    ""
                } finally {
                    try { resp.conn.disconnect() } catch (_: Throwable) {}
                    activeConn = null
                }

                if (code !in 200..299 || !body.contains("#EXTM3U", ignoreCase = true)) {
                    if (code in listOf(401, 403, 404, 410)) {
                        try { cookies.cookieStore.removeAll() } catch (_: Throwable) {}
                        if (fetchUrl != entryUrl) {
                            variantUrl = null
                            forceReResolve = true
                            continue
                        }
                        if (nextLocalSeq == 1L) {
                            // Errore definitivo all'avvio: lascia passare subito al fallback successivo
                            fatalFailed = true
                            readyLatch.countDown()
                            break
                        }
                    }
                    if (fetchUrl != entryUrl) {
                        variantUrl = null
                        forceReResolve = true
                        continue
                    }
                    if (nextLocalSeq == 1L && ++initBadBodies >= 3) {
                        fatalFailed = true
                        readyLatch.countDown()
                        break
                    }
                    if (System.currentTimeMillis() - lastSuccessAt > 20_000L) {
                        fatalFailed = true
                        readyLatch.countDown()
                        break
                    }
                    needDiscontinuity = true
                    try { Thread.sleep(700) } catch (_: InterruptedException) { break }
                    continue
                }

                lastSuccessAt = System.currentTimeMillis()

                // Master playlist: gestisce eventuale audio separato (bypass diretto) o sceglie la variante migliore
                if (body.contains("#EXT-X-STREAM-INF", ignoreCase = true)) {
                    if (body.contains("#EXT-X-MEDIA:", ignoreCase = true) && body.contains("TYPE=AUDIO", ignoreCase = true)) {
                        bypassToDirect = true
                        readyLatch.countDown()
                        break
                    }
                    val best = pickBestVariant(body, finalUrl)
                    if (best != null) {
                        variantUrl = best
                        forceReResolve = false
                        continue
                    }
                }

                // Flussi cifrati / fMP4 / VOD: passa direttamente al player nativo
                if (nextLocalSeq == 1L && (
                        body.contains("#EXT-X-KEY", ignoreCase = true) ||
                            body.contains("#EXT-X-MAP", ignoreCase = true) ||
                            body.contains("#EXT-X-BYTERANGE", ignoreCase = true) ||
                            body.contains("#EXT-X-ENDLIST", ignoreCase = true)
                        )
                ) {
                    bypassToDirect = true
                    readyLatch.countDown()
                    break
                }

                variantUrl = finalUrl
                forceReResolve = false

                var parsedTd = targetDurationSec
                val parsed = ArrayList<ParsedSeg>()
                var pendingDur = -1.0
                var pendingDisc = false
                for (rawLine in body.lineSequence()) {
                    val line = rawLine.trim()
                    if (line.isEmpty()) continue
                    when {
                        line.startsWith("#EXT-X-TARGETDURATION:", ignoreCase = true) -> {
                            parsedTd = line.substringAfter(':').trim().toDoubleOrNull()?.toInt()?.coerceIn(2, 15) ?: parsedTd
                        }
                        line.startsWith("#EXT-X-DISCONTINUITY", ignoreCase = true) -> {
                            pendingDisc = true
                        }
                        line.startsWith("#EXTINF:", ignoreCase = true) -> {
                            pendingDur = line.substringAfter(':').substringBefore(',').trim().toDoubleOrNull()
                                ?.coerceIn(0.5, 20.0) ?: parsedTd.toDouble()
                        }
                        !line.startsWith("#") && pendingDur > 0.0 -> {
                            parsed.add(ParsedSeg(pendingDur, resolveUri(finalUrl, line), pendingDisc))
                            pendingDur = -1.0
                            pendingDisc = false
                        }
                    }
                }
                targetDurationSec = parsedTd

                // Al primo avvio prendiamo gli ultimi 3 segmenti (già pronti sull'edge) per partire subito con scorta in RAM
                val candidates = if (nextLocalSeq == 1L && parsed.size > 3) {
                    parsed.subList(parsed.size - 3, parsed.size)
                } else {
                    parsed
                }

                var added = 0
                var authErrorOnSeg = false
                for (seg in candidates) {
                    if (stopped) break
                    if (seg.url in seenExactUrls) continue

                    val (segCode, bytes) = downloadSegment(seg.url)
                    if (bytes == null || bytes.isEmpty()) {
                        if (segCode in listOf(401, 403, 404, 410)) {
                            authErrorOnSeg = true
                            break
                        }
                        continue
                    }

                    val fp = contentFingerprint(bytes)
                    seenExactUrls.add(seg.url)
                    if (seenExactUrls.size > HLS_SEEN_MAX) seenExactUrls.iterator().let { it.next(); it.remove() }

                    if (fp in seenHashes) {
                        // Segmento identico già consegnato (anche se il server ha cambiato token/nome/media-sequence)
                        continue
                    }
                    seenHashes.add(fp)
                    if (seenHashes.size > HLS_SEEN_MAX) seenHashes.iterator().let { it.next(); it.remove() }

                    val disc = seg.discontinuity || needDiscontinuity
                    needDiscontinuity = false
                    synchronized(lock) {
                        val seq = nextLocalSeq++
                        segStore[seq] = HlsSeg(seq, seg.duration, bytes, disc)
                        windowOrder.addLast(seq)
                        while (windowOrder.size > HLS_WINDOW_SIZE) {
                            val popped = windowOrder.removeFirst()
                            if (segStore[popped]?.discontinuity == true) discontinuitySeq++
                        }
                        while (segStore.size > HLS_KEEP_SEGMENTS) {
                            val oldest = segStore.keys.first()
                            segStore.remove(oldest)
                        }
                        if (windowOrder.size >= minOf(2, candidates.size.coerceAtLeast(1))) {
                            readyLatch.countDown()
                        }
                        lock.notifyAll()
                    }
                    added++
                    lastNewSegAt = System.currentTimeMillis()
                }

                if (added > 0 && readyLatch.count > 0) readyLatch.countDown()

                if (authErrorOnSeg) {
                    // Token scaduto durante il download segmento: ri-risolvi subito dall'URL originale
                    variantUrl = null
                    forceReResolve = true
                    try { cookies.cookieStore.removeAll() } catch (_: Throwable) {}
                    continue
                }

                val now = System.currentTimeMillis()
                val staleMs = now - lastNewSegAt
                val staleLimit = maxOf(4_500L, targetDurationSec * 1_100L)
                if (added == 0 && staleMs >= staleLimit) {
                    // Playlist ferma sugli stessi segmenti (token/route stantio): rinnova subito dall'URL di ingresso
                    variantUrl = null
                    forceReResolve = true
                    if (staleMs > 20_000L && nextLocalSeq > 1L) {
                        needDiscontinuity = true
                    }
                    try { Thread.sleep(400) } catch (_: InterruptedException) { break }
                    continue
                }

                val sleepMs = if (added > 0) {
                    (targetDurationSec * 450L).coerceIn(900L, 2_800L)
                } else {
                    750L
                }
                try { Thread.sleep(sleepMs) } catch (_: InterruptedException) { break }
            }
            readyLatch.countDown()
        }

        override fun handle(method: String, path: String, out: OutputStream) {
            val isHead = method.equals("HEAD", ignoreCase = true)
            if (path.endsWith("/live.m3u8")) {
                try { readyLatch.await(10, TimeUnit.SECONDS) } catch (_: InterruptedException) {}
                if (stopped) {
                    writeSimple(out, 503, "Service Unavailable")
                    return
                }
                if (bypassToDirect) {
                    val hdr = "HTTP/1.1 302 Found\r\nLocation: $entryUrl\r\nConnection: close\r\nContent-Length: 0\r\n\r\n"
                    out.write(hdr.toByteArray(Charsets.US_ASCII))
                    out.flush()
                    return
                }
                val manifest = synchronized(lock) {
                    if (windowOrder.isEmpty()) null else buildManifestLocked()
                }
                if (manifest == null) {
                    writeSimple(out, 503, "Service Unavailable")
                    return
                }
                val body = manifest.toByteArray(Charsets.UTF_8)
                val hdr = "HTTP/1.1 200 OK\r\n" +
                    "Content-Type: application/vnd.apple.mpegurl\r\n" +
                    "Cache-Control: no-store, no-cache\r\n" +
                    "Content-Length: ${body.size}\r\n" +
                    "Connection: close\r\n\r\n"
                out.write(hdr.toByteArray(Charsets.US_ASCII))
                if (!isHead) out.write(body)
                out.flush()
                return
            }

            val segName = path.substringAfterLast('/')
            if (segName.startsWith("seg_") && segName.endsWith(".ts")) {
                val seq = segName.removePrefix("seg_").removeSuffix(".ts").toLongOrNull()
                val seg = if (seq != null) synchronized(lock) { segStore[seq] } else null
                if (seg == null) {
                    writeSimple(out, 404, "Not Found")
                    return
                }
                val hdr = "HTTP/1.1 200 OK\r\n" +
                    "Content-Type: video/mp2t\r\n" +
                    "Cache-Control: no-store\r\n" +
                    "Content-Length: ${seg.bytes.size}\r\n" +
                    "Connection: close\r\n\r\n"
                out.write(hdr.toByteArray(Charsets.US_ASCII))
                if (!isHead) out.write(seg.bytes)
                out.flush()
                return
            }
            writeSimple(out, 404, "Not Found")
        }

        private fun buildManifestLocked(): String {
            val firstSeq = windowOrder.first()
            val sb = StringBuilder(512)
            sb.append("#EXTM3U\n")
            sb.append("#EXT-X-VERSION:3\n")
            sb.append("#EXT-X-TARGETDURATION:").append(targetDurationSec + 1).append('\n')
            sb.append("#EXT-X-MEDIA-SEQUENCE:").append(firstSeq).append('\n')
            if (discontinuitySeq > 0L) {
                sb.append("#EXT-X-DISCONTINUITY-SEQUENCE:").append(discontinuitySeq).append('\n')
            }
            for (seq in windowOrder) {
                val seg = segStore[seq] ?: continue
                if (seg.discontinuity) sb.append("#EXT-X-DISCONTINUITY\n")
                sb.append("#EXTINF:").append(String.format(Locale.US, "%.3f", seg.duration)).append(",\n")
                sb.append("seg_").append(seq).append(".ts\n")
            }
            return sb.toString()
        }
    }

    private inner class TsSession(
        override val id: String,
        private val entryUrl: String,
        private val ua: String,
        private val headers: Map<String, String>
    ) : Session {
        @Volatile private var stopped = false
        @Volatile private var upstreamDead = false
        @Volatile private var activeConn: HttpURLConnection? = null
        private var worker: Thread? = null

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
            var afterReconnect = false
            var consecutiveErrors = 0
            var everDelivered = false

            while (!stopped) {
                val resp = openFollowingRedirects(
                    entryUrl, ua, headers, cookies,
                    connectMs = 8_000, readMs = 10_000, accept = "*/*"
                )
                if (resp == null || resp.code !in 200..299) {
                    val code = resp?.code ?: 0
                    try { resp?.conn?.disconnect() } catch (_: Throwable) {}
                    if (!everDelivered && code in listOf(401, 403, 404, 410)) {
                        upstreamDead = true
                        firstDataLatch.countDown()
                        break
                    }
                    consecutiveErrors++
                    if (consecutiveErrors >= 10) {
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
                val outBuf = ByteArrayOutputStream(TS_CHUNK_TARGET + TS_PACKET_SIZE)
                val readBuf = ByteArray(TS_PACKET_SIZE * 128) // 24 KB
                val carry = ByteArray(TS_PACKET_SIZE * 4)
                var carryLen = 0
                var gotBytesThisConn = false

                try {
                    BufferedInputStream(resp.conn.inputStream, 64 * 1024).use { inp ->
                        while (!stopped) {
                            val n = inp.read(readBuf)
                            if (n <= 0) break
                            gotBytesThisConn = true

                            // Combina eventuale residuo parziale (< 188 byte) con i nuovi byte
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
                                    // Riallinea al byte di sync MPEG-TS 0x47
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

                                val pts = extractVideoPts(work, off)
                                if (afterReconnect) {
                                    if (pts >= 0L && lastMaxVideoPts >= 0L) {
                                        val diff = ptsDiff(pts, lastMaxVideoPts)
                                        if (diff in -(45L * PTS_CLOCK)..0L && droppedOnReconnect < MAX_DROP_BYTES_ON_RECONNECT) {
                                            // Pacchetto duplicato dal pre-buffer del server: scarta per evitare salti indietro
                                            droppedOnReconnect += TS_PACKET_SIZE
                                            off += TS_PACKET_SIZE
                                            continue
                                        } else {
                                            // Riallineato esattamente al punto in cui si era interrotto (o cambio clock)
                                            afterReconnect = false
                                            lastMaxVideoPts = pts
                                        }
                                    } else if (droppedOnReconnect < MAX_DROP_BYTES_ON_RECONNECT) {
                                        val pid = ((work[off + 1].toInt() and 0x1F) shl 8) or (work[off + 2].toInt() and 0xFF)
                                        if (pid != 0) {
                                            droppedOnReconnect += TS_PACKET_SIZE
                                            off += TS_PACKET_SIZE
                                            continue
                                        }
                                    } else {
                                        afterReconnect = false
                                    }
                                } else if (pts >= 0L) {
                                    if (lastMaxVideoPts < 0L || ptsDiff(pts, lastMaxVideoPts) > 0L) {
                                        lastMaxVideoPts = pts
                                    }
                                }

                                outBuf.write(work, off, TS_PACKET_SIZE)
                                off += TS_PACKET_SIZE
                                if (outBuf.size() >= TS_CHUNK_TARGET) {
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
            // Consuma le intestazioni HTTP fino alla riga vuota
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

    /** Avvia una nuova sessione proxy (fermando l'eventuale precedente) e restituisce l'URL locale 127.0.0.1. */
    @Synchronized
    fun startSession(url: String, isHls: Boolean, ua: String, headers: Map<String, String>): String? {
        val p = ensureStarted()
        if (p <= 0) return null
        activeSession?.stop()
        val sid = "s${idSeq.incrementAndGet()}"
        val session: Session = if (isHls) {
            HlsSession(sid, url, ua, LinkedHashMap(headers))
        } else {
            TsSession(sid, url, ua, LinkedHashMap(headers))
        }
        activeSession = session
        session.start()
        return if (isHls) "http://127.0.0.1:$p/hls/$sid/live.m3u8"
        else "http://127.0.0.1:$p/ts/$sid/live.ts"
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
