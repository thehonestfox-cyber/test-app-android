package it.mio.iptv

import android.util.JsonReader
import android.util.JsonToken
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.zip.GZIPInputStream

/**
 * Integrazione delle playlist M3U / Xtream italiane provenienti da Vegeta TV (v11.7).
 *
 * Funzionamento:
 *  1. Scarica dinamicamente l'elenco aggiornato dei server dal bootstrap di Vegeta TV
 *     (`http://vegetatvoficial.duckdns.org/bootstrap.php`) con le stesse intestazioni dell'APK.
 *  2. Filtra le playlist italiane (bandiera 🇮🇹 o parole chiave Italia/Italy/IT nei flag del server).
 *  3. Per ogni server italiano:
 *     - se è un URL Xtream (`get.php` / `player_api.php`), interroga solo le categorie live italiane
 *       (prima via cache proxy `xtream_cache.php`, poi direttamente su `player_api.php`) e costruisce
 *       i flussi live `.m3u8` con fallback automatico `.ts` (evitando VOD/serie e download da decine di MB);
 *     - se l'API Xtream non risponde o il server è una playlist M3U diretta, legge lo stream M3U
 *       riga per riga tenendo solo i canali live italiani.
 *  4. Unisce i canali duplicati (mantenendo tutti i server funzionanti nei `fallbacks`) e salva
 *     il risultato su disco (`vegeta_it_v1.json`) per un avvio istantaneo.
 */
object VegetaPlaylists {
    private const val TAG = "VegetaPlaylists"
    private const val CACHE_FILE = "vegeta_it_v1.json"
    private const val REFRESH_MS = 15 * 60_000L
    private const val SOURCE_RANK = 2

    private const val BOOTSTRAP_BASE = "http://vegetatvoficial.duckdns.org"
    private const val BOOTSTRAP_URL = "$BOOTSTRAP_BASE/bootstrap.php"
    private const val XTREAM_CACHE_URL = "$BOOTSTRAP_BASE/xtream_cache.php"
    private const val DEFAULT_VERSION_CODE = 27 // Vegeta TV v11.7

    private const val UA_ANDROID = "VegetaTV-Android/1.0"
    private const val UA_XTREAM_DIRECT = "Mozilla/5.0 (compatible; VegetaTVCache/2.0)"
    private const val UA_PLAYER = "Mozilla/5.0 (Android TV; VegetaTV/1.0)"

    private const val MAX_WORKING_SERVERS = 5
    private const val MAX_DIRECT_CAT_CALLS = 25
    private const val MAX_CHANNELS_PER_SERVER = 3500
    private const val MAX_M3U_BYTES = 20L * 1024L * 1024L
    private const val MAX_M3U_LINES = 250_000
    private const val REFRESH_BUDGET_MS = 35_000L

    private const val FLAG_ITALY = "\uD83C\uDDEE\uD83C\uDDF9" // 🇮🇹
    private const val RI_START = 0x1F1E6 // Regional Indicator Symbol Letter A
    private const val RI_END = 0x1F1FF   // Regional Indicator Symbol Letter Z
    private const val RI_I = 0x1F1EE
    private const val RI_T = 0x1F1F9

    data class ServerInfo(
        val index: Int,
        val name: String,
        val url: String,
        val flags: String,
        val primaryItaly: Boolean,
        val dedicatedItaly: Boolean,
        val working: Boolean = false,
        val channelCount: Int = 0
    )

    private data class XtreamCreds(
        val baseUrl: String,
        val username: String,
        val password: String
    )

    private data class XtreamCat(
        val id: String,
        val name: String
    )

    private data class BootstrapPayload(
        val serversText: String,
        val serversVersion: String
    )

    private val refreshLock = Any()
    @Volatile private var memCatalog: List<Channel>? = null
    @Volatile private var memServers: List<ServerInfo>? = null
    @Volatile private var memFetchedAt = 0L

    /** Stato sintetico mostrato in Impostazioni › Admin › Playlist. */
    @Volatile var diag = "Playlist italiane Vegeta TV: in attesa di sincronizzazione"
        private set

    // --- Regex di classificazione lingua/categoria/pulizia nomi ---

    private val diacriticsRe = Regex("""\p{M}+""")
    private val italyKeywordRe = Regex("""(?<![\p{L}\p{N}])(it|italy|italie|italia|italian|italiano)(?![\p{L}\p{N}])""")

    private val adultRe = Regex(
        """\b(xxx|adult|adults|adulti|porn|porno|18\+|for adults|erotic|erotico|hot club|sex|sexy|playboy|brazzers|redlight|penthouse|dorcel|private tv|vivid)\b""",
        RegexOption.IGNORE_CASE
    )

    private val explicitItalyCatWordRe = Regex(
        """\b(italia|italian|italiano|italiani|italiane|italy|italie)\b""",
        RegexOption.IGNORE_CASE
    )
    private val explicitItalyCatPrefixRe = Regex(
        """^\s*[\[\(|•●▪►▸★☆\-]*\s*(it|ita)\s*([|:\-/\[\]()•●▪►▸★☆]|$)""",
        RegexOption.IGNORE_CASE
    )
    private val explicitItalyCatSpacePrefixRe = Regex(
        """^\s*(it|ita)\s+(generali|intrattenimento|sport|calcio|cinema|film|serie|sky|dazn|rai|mediaset|dtt|bambini|kids|documentari|doc|news|notizie|musica|music|regioni|regionali|primafila|prima fila|formula|motogp|live|tv|hd|fhd|4k|sd|hevc|raw|vip|premium|full|canali|nazionali)\b""",
        RegexOption.IGNORE_CASE
    )
    private val explicitItalyCatDelimRe = Regex(
        """([|:\-/\[\]()•●▪►▸★☆])\s*(it|ita)\s*([|:\-/\[\]()•●▪►▸★☆]|$)""",
        RegexOption.IGNORE_CASE
    )
    private val explicitItalyCatSuffixRe = Regex("""\s+(it|ita)\s*$""", RegexOption.IGNORE_CASE)
    private val italianBrandCatRe = Regex(
        """\b(rai|mediaset|tivusat|tivu sat|digitale terrestre|dtt italia|sky italia|sky calcio|sky primafila|prima fila|primafila|dazn italia|zona dazn|serie a|serie b|serie c|sportitalia|canali italiani|tv italiana)\b""",
        RegexOption.IGNORE_CASE
    )

    private val foreignPrefixRe = Regex(
        """^\s*[\[\(|•●▪►▸★☆\-]*\s*(fr|es|esp|de|ger|at|ch|uk|gb|us|usa|ca|pt|br|lat|mx|ar|tr|pl|ro|al|alb|nl|be|gr|ru|ua|bg|rs|hr|ba|mk|si|cz|sk|hu|se|no|dk|fi|ie|in|pk|af|au|nz|jp|kr|cn|il|ir|ku|vn|th|ph|id|my)\s*[|:\-/\[\]()•●▪►▸★☆]""",
        RegexOption.IGNORE_CASE
    )
    private val foreignWordRe = Regex(
        """\b(france|french|francais|espana|spain|espanol|germany|deutsch|deutschland|austria|osterreich|suisse|schweiz|united kingdom|uk sport|usa|america|canada|portugal|brazil|brasil|latino|mexico|arabic|arabia|turkey|turkiye|poland|polska|romania|albania|netherlands|dutch|belgium|belgique|greece|greek|russia|russian|ukraine|bulgaria|serbia|croatia|ex[\-\s]?yu|exyu|bosnia|slovakia|czech|hungary|sweden|norway|denmark|finland|india|pakistan|africa|australia|kurdish|israel|iran)\b""",
        RegexOption.IGNORE_CASE
    )

    private val italianChannelNameRe = Regex(
        """\b(rai ?[1-5]|rai ?(news|sport|movie|premium|storia|scuola|gulp|yoyo|play)|canale ?5|italia ?1|italia ?2|rete ?4|la ?7|la ?5|tv ?8|20 ?mediaset|mediaset|iris|cine ?34|focus|top ?crime|giallo|dmax|real ?time|nove|cielo|sportitalia|super ?tennis|sky ?sport ?(uno|calcio|arena|max|tennis|basket|motogp|f1|golf|24|25\d)|sky ?cinema ?(uno|due|collection|family|action|suspense|romance|drama|comedy)|sky ?uno|sky ?tg ?24|sky ?arte|sky ?serie|sky ?calcio|primafila|prima fila|zona ?dazn|dazn ?italia|motor ?trend|tgcom ?24|tv ?2000|canale ?italia|twenty ?seven)\b""",
        RegexOption.IGNORE_CASE
    )

    private val vodExtRe = Regex("""\.(mp4|mkv|avi|mov|wmv|flv|webm|m4v)$""", RegexOption.IGNORE_CASE)
    private val groupRe = Regex("group-title=\"([^\"]*)\"", RegexOption.IGNORE_CASE)
    private val logoRe = Regex("tvg-logo=\"([^\"]*)\"", RegexOption.IGNORE_CASE)

    private val leadingDecorRe = Regex("""^[\s•●▪►▸★☆◆◇■□|\-:]+""")
    private val trailingDecorRe = Regex("""[\s•●▪►▸★☆◆◇■□|\-:]+$""")
    private val prefixItSepRe = Regex("""^\s*[\[\(|]?\s*(it|ita|italia|italy)\s*[\]\)|:\-]+\s*""", RegexOption.IGNORE_CASE)
    private val prefixItSpaceRe = Regex("""^\s*(it|ita)\s+(?=\S)""", RegexOption.IGNORE_CASE)
    private val trailingItRe = Regex("""\s+\b(it|ita|italy)\b$""", RegexOption.IGNORE_CASE)
    private val separatorRe = Regex("""[=#*\-_~]{3,}""")
    private val wrapDecorRe = Regex("""^[\s=#*\-•●▪►▸★☆_~+<>|:/\\]{2,}.*[\s=#*\-•●▪►▸★☆_~+<>|:/\\]{2,}$""")
    private val skyCalcioNumRe = Regex("""\bSKY\s+CALCIO\s+(25[1-9]|[1-9])\b""", RegexOption.IGNORE_CASE)
    private val skyCalcioPlainRe = Regex("""^SKY\s+CALCIO$""", RegexOption.IGNORE_CASE)
    private val multiSpaceRe = Regex("""\s+""")

    private val plusShiftRe = Regex("""\+(\d{1,2})\b""")
    private val nonAlnumRe = Regex("""[^a-z0-9]+""")
    private val tokRe = Regex("""\d+|\D+""")
    private val qualityTok = setOf("fhd", "hd", "sd", "uhd", "4k", "hevc", "h265", "h264", "1080p", "720p")
    private val numWords = mapOf("uno" to "1", "due" to "2", "tre" to "3")

    private val jsonArrayWrapperKeys = setOf("data", "items", "streams", "channels", "results", "categories", "live", "list")

    // ---------- API pubblica ----------

    /** true se il catalogo Vegeta TV è già stato scaricato di recente in questa sessione. */
    fun isFresh(): Boolean = memCatalog != null && System.currentTimeMillis() - memFetchedAt < REFRESH_MS

    /** Restituisce subito i canali italiani già salvati (memoria -> disco), senza rete. */
    fun cached(cacheDir: File): List<Channel> {
        memCatalog?.let { return it }
        loadCache(cacheDir)
        return memCatalog ?: emptyList()
    }

    /** Restituisce le playlist italiane rilevate (memoria -> disco), senza rete. */
    fun cachedServers(cacheDir: File): List<ServerInfo> {
        memServers?.let { return it }
        loadCache(cacheDir)
        return memServers ?: emptyList()
    }

    /** Restituisce tutti gli URL noti nel catalogo Vegeta TV per il nome canale indicato. */
    fun fallbacksForName(cacheDir: File, channelName: String): List<String> {
        val target = mergeKey(channelName)
        if (target.isEmpty()) return emptyList()
        val ch = cached(cacheDir).firstOrNull { mergeKey(it.name) == target } ?: return emptyList()
        return (listOf(ch.url) + ch.fallbacks).filter { it.isNotEmpty() }.distinct()
    }

    /**
     * Scarica l'elenco server dal bootstrap di Vegeta TV, seleziona le playlist italiane e carica
     * i canali live italiani (con cache su disco). Da chiamare fuori dal thread UI.
     */
    fun refresh(cacheDir: File, force: Boolean = false): List<Channel> {
        val now = System.currentTimeMillis()
        if (!force) {
            memCatalog?.let { if (now - memFetchedAt < REFRESH_MS) return it }
        }
        synchronized(refreshLock) {
            val now2 = System.currentTimeMillis()
            if (!force) {
                memCatalog?.let { if (now2 - memFetchedAt < REFRESH_MS) return it }
            }
            val startedAt = System.currentTimeMillis()
            val payload = fetchBootstrap()
            if (payload == null) {
                val prev = cached(cacheDir)
                diag = if (prev.isNotEmpty()) {
                    "Vegeta TV non raggiungibile · uso cache (${prev.size} canali)"
                } else {
                    "Vegeta TV non raggiungibile al momento"
                }
                return prev
            }

            val allServers = parseServersText(payload.serversText)
            val italianServers = selectItalianServers(allServers)
            if (italianServers.isEmpty()) {
                val prev = cached(cacheDir)
                diag = "Nessuna playlist italiana trovata su Vegeta TV (${allServers.size} server totali)"
                Log.d(TAG, diag)
                return prev
            }

            val updatedServers = ArrayList<ServerInfo>(italianServers.size)
            val collected = ArrayList<Channel>()
            var workingCount = 0

            // Elabora i server italiani a piccoli blocchi in parallelo finché non ne trova fino a MAX_WORKING_SERVERS attivi
            val batchSize = 3
            var cursor = 0
            while (cursor < italianServers.size && workingCount < MAX_WORKING_SERVERS) {
                if (System.currentTimeMillis() - startedAt > REFRESH_BUDGET_MS && workingCount > 0) break
                val end = minOf(cursor + batchSize, italianServers.size)
                val batch = italianServers.subList(cursor, end)
                val pool = Executors.newFixedThreadPool(batch.size)
                val futures = batch.map { srv ->
                    pool.submit(Callable { fetchServerChannels(srv) })
                }
                for (i in batch.indices) {
                    val srv = batch[i]
                    val chs = try { futures[i].get() } catch (_: Exception) { emptyList() }
                    val ok = chs.isNotEmpty()
                    if (ok) {
                        workingCount++
                        collected.addAll(chs)
                    }
                    updatedServers.add(srv.copy(working = ok, channelCount = chs.size))
                }
                pool.shutdown()
                cursor = end
            }
            // Conserva anche gli eventuali server italiani rimanenti nell'elenco visibile in Admin
            while (cursor < italianServers.size) {
                updatedServers.add(italianServers[cursor++])
            }

            Log.d(
                TAG,
                "Vegeta TV: ${allServers.size} server totali, ${italianServers.size} italiani, " +
                    "$workingCount attivi, ${collected.size} canali grezzi"
            )

            if (collected.isEmpty()) {
                val prev = cached(cacheDir)
                memServers = updatedServers
                diag = if (prev.isNotEmpty()) {
                    "${italianServers.size} playlist italiane rilevate · 0 attive ora (uso cache: ${prev.size} canali)"
                } else {
                    "${italianServers.size} playlist italiane rilevate · nessun canale disponibile ora"
                }
                saveCache(cacheDir, prev, updatedServers, payload.serversVersion)
                return prev
            }

            val merged = MandraStreams.mergeChannels(collected)
            memCatalog = merged
            memServers = updatedServers
            memFetchedAt = System.currentTimeMillis()
            diag = "$workingCount/${italianServers.size} playlist italiane attive · ${merged.size} canali"
            saveCache(cacheDir, merged, updatedServers, payload.serversVersion)
            return merged
        }
    }

    // ---------- 1) Bootstrap Vegeta TV (replica fedele di Lf52) ----------

    private fun fetchBootstrap(): BootstrapPayload? {
        val first = fetchBootstrapOnce(DEFAULT_VERSION_CODE) ?: return null
        val text = first.optString("servers_text", "")
        val url = first.optString("servers_url", "").trim()
        val version = first.optString("servers_version", "").trim()
        if (text.isNotBlank()) return BootstrapPayload(text, version)
        if (url.isNotBlank()) {
            fetchServersUrl(url, DEFAULT_VERSION_CODE)?.let { return BootstrapPayload(it, version) }
        }
        // Se Vegeta TV ha alzato il versionCode minimo, riprova una volta con la versione dichiarata dal server
        val bumped = maxOf(
            first.optInt("latest_version_code", 0),
            first.optInt("minimum_version_code", 0)
        )
        if (bumped > DEFAULT_VERSION_CODE) {
            val second = fetchBootstrapOnce(bumped) ?: return null
            val t2 = second.optString("servers_text", "")
            val u2 = second.optString("servers_url", "").trim()
            val v2 = second.optString("servers_version", "").trim()
            if (t2.isNotBlank()) return BootstrapPayload(t2, v2)
            if (u2.isNotBlank()) {
                fetchServersUrl(u2, bumped)?.let { return BootstrapPayload(it, v2) }
            }
        }
        return null
    }

    private fun fetchBootstrapOnce(versionCode: Int): JSONObject? {
        val url = "$BOOTSTRAP_URL?v=${System.currentTimeMillis()}"
        val headers = mapOf(
            "X-Vegeta-Version-Code" to versionCode.toString(),
            "X-Vegeta-Servers-Direct" to "1",
            "Accept" to "application/json",
            "Accept-Encoding" to "gzip",
            "Cache-Control" to "no-cache, no-store",
            "Pragma" to "no-cache",
            "User-Agent" to UA_ANDROID
        )
        val body = httpGetText(url, headers, 10_000, 25_000) ?: return null
        return try {
            JSONObject(body.removePrefix("\uFEFF").trim())
        } catch (_: Exception) {
            null
        }
    }

    private fun fetchServersUrl(serversUrl: String, versionCode: Int): String? {
        val resolved = try {
            if (serversUrl.startsWith("http://", true) || serversUrl.startsWith("https://", true)) serversUrl
            else URI("$BOOTSTRAP_BASE/").resolve(serversUrl).toString()
        } catch (_: Exception) {
            serversUrl
        }
        val headers = mapOf(
            "X-Vegeta-Version-Code" to versionCode.toString(),
            "X-Vegeta-Servers-Direct" to "1",
            "Accept" to "text/plain",
            "Accept-Encoding" to "gzip",
            "Cache-Control" to "no-cache",
            "User-Agent" to UA_ANDROID
        )
        return httpGetText(resolved, headers, 10_000, 25_000)?.removePrefix("\uFEFF")?.takeIf { it.isNotBlank() }
    }

    private fun parseServersText(text: String): List<ServerInfo> {
        val out = ArrayList<ServerInfo>()
        val seenUrls = HashSet<String>()
        var idx = 0
        for (rawLine in text.lineSequence()) {
            val clean = rawLine.trim().trimStart('\uFEFF', '\u200B', '\u2060').trim()
            if (clean.isEmpty() || clean.startsWith("#")) continue
            val ws = clean.indexOfFirst { it.isWhitespace() }
            val url = if (ws < 0) clean else clean.substring(0, ws).trim()
            val flags = if (ws < 0) "" else clean.substring(ws).trim()
            if (!url.startsWith("http://", ignoreCase = true) && !url.startsWith("https://", ignoreCase = true)) {
                continue
            }
            if (!seenUrls.add(url)) continue
            idx++
            val primary = isPrimaryItalyFlags(flags)
            val anyIt = hasItalyFlags(flags)
            val dedicated = anyIt && !hasOtherRegionFlag(flags)
            out.add(
                ServerInfo(
                    index = idx,
                    name = "Server $idx",
                    url = url,
                    flags = flags,
                    primaryItaly = primary,
                    dedicatedItaly = dedicated
                )
            )
        }
        return out
    }

    // ---------- 2) Selezione server italiani (replica di ServerRegion.ITALY + supporto multi-flag) ----------

    private fun normalizeForMatch(s: String): String =
        diacriticsRe.replace(Normalizer.normalize(s, Normalizer.Form.NFD), "")
            .lowercase(Locale.ROOT)
            .replace('\u2019', '\'')

    /** Restituisce tutte le coppie di Regional Indicator (bandiere emoji) presenti nella stringa. */
    private fun extractFlagPairs(s: String): List<Pair<Int, Int>> {
        val out = ArrayList<Pair<Int, Int>>()
        var i = 0
        while (i < s.length) {
            val cp1 = s.codePointAt(i)
            val n1 = Character.charCount(cp1)
            if (cp1 in RI_START..RI_END && i + n1 < s.length) {
                val cp2 = s.codePointAt(i + n1)
                if (cp2 in RI_START..RI_END) {
                    out.add(cp1 to cp2)
                    i += n1 + Character.charCount(cp2)
                    continue
                }
            }
            i += n1
        }
        return out
    }

    private fun hasOtherRegionFlag(s: String): Boolean =
        extractFlagPairs(s).any { (a, b) -> a != RI_I || b != RI_T }

    private fun hasItalyFlags(flags: String): Boolean {
        if (flags.isBlank()) return false
        if (FLAG_ITALY in flags) return true
        return italyKeywordRe.containsMatchIn(normalizeForMatch(flags))
    }

    /** Esattamente la logica di `Lpw2.f` in Vegeta TV: prima bandiera emoji = 🇮🇹, oppure parola chiave Italia/IT. */
    private fun isPrimaryItalyFlags(flags: String): Boolean {
        if (flags.isBlank()) return false
        val pairs = extractFlagPairs(flags)
        if (pairs.isNotEmpty()) {
            val first = pairs.first()
            return first.first == RI_I && first.second == RI_T
        }
        return italyKeywordRe.containsMatchIn(normalizeForMatch(flags))
    }

    private fun selectItalianServers(all: List<ServerInfo>): List<ServerInfo> {
        val dedicated = all.filter { it.dedicatedItaly }
        val primaryMulti = all.filter { it.primaryItaly && !it.dedicatedItaly }
        val secondaryMulti = all.filter { hasItalyFlags(it.flags) && !it.primaryItaly && !it.dedicatedItaly }
        val explicit = dedicated + primaryMulti + secondaryMulti
        if (explicit.isNotEmpty()) return explicit
        // Fallback prudente solo se il bootstrap non riporta bandiere nazionali esplicite
        return all.filter { it.flags.isBlank() || !hasOtherRegionFlag(it.flags) }.take(3)
    }

    // ---------- 3) Caricamento canali da un singolo server (Xtream Live API + fallback M3U streaming) ----------

    private fun fetchServerChannels(server: ServerInfo): List<Channel> {
        val creds = parseXtreamCreds(server.url)
        if (creds != null) {
            val fromApi = fetchXtreamItalianLive(creds, server.dedicatedItaly)
            if (fromApi.isNotEmpty()) return fromApi
            // Se player_api.php è disabilitato/bloccato, prova lo stream M3U di get.php
            val candidates = buildList {
                if (server.url.contains("get.php", ignoreCase = true)) {
                    add(withXtreamM3uFormat(server.url, "m3u_plus", "m3u8"))
                    if (server.url !in this) add(server.url)
                } else {
                    add(
                        "${creds.baseUrl}/get.php?username=${encodeQuery(creds.username)}" +
                            "&password=${encodeQuery(creds.password)}&type=m3u_plus&output=m3u8"
                    )
                }
            }
            for (u in candidates) {
                val fromM3u = fetchM3uItalianLive(u, server.dedicatedItaly)
                if (fromM3u.isNotEmpty()) return fromM3u
            }
            return emptyList()
        }
        return fetchM3uItalianLive(server.url, server.dedicatedItaly)
    }

    private fun parseXtreamCreds(rawUrl: String): XtreamCreds? {
        return try {
            val u = URL(rawUrl)
            val path = (u.path ?: "").lowercase(Locale.ROOT)
            if (!path.contains("get.php") && !path.contains("player_api.php")) return null
            val q = u.query ?: return null
            val params = HashMap<String, String>()
            for (pair in q.split('&')) {
                val eq = pair.indexOf('=')
                if (eq <= 0) continue
                val rawK = pair.substring(0, eq)
                val rawV = pair.substring(eq + 1)
                val k = (try { java.net.URLDecoder.decode(rawK, "UTF-8") } catch (_: Exception) { rawK }).lowercase(Locale.ROOT)
                val v = try { java.net.URLDecoder.decode(rawV, "UTF-8") } catch (_: Exception) { rawV }
                params[k] = v
            }
            val user = params["username"] ?: params["user"] ?: ""
            val pass = params["password"] ?: params["pass"] ?: ""
            if (user.isBlank() || pass.isBlank()) return null
            val base = "${u.protocol}://${u.authority}".trimEnd('/')
            XtreamCreds(base, user, pass)
        } catch (_: Exception) {
            null
        }
    }

    private fun fetchXtreamItalianLive(creds: XtreamCreds, dedicatedItaly: Boolean): List<Channel> {
        var useCacheProxy = true
        val catsRes = fetchXtreamCategories(creds, tryProxy = true)
        if (catsRes.second) useCacheProxy = false
        val cats = catsRes.first
        val selectedCats = selectItalianCategories(cats, dedicatedItaly)
        val catNames = selectedCats.associate { it.id to it.name }

        // Se conosciamo le categorie ma nessuna è italiana (server estero), evita di scaricare canali inutili
        if (cats.isNotEmpty() && selectedCats.isEmpty()) return emptyList()

        val out = ArrayList<Channel>()
        if (selectedCats.isNotEmpty() && selectedCats.size <= MAX_DIRECT_CAT_CALLS) {
            for (cat in selectedCats) {
                if (out.size >= MAX_CHANNELS_PER_SERVER) break
                val batch = fetchXtreamLiveStreams(
                    creds = creds,
                    categoryId = cat.id,
                    allowedCatNames = catNames,
                    dedicatedItaly = dedicatedItaly,
                    tryProxy = useCacheProxy,
                    onProxyFailed = { useCacheProxy = false },
                    limit = MAX_CHANNELS_PER_SERVER - out.size
                )
                out.addAll(batch)
            }
            if (out.isNotEmpty()) return out
        }

        // Fallback streaming su tutti i live (senza category_id) filtrando in O(1) RAM per category_id / nome italiano
        return fetchXtreamLiveStreams(
            creds = creds,
            categoryId = null,
            allowedCatNames = catNames,
            dedicatedItaly = dedicatedItaly,
            tryProxy = useCacheProxy,
            onProxyFailed = { useCacheProxy = false },
            limit = MAX_CHANNELS_PER_SERVER
        )
    }

    /** Restituisce (categorie, proxyFailed). */
    private fun fetchXtreamCategories(creds: XtreamCreds, tryProxy: Boolean): Pair<List<XtreamCat>, Boolean> {
        var proxyFailed = false
        if (tryProxy) {
            val proxyBody = postXtreamCacheText(creds, "get_live_categories", emptyMap(), 8_000, 15_000)
            val parsed = parseCategoriesJson(proxyBody)
            if (parsed.isNotEmpty()) return parsed to false
            proxyFailed = true
        }
        val directUrl = buildPlayerApiUrl(creds, "get_live_categories", emptyMap())
        val directBody = httpGetText(
            directUrl,
            mapOf("User-Agent" to UA_XTREAM_DIRECT, "Accept" to "application/json,text/plain,*/*", "Accept-Encoding" to "gzip"),
            8_000,
            18_000
        )
        return parseCategoriesJson(directBody) to proxyFailed
    }

    private fun parseCategoriesJson(body: String?): List<XtreamCat> {
        if (body.isNullOrBlank()) return emptyList()
        val trimmed = body.removePrefix("\uFEFF").trim()
        val arr = try {
            when {
                trimmed.startsWith("[") -> JSONArray(trimmed)
                trimmed.startsWith("{") -> {
                    val obj = JSONObject(trimmed)
                    jsonArrayWrapperKeys.firstNotNullOfOrNull { k -> obj.optJSONArray(k) }
                }
                else -> null
            }
        } catch (_: Exception) {
            null
        } ?: return emptyList()

        val out = ArrayList<XtreamCat>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("category_id", "").trim()
            if (id.isEmpty()) continue
            val name = o.optString("category_name", "")
                .ifBlank { o.optString("category_title", "") }
                .ifBlank { o.optString("name", "") }
                .trim()
            out.add(XtreamCat(id, name))
        }
        return out
    }

    private fun fetchXtreamLiveStreams(
        creds: XtreamCreds,
        categoryId: String?,
        allowedCatNames: Map<String, String>,
        dedicatedItaly: Boolean,
        tryProxy: Boolean,
        onProxyFailed: () -> Unit,
        limit: Int
    ): List<Channel> {
        if (limit <= 0) return emptyList()
        val extra = if (!categoryId.isNullOrBlank()) mapOf("category_id" to categoryId) else emptyMap()
        if (tryProxy) {
            val viaProxy = openXtreamCacheStream(creds, "get_live_streams", extra, 8_000, 20_000) { stream ->
                parseXtreamLiveReader(stream, creds, categoryId, allowedCatNames, dedicatedItaly, limit)
            }
            if (viaProxy != null && viaProxy.isNotEmpty()) return viaProxy
            if (viaProxy == null) onProxyFailed()
        }
        val directUrl = buildPlayerApiUrl(creds, "get_live_streams", extra)
        val headers = mapOf(
            "User-Agent" to UA_XTREAM_DIRECT,
            "Accept" to "application/json,text/plain,*/*",
            "Accept-Encoding" to "gzip",
            "Cache-Control" to "no-cache"
        )
        return openGetStream(directUrl, headers, 8_000, 22_000) { stream ->
            parseXtreamLiveReader(stream, creds, categoryId, allowedCatNames, dedicatedItaly, limit)
        } ?: emptyList()
    }

    private fun parseXtreamLiveReader(
        input: InputStream,
        creds: XtreamCreds,
        forcedCategoryId: String?,
        allowedCatNames: Map<String, String>,
        dedicatedItaly: Boolean,
        limit: Int
    ): List<Channel> {
        val br = BufferedReader(InputStreamReader(input, Charsets.UTF_8), 16 * 1024)
        br.mark(2)
        val first = br.read()
        if (first != -1 && first != 0xFEFF) br.reset()
        if (first == -1) return emptyList()

        val encUser = encodeSegment(creds.username)
        val encPass = encodeSegment(creds.password)
        val livePrefix = "${creds.baseUrl}/live/$encUser/$encPass/"

        val explicitMatches = ArrayList<Channel>()
        val genericMatches = ArrayList<Channel>()
        var sawForeign = false

        val reader = JsonReader(br)
        reader.isLenient = true
        try {
            when (reader.peek()) {
                JsonToken.BEGIN_ARRAY -> {
                    readLiveArray(
                        reader, livePrefix, forcedCategoryId, allowedCatNames, dedicatedItaly,
                        limit, explicitMatches, genericMatches
                    ) { sawForeign = true }
                }
                JsonToken.BEGIN_OBJECT -> {
                    reader.beginObject()
                    var stoppedEarly = false
                    while (reader.hasNext()) {
                        val key = reader.nextName()
                        if (key in jsonArrayWrapperKeys && reader.peek() == JsonToken.BEGIN_ARRAY) {
                            stoppedEarly = readLiveArray(
                                reader, livePrefix, forcedCategoryId, allowedCatNames, dedicatedItaly,
                                limit, explicitMatches, genericMatches
                            ) { sawForeign = true }
                            if (stoppedEarly) break
                        } else {
                            reader.skipValue()
                        }
                    }
                    if (!stoppedEarly) reader.endObject()
                }
                else -> return emptyList()
            }
        } catch (_: Exception) {
            // Ritorna eventuali canali già letti prima di un troncamento di rete
        } finally {
            try { reader.close() } catch (_: Exception) {}
        }

        if (allowedCatNames.isNotEmpty() || forcedCategoryId != null) return explicitMatches
        return if (explicitMatches.isNotEmpty() && sawForeign) explicitMatches
        else if (dedicatedItaly && !sawForeign) explicitMatches + genericMatches
        else explicitMatches
    }

    private fun readLiveArray(
        reader: JsonReader,
        livePrefix: String,
        forcedCategoryId: String?,
        allowedCatNames: Map<String, String>,
        dedicatedItaly: Boolean,
        limit: Int,
        explicitOut: MutableList<Channel>,
        genericOut: MutableList<Channel>,
        onForeign: () -> Unit
    ): Boolean {
        reader.beginArray()
        while (reader.hasNext()) {
            if (reader.peek() != JsonToken.BEGIN_OBJECT) {
                reader.skipValue()
                continue
            }
            var streamId = ""
            var name = ""
            var icon = ""
            var catId = forcedCategoryId ?: ""

            reader.beginObject()
            while (reader.hasNext()) {
                when (reader.nextName()) {
                    "stream_id" -> streamId = readScalarString(reader)
                    "id" -> if (streamId.isEmpty()) streamId = readScalarString(reader) else reader.skipValue()
                    "name" -> name = readScalarString(reader)
                    "title", "stream_display_name" -> if (name.isEmpty()) name = readScalarString(reader) else reader.skipValue()
                    "stream_icon" -> icon = readScalarString(reader)
                    "cover", "movie_image" -> if (icon.isEmpty()) icon = readScalarString(reader) else reader.skipValue()
                    "category_id" -> {
                        val c = readScalarString(reader)
                        if (c.isNotEmpty()) catId = c
                    }
                    else -> reader.skipValue()
                }
            }
            reader.endObject()

            if (streamId.isEmpty() || name.isEmpty()) continue
            if (isAdult(name) || isSeparatorChannel(name)) continue

            val catName = allowedCatNames[catId] ?: forcedCategoryId?.let { allowedCatNames[it] }
            if (allowedCatNames.isNotEmpty()) {
                if (catName == null) continue
                if (explicitOut.size >= limit) {
                    if (forcedCategoryId != null) return true
                    continue
                }
                buildXtreamChannel(name, catName, icon, livePrefix, streamId)?.let { explicitOut.add(it) }
            } else {
                // Nessuna mappa categorie disponibile: filtra per nome canale
                val explicitIt = isExplicitItalianName(name)
                if (explicitIt) {
                    if (explicitOut.size < limit) {
                        buildXtreamChannel(name, "", icon, livePrefix, streamId)?.let { explicitOut.add(it) }
                    }
                } else if (isExplicitForeign(name)) {
                    onForeign()
                } else if (dedicatedItaly && genericOut.size < limit) {
                    buildXtreamChannel(name, "", icon, livePrefix, streamId)?.let { genericOut.add(it) }
                }
            }
        }
        reader.endArray()
        return false
    }

    private fun buildXtreamChannel(
        rawName: String,
        rawCategory: String,
        icon: String,
        livePrefix: String,
        streamId: String
    ): Channel? {
        val cleaned = cleanChannelName(rawName)
        if (cleaned.isEmpty()) return null
        val group = cleanCategoryLabel(rawCategory)
        val encId = encodeSegment(streamId)
        val hlsUrl = "$livePrefix$encId.m3u8"
        val tsUrl = "$livePrefix$encId.ts"
        return Categorizer.build(cleaned, group, icon, hlsUrl, sourceRank = SOURCE_RANK)
            .copy(fallbacks = listOf(tsUrl))
    }

    // ---------- 4) Parser streaming M3U (per playlist dirette o fallback get.php) ----------

    private fun fetchM3uItalianLive(url: String, dedicatedItaly: Boolean): List<Channel> {
        val headers = mapOf(
            "User-Agent" to UA_PLAYER,
            "Accept" to "*/*",
            "Accept-Encoding" to "gzip",
            "Cache-Control" to "no-cache"
        )
        return openGetStream(url, headers, 10_000, 25_000) { rawStream ->
            parseM3uStream(LimitedInputStream(rawStream, MAX_M3U_BYTES), dedicatedItaly)
        } ?: emptyList()
    }

    private fun parseM3uStream(input: InputStream, dedicatedItaly: Boolean): List<Channel> {
        val explicitOut = ArrayList<Channel>()
        val genericOut = ArrayList<Channel>()
        var sawForeign = false

        var name = ""
        var group = ""
        var logo = ""
        var ua = ""
        var ref = ""
        var origin = ""
        var linesRead = 0

        BufferedReader(InputStreamReader(input, Charsets.UTF_8), 16 * 1024).use { br ->
            while (linesRead < MAX_M3U_LINES) {
                val raw = br.readLine() ?: break
                linesRead++
                val l = raw.trim().removePrefix("\uFEFF")
                if (l.isEmpty()) continue
                if (l.startsWith("#EXTINF", ignoreCase = true)) {
                    name = if (l.contains(',')) l.substringAfterLast(',').trim() else ""
                    group = groupRe.find(l)?.groupValues?.get(1)?.trim() ?: ""
                    logo = logoRe.find(l)?.groupValues?.get(1)?.trim() ?: ""
                    ua = ""
                    ref = ""
                    origin = ""
                } else if (l.startsWith("#EXTGRP:", ignoreCase = true)) {
                    val g = l.substringAfter(':').trim()
                    if (g.isNotEmpty() && group.isEmpty()) group = g
                } else if (l.startsWith("#EXTVLCOPT:", ignoreCase = true)) {
                    val opt = l.substringAfter(':')
                    val v = opt.substringAfter('=', "").trim().removeSurrounding("\"")
                    when (opt.substringBefore('=').trim().lowercase(Locale.ROOT)) {
                        "http-user-agent" -> ua = v
                        "http-referrer", "http-referer" -> ref = v
                        "http-header" -> {
                            val hk = v.substringBefore(':').trim()
                            val hv = v.substringAfter(':', "").trim()
                            if (hk.equals("origin", ignoreCase = true) && hv.isNotEmpty()) origin = hv
                        }
                    }
                } else if (!l.startsWith("#")) {
                    val rawUrl = l
                    val curName = name
                    val curGroup = group
                    val curLogo = logo
                    val curUa = ua
                    val curRef = ref
                    val curOrigin = origin
                    name = ""; group = ""; logo = ""; ua = ""; ref = ""; origin = ""

                    if (!rawUrl.startsWith("http://", true) && !rawUrl.startsWith("https://", true)) continue
                    if (isVodUrl(rawUrl)) continue
                    if (curName.isEmpty() || isAdult(curName) || isAdult(curGroup) || isSeparatorChannel(curName)) {
                        continue
                    }

                    val groupIsIt = isExplicitItalianCat(curGroup)
                    val groupIsFor = !groupIsIt && isExplicitForeign(curGroup)
                    if (groupIsFor) {
                        sawForeign = true
                        continue
                    }
                    val isIt = groupIsIt || isExplicitItalianName(curName)
                    val isFor = !isIt && isExplicitForeign(curName)
                    if (isFor) {
                        sawForeign = true
                        continue
                    }
                    if (!isIt && !dedicatedItaly) continue
                    if (isIt && explicitOut.size >= MAX_CHANNELS_PER_SERVER) continue
                    if (!isIt && genericOut.size >= MAX_CHANNELS_PER_SERVER) continue

                    var playUrl = rawUrl
                    if ((curUa.isNotEmpty() || curRef.isNotEmpty() || curOrigin.isNotEmpty()) && !playUrl.contains('|')) {
                        val parts = ArrayList<String>(3)
                        if (curUa.isNotEmpty()) parts.add("User-Agent=" + URLEncoder.encode(curUa, "UTF-8"))
                        if (curRef.isNotEmpty()) parts.add("Referer=" + URLEncoder.encode(curRef, "UTF-8"))
                        if (curOrigin.isNotEmpty()) parts.add("Origin=" + URLEncoder.encode(curOrigin, "UTF-8"))
                        playUrl = "$playUrl|${parts.joinToString("&")}"
                    }

                    val cleaned = cleanChannelName(curName)
                    if (cleaned.isEmpty()) continue
                    val ch = Categorizer.build(cleaned, cleanCategoryLabel(curGroup), curLogo, playUrl, sourceRank = SOURCE_RANK)
                    if (isIt) explicitOut.add(ch) else genericOut.add(ch)
                }
            }
        }

        return if (explicitOut.isNotEmpty() && sawForeign) explicitOut
        else if (dedicatedItaly && !sawForeign) explicitOut + genericOut
        else explicitOut
    }

    // ---------- 5) Filtri italiani e pulizia nomi ----------

    private fun isAdult(s: String): Boolean =
        s.isNotEmpty() && ("\uD83D\uDD1E" in s || adultRe.containsMatchIn(normalizeForMatch(s)))

    private fun isVodUrl(url: String): Boolean {
        val clean = url.substringBefore('|').substringBefore('?').lowercase(Locale.ROOT)
        return "/movie/" in clean || "/series/" in clean || vodExtRe.containsMatchIn(clean)
    }

    private fun isSeparatorChannel(name: String): Boolean {
        val t = name.trim()
        if (t.count { it.isLetterOrDigit() } < 2) return true
        return separatorRe.containsMatchIn(t) || wrapDecorRe.matches(t)
    }

    private fun isExplicitForeign(s: String): Boolean {
        if (s.isBlank()) return false
        if (hasOtherRegionFlag(s) && FLAG_ITALY !in s) return true
        val norm = normalizeForMatch(s)
        return foreignPrefixRe.containsMatchIn(norm) || foreignWordRe.containsMatchIn(norm)
    }

    private fun isExplicitItalianCat(name: String): Boolean {
        if (name.isBlank()) return false
        if (FLAG_ITALY in name) return true
        val norm = normalizeForMatch(name)
        if (foreignPrefixRe.containsMatchIn(norm)) return false
        if (explicitItalyCatWordRe.containsMatchIn(norm)) return true
        if (explicitItalyCatPrefixRe.containsMatchIn(norm)) return true
        if (explicitItalyCatSpacePrefixRe.containsMatchIn(norm)) return true
        if (explicitItalyCatDelimRe.containsMatchIn(norm)) return true
        if (explicitItalyCatSuffixRe.containsMatchIn(norm)) return true
        return !isExplicitForeign(name) && italianBrandCatRe.containsMatchIn(norm)
    }

    private fun isExplicitItalianName(name: String): Boolean {
        if (name.isBlank()) return false
        if (FLAG_ITALY in name) return true
        val norm = normalizeForMatch(name)
        if (foreignPrefixRe.containsMatchIn(norm)) return false
        if (explicitItalyCatPrefixRe.containsMatchIn(norm)) return true
        if (explicitItalyCatDelimRe.containsMatchIn(norm)) return true
        if (explicitItalyCatSuffixRe.containsMatchIn(norm)) return true
        return !isExplicitForeign(name) && italianChannelNameRe.containsMatchIn(norm)
    }

    private fun selectItalianCategories(cats: List<XtreamCat>, dedicatedItalyServer: Boolean): List<XtreamCat> {
        val nonAdult = cats.filter { !isAdult(it.name) }
        if (nonAdult.isEmpty()) return emptyList()
        val explicitIt = nonAdult.filter { isExplicitItalianCat(it.name) }
        if (explicitIt.isNotEmpty()) return explicitIt
        if (!dedicatedItalyServer) return emptyList()
        // Server dedicato 🇮🇹 senza prefissi paese (es. "Generali", "Sport", "Cinema"): tiene tutte le categorie non estere
        val hasForeignCats = nonAdult.any { isExplicitForeign(it.name) }
        return if (!hasForeignCats) nonAdult else emptyList()
    }

    private fun cleanChannelName(raw: String): String {
        var s = raw.replace(FLAG_ITALY, " ").trim()
        s = leadingDecorRe.replace(s, "")
        s = trailingDecorRe.replace(s, "")
        s = prefixItSepRe.replace(s, "")
        s = prefixItSpaceRe.replace(s, "")
        if (!s.startsWith("BBC", ignoreCase = true)) {
            s = trailingItRe.replace(s, "").trim()
        }
        s = skyCalcioNumRe.replace(s) { m ->
            val n = m.groupValues[1]
            "Sky Sport " + if (n.length == 1) "25$n" else n
        }
        if (skyCalcioPlainRe.matches(s)) {
            s = "Sky Sport Calcio"
        }
        s = leadingDecorRe.replace(s, "")
        s = trailingDecorRe.replace(s, "")
        return multiSpaceRe.replace(s, " ").trim()
    }

    private fun cleanCategoryLabel(raw: String): String {
        var s = raw.replace(FLAG_ITALY, " ").trim()
        s = prefixItSepRe.replace(s, "")
        s = prefixItSpaceRe.replace(s, "")
        s = leadingDecorRe.replace(s, "")
        s = trailingDecorRe.replace(s, "")
        return multiSpaceRe.replace(s, " ").trim()
    }

    private fun mergeKey(name: String): String {
        val shifted = plusShiftRe.replace(name) { " plus${it.groupValues[1]} " }
        val tokens = nonAlnumRe.replace(FixtureParsers.fold(shifted), " ").trim().split(' ')
            .filter { it.isNotEmpty() && it !in qualityTok }
            .flatMap { w -> tokRe.findAll(w).map { it.value }.toList() }
            .filter { it.isNotEmpty() }
            .map { numWords[it] ?: it }
        val compact = tokens.joinToString("")
        return if (compact == "20mediaset") "20" else compact
    }

    // ---------- 6) Cache su disco ----------

    @Synchronized
    private fun loadCache(cacheDir: File) {
        if (memCatalog != null && memServers != null) return
        val f = File(cacheDir, CACHE_FILE)
        if (!f.exists()) return
        try {
            val root = JSONObject(f.readText(Charsets.UTF_8))
            val sArr = root.optJSONArray("servers") ?: JSONArray()
            val servers = ArrayList<ServerInfo>(sArr.length())
            for (i in 0 until sArr.length()) {
                val o = sArr.optJSONObject(i) ?: continue
                val u = o.optString("u", "")
                if (u.isEmpty()) continue
                servers.add(
                    ServerInfo(
                        index = o.optInt("i", i + 1),
                        name = o.optString("n", "Server ${i + 1}"),
                        url = u,
                        flags = o.optString("f", FLAG_ITALY),
                        primaryItaly = o.optBoolean("p", true),
                        dedicatedItaly = o.optBoolean("d", true),
                        working = o.optBoolean("ok", false),
                        channelCount = o.optInt("cnt", 0)
                    )
                )
            }
            val cArr = root.optJSONArray("channels") ?: JSONArray()
            val channels = ArrayList<Channel>(cArr.length())
            for (i in 0 until cArr.length()) {
                val o = cArr.optJSONObject(i) ?: continue
                val n = o.optString("n", "")
                val u = o.optString("u", "")
                if (n.isEmpty() || u.isEmpty()) continue
                val lg = o.optJSONArray("l") ?: JSONArray()
                val fb = o.optJSONArray("fb") ?: JSONArray()
                channels.add(
                    Channel(
                        name = n,
                        rawName = o.optString("rn", n),
                        quality = o.optString("q", ""),
                        category = o.optString("c", Categorizer.ALTRI),
                        url = u,
                        logos = List(lg.length()) { lg.optString(it, "") }.filter { it.isNotEmpty() },
                        fallbacks = List(fb.length()) { fb.optString(it, "") }.filter { it.isNotEmpty() },
                        sourceRank = o.optInt("sr", SOURCE_RANK)
                    )
                )
            }
            memServers = servers
            memCatalog = channels
            val okCount = servers.count { it.working }
            if (servers.isNotEmpty() || channels.isNotEmpty()) {
                diag = "$okCount/${servers.size} playlist italiane (cache) · ${channels.size} canali"
            }
        } catch (_: Exception) {
        }
    }

    private fun saveCache(cacheDir: File, channels: List<Channel>, servers: List<ServerInfo>, version: String) {
        try {
            val sArr = JSONArray()
            for (s in servers) {
                sArr.put(
                    JSONObject()
                        .put("i", s.index)
                        .put("n", s.name)
                        .put("u", s.url)
                        .put("f", s.flags)
                        .put("p", s.primaryItaly)
                        .put("d", s.dedicatedItaly)
                        .put("ok", s.working)
                        .put("cnt", s.channelCount)
                )
            }
            val cArr = JSONArray()
            for (ch in channels) {
                cArr.put(
                    JSONObject()
                        .put("n", ch.name)
                        .put("rn", ch.rawName)
                        .put("q", ch.quality)
                        .put("c", ch.category)
                        .put("u", ch.url)
                        .put("sr", ch.sourceRank)
                        .put("l", JSONArray(ch.logos))
                        .put("fb", JSONArray(ch.fallbacks))
                )
            }
            val root = JSONObject()
                .put("fetchedAt", System.currentTimeMillis())
                .put("serversVersion", version)
                .put("servers", sArr)
                .put("channels", cArr)
            File(cacheDir, CACHE_FILE).writeText(root.toString(), Charsets.UTF_8)
        } catch (_: Exception) {
        }
    }

    // ---------- 7) Utilità HTTP / URL / Stream ----------

    private fun encodeSegment(s: String): String =
        URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    private fun encodeQuery(s: String): String =
        URLEncoder.encode(s, "UTF-8")

    private fun buildPlayerApiUrl(creds: XtreamCreds, action: String, extra: Map<String, String>): String {
        val sb = StringBuilder(creds.baseUrl)
            .append("/player_api.php?username=").append(encodeQuery(creds.username))
            .append("&password=").append(encodeQuery(creds.password))
        if (action.isNotBlank()) {
            sb.append("&action=").append(encodeQuery(action))
        }
        for ((k, v) in extra) {
            if (v.isNotBlank()) {
                sb.append('&').append(encodeQuery(k)).append('=').append(encodeQuery(v))
            }
        }
        return sb.toString()
    }

    private fun withXtreamM3uFormat(url: String, type: String, output: String): String {
        fun setParam(u: String, key: String, v: String): String {
            val re = Regex("([?&])$key=[^&]*", RegexOption.IGNORE_CASE)
            return if (re.containsMatchIn(u)) re.replace(u) { it.groupValues[1] + "$key=$v" }
            else u + (if (u.contains('?')) "&" else "?") + "$key=$v"
        }
        return setParam(setParam(url, "type", type), "output", output)
    }

    private fun readScalarString(reader: JsonReader): String = when (reader.peek()) {
        JsonToken.STRING, JsonToken.NUMBER -> reader.nextString().trim()
        JsonToken.BOOLEAN -> reader.nextBoolean().toString()
        JsonToken.NULL -> {
            reader.nextNull()
            ""
        }
        else -> {
            reader.skipValue()
            ""
        }
    }

    private fun openDecodedStream(conn: HttpURLConnection): InputStream {
        val raw = conn.inputStream
        val enc = conn.contentEncoding ?: ""
        return if (enc.contains("gzip", ignoreCase = true)) GZIPInputStream(raw) else raw
    }

    private fun httpGetText(url: String, headers: Map<String, String>, connectMs: Int, readMs: Int): String? =
        openGetStream(url, headers, connectMs, readMs) { stream ->
            BufferedReader(InputStreamReader(stream, Charsets.UTF_8), 8192).use { it.readText() }
        }

    private fun <T> openGetStream(
        url: String,
        headers: Map<String, String>,
        connectMs: Int,
        readMs: Int,
        consumer: (InputStream) -> T
    ): T? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = connectMs
                readTimeout = readMs
                useCaches = false
                instanceFollowRedirects = true
                headers.forEach { (k, v) -> setRequestProperty(k, v) }
            }
            if (conn.responseCode !in 200..299) null
            else openDecodedStream(conn).use(consumer)
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun postXtreamCacheText(
        creds: XtreamCreds,
        action: String,
        extra: Map<String, String>,
        connectMs: Int,
        readMs: Int
    ): String? = openXtreamCacheStream(creds, action, extra, connectMs, readMs) { stream ->
        BufferedReader(InputStreamReader(stream, Charsets.UTF_8), 8192).use { it.readText() }
    }

    private fun <T> openXtreamCacheStream(
        creds: XtreamCreds,
        action: String,
        extra: Map<String, String>,
        connectMs: Int,
        readMs: Int,
        consumer: (InputStream) -> T
    ): T? {
        var conn: HttpURLConnection? = null
        return try {
            val payload = JSONObject()
                .put("base", creds.baseUrl)
                .put("username", creds.username)
                .put("password", creds.password)
                .put("action", action)
            for ((k, v) in extra) {
                if (v.isNotBlank()) payload.put(k, v)
            }
            val bytes = payload.toString().toByteArray(Charsets.UTF_8)
            conn = (URL(XTREAM_CACHE_URL).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = connectMs
                readTimeout = readMs
                useCaches = false
                instanceFollowRedirects = true
                doOutput = true
                setRequestProperty("Accept", "application/json,text/plain,*/*")
                setRequestProperty("Accept-Encoding", "gzip")
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                setRequestProperty("Cache-Control", "no-cache")
                setRequestProperty("Pragma", "no-cache")
                setRequestProperty("User-Agent", UA_ANDROID)
                setFixedLengthStreamingMode(bytes.size)
            }
            conn.outputStream.use { it.write(bytes) }
            if (conn.responseCode !in 200..299) null
            else openDecodedStream(conn).use(consumer)
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    /** Limita i byte letti da una playlist M3U remota per impedire OOM su liste globali enormi. */
    private class LimitedInputStream(input: InputStream, private val maxBytes: Long) : FilterInputStream(input) {
        private var readSoFar = 0L

        override fun read(): Int {
            if (readSoFar >= maxBytes) return -1
            val b = super.read()
            if (b != -1) readSoFar++
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (readSoFar >= maxBytes) return -1
            val allowed = minOf(len.toLong(), maxBytes - readSoFar).toInt()
            val n = super.read(b, off, allowed)
            if (n > 0) readSoFar += n
            return n
        }
    }
}
