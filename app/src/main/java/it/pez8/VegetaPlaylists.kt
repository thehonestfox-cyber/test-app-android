package it.pez8

import android.os.SystemClock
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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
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
 *     il risultato su disco (`vegeta_it_v3.json`) per un avvio istantaneo.
 */
object VegetaPlaylists {
    private const val TAG = "VegetaPlaylists"
    private const val CACHE_FILE = "vegeta_it_v4.json"
    private const val REFRESH_MS = 15 * 60_000L
    private const val SOURCE_RANK = 2

    private const val BOOTSTRAP_BASE = "http://vegetatvoficial.duckdns.org"
    private val BOOTSTRAP_BASES = listOf(
        "http://vegetatvoficial.duckdns.org",
        "https://vegetatvoficial.duckdns.org"
    )
    // Usiamo esclusivamente il versionCode reale dell'ultima release ufficiale di Vegeta TV (28 = v11.8)
    // e, quando esce una nuova release ufficiale, ci allineiamo automaticamente all'esatto
    // `latest_version_code` dichiarato dal server (identico al 100% ad un client ufficiale aggiornato,
    // senza mai inviare codici anomali come 999 o 9999 nei log del server).
    private const val DEFAULT_VERSION_CODE = 28 // Vegeta TV v11.8
    private const val MAX_SANE_VERSION_CODE = 200 // Ignora vecchie cache se contenevano 999
    @Volatile private var activeBootstrapBase = BOOTSTRAP_BASE
    @Volatile private var activeVersionCode = DEFAULT_VERSION_CODE

    private const val UA_ANDROID = "VegetaTV-Android/1.0"
    private const val UA_XTREAM_DIRECT = "Mozilla/5.0 (compatible; VegetaTVCache/2.0)"
    private const val UA_PLAYER = "Mozilla/5.0 (Android TV; VegetaTV/1.0)"

    private const val MAX_WORKING_SERVERS = 64
    private const val MIN_FAST_SERVERS = 64
    private const val MAX_CONCURRENT_SERVERS = 12
    private const val MAX_PARALLEL_CAT_FALLBACK = 20
    private const val MAX_CHANNELS_PER_SERVER = 5000
    private const val MAX_M3U_BYTES = 18L * 1024L * 1024L
    private const val MAX_M3U_LINES = 250_000
    private const val MAX_BROWSE_CHANNELS = 100_000
    private const val MAX_BROWSE_M3U_BYTES = 96L * 1024L * 1024L
    private const val MAX_BROWSE_M3U_LINES = 600_000

    // Budget per scansionare in parallelo i server con regione Italia, per Eventi
    private const val REFRESH_BUDGET_MS = 26_000L
    private const val FAST_EXIT_MS = 26_000L
    private const val SINGLE_SERVER_EXIT_MS = 26_000L
    private const val SERVER_DEADLINE_MS = 13_000L
    private const val BOOT_CONNECT_MS = 4_000
    private const val BOOT_READ_MS = 7_000
    private const val API_CONNECT_MS = 3_500
    private const val API_READ_MS = 6_500
    private const val STREAMS_READ_MS = 9_500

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
        val channelCount: Int = 0,
        val activeCons: Int = -1,
        val maxCons: Int = -1
    ) {
        /** Posti liberi stimati: Int.MAX_VALUE se illimitate (maxCons == 0), -1 se sconosciuti. */
        val freeSlots: Int
            get() = when {
                maxCons == 0 -> Int.MAX_VALUE
                maxCons > 0 && activeCons >= 0 -> (maxCons - activeCons).coerceAtLeast(0)
                maxCons > 0 -> maxCons
                else -> -1
            }
    }

    private data class ServerFetchResult(
        val index: Int,
        val channels: List<Channel>,
        val activeCons: Int = -1,
        val maxCons: Int = -1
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
    private val activeConns = ConcurrentHashMap.newKeySet<HttpURLConnection>()
    @Volatile private var memCatalog: List<Channel>? = null
    @Volatile private var memIndexByMergeKey: Map<String, Channel>? = null
    @Volatile private var memIndexSource: List<Channel>? = null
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
        """^\s*[\[\(|•●▪►▸★☆<>«»✦✧❖◈▶▷=\-_]*\s*(it|ita)\s*([|:\-/\[\]()•●▪►▸★☆<>«»✦✧❖◈▶▷_]|$)""",
        RegexOption.IGNORE_CASE
    )
    private val explicitItalyCatSpacePrefixRe = Regex(
        """^\s*[\[\(|•●▪►▸★☆<>«»✦✧❖◈▶▷=\-_]*\s*(it|ita)\s+\S+""",
        RegexOption.IGNORE_CASE
    )
    private val explicitItalyCatDelimRe = Regex(
        """([|:\-/\[\]()•●▪►▸★☆<>«»✦✧❖◈▶▷_])\s*(it|ita)\s*([|:\-/\[\]()•●▪►▸★☆<>«»✦✧❖◈▶▷_]|$)""",
        RegexOption.IGNORE_CASE
    )
    private val explicitItalyCatSuffixRe = Regex("""[\s|:\-_\[\]()]+(it|ita)\s*$""", RegexOption.IGNORE_CASE)
    private val italianBrandCatRe = Regex(
        """\b(rai|mediaset|mediaset infinity|infinity ?\+|infinity plus|tivusat|tivu sat|digitale terrestre|dtt italia|sky italia|sky calcio|sky sport italia|sky primafila|prima fila|primafila|dazn italia|zona dazn|serie a|lega serie a|serie b|serie bkt|serie c|lega pro|sportitalia|canali italiani|tv italiana|prime video it|amazon prime it)\b""",
        RegexOption.IGNORE_CASE
    )

    private val foreignPrefixRe = Regex(
        """^\s*[\[\(|•●▪►▸★☆\-]*\s*(fr|es|esp|de|ger|at|ch|uk|gb|us|usa|ca|pt|br|lat|mx|ar|tr|pl|ro|al|alb|nl|be|gr|ru|ua|bg|rs|hr|ba|mk|si|cz|sk|hu|se|no|dk|fi|ie|in|pk|af|au|nz|jp|kr|cn|il|ir|ku|vn|th|ph|id|my)\s*[|:\-/\[\]()•●▪►▸★☆]""",
        RegexOption.IGNORE_CASE
    )
    private val foreignWordRe = Regex(
        """\b(france|french|francais|espana|spain|espanol|germany|deutsch|deutschland|austria|osterreich|suisse|schweiz|united kingdom|uk sport|sky sports|bt sport|tnt sports|premier sports|bundesliga|laliga|la liga|ligue 1|dazn bar de|dazn de|dazn es|dazn pt|dazn jp|usa|america|canada|portugal|brazil|brasil|latino|mexico|arabic|arabia|turkey|turkiye|poland|polska|romania|albania|netherlands|dutch|belgium|belgique|greece|greek|russia|russian|ukraine|bulgaria|serbia|croatia|ex[\-\s]?yu|exyu|bosnia|slovakia|czech|hungary|sweden|norway|denmark|finland|india|pakistan|africa|australia|kurdish|israel|iran|bein|supersport|canal\+|movistar|eleventh|sport tv pt)\b""",
        RegexOption.IGNORE_CASE
    )

    private val italianChannelNameRe = Regex(
        """\b(rai ?[1-5]|rai ?(news|sport|movie|premium|storia|scuola|gulp|yoyo|play|4k)|canale ?5|italia ?1|italia ?2|rete ?4|la ?7d?|la ?5|tv ?8|20 ?mediaset|mediaset ?(infinity|extra|italia)|infinity ?\+|infinity ?(plus|live|sport)|prime ?video ?it|amazon ?prime ?it|iris|cine ?34|focus|top ?crime|giallo|dmax|real ?time|nove|cielo|sportitalia|solo ?calcio|super ?tennis|sky ?sport ?(uno|calcio|arena|max|tennis|basket|motogp|f1|golf|24|4k|25\d)|sky ?cinema ?(uno|due|collection|family|action|suspense|romance|drama|comedy)|sky ?uno|sky ?tg ?24|sky ?arte|sky ?serie|sky ?investigation|sky ?documentaries|sky ?nature|sky ?crime|sky ?calcio|primafila|prima fila|zona ?dazn|dazn ?(italia|serie ?a|serie ?b|1|2|zona)|serie ?a ?tim|serie ?a ?enilive|serie ?bkt|motor ?trend|tgcom ?24|tv ?2000|canale ?italia|twenty ?seven|boing|cartoonito|k2|frisbee|super!|rtl ?102|radiofreccia|radio ?italia ?tv|telelombardia|top ?calcio ?24|7 ?gold)\b""",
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

    /** Restituisce tutti i server rilevati (memoria -> disco), senza rete. */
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

    /** Versione O(1) solo da RAM (sicura sul thread UI, mai bloccata da `loadCache` `@Synchronized` durante un refresh!). */
    fun fastFallbacksForName(channelName: String): List<String> {
        val list = memCatalog ?: return emptyList()
        val target = mergeKey(channelName)
        if (target.isEmpty()) return emptyList()
        var idx = memIndexByMergeKey
        if (idx == null || memIndexSource !== list) {
            val built = HashMap<String, Channel>(list.size * 2)
            for (c in list) {
                val k = mergeKey(c.name)
                if (k.isNotEmpty() && !built.containsKey(k)) built[k] = c
            }
            memIndexByMergeKey = built
            memIndexSource = list
            idx = built
        }
        val ch = idx[target] ?: return emptyList()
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
            val startedMono = SystemClock.elapsedRealtime()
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
                if (allServers.isNotEmpty()) {
                    memServers = allServers
                    saveCache(cacheDir, prev, allServers, payload.serversVersion)
                }
                diag = "Nessuna playlist italiana trovata su Vegeta TV (${allServers.size} server totali)"
                Log.d(TAG, diag)
                return prev
            }

            val globalDeadline = startedMono + REFRESH_BUDGET_MS
            val resultsByIdx = HashMap<Int, ServerFetchResult>()
            val collected = ArrayList<Channel>()
            var workingCount = 0

            // Lancia fino a MAX_CONCURRENT_SERVERS server italiani in parallelo e raccoglie subito i più veloci
            var cursor = 0
            while (cursor < italianServers.size && workingCount < MAX_WORKING_SERVERS) {
                val remGlobal = globalDeadline - SystemClock.elapsedRealtime()
                if (remGlobal < 1_200L) break
                val end = minOf(cursor + MAX_CONCURRENT_SERVERS, italianServers.size)
                val wave = italianServers.subList(cursor, end)
                cursor = end

                val pool = Executors.newFixedThreadPool(wave.size)
                val ecs = ExecutorCompletionService<ServerFetchResult>(pool)
                val futures = ArrayList<Future<ServerFetchResult>>(wave.size)
                val waveDeadline = minOf(globalDeadline, SystemClock.elapsedRealtime() + SERVER_DEADLINE_MS)
                for (srv in wave) {
                    futures.add(ecs.submit(Callable {
                        fetchServerChannels(srv, waveDeadline)
                    }))
                }

                var completed = 0
                while (completed < wave.size) {
                    val elapsed = SystemClock.elapsedRealtime() - startedMono
                    if (workingCount >= MAX_WORKING_SERVERS) break
                    if (workingCount >= MIN_FAST_SERVERS && elapsed >= FAST_EXIT_MS) break
                    if (workingCount >= 1 && elapsed >= SINGLE_SERVER_EXIT_MS) break

                    val waitMs = minOf(
                        globalDeadline - SystemClock.elapsedRealtime(),
                        waveDeadline - SystemClock.elapsedRealtime(),
                        if (workingCount >= MIN_FAST_SERVERS) (FAST_EXIT_MS - elapsed).coerceAtLeast(150L)
                        else if (workingCount >= 1) (SINGLE_SERVER_EXIT_MS - elapsed).coerceAtLeast(150L)
                        else 2_000L
                    )
                    if (waitMs <= 0L) break

                    val done = try {
                        ecs.poll(waitMs, TimeUnit.MILLISECONDS)
                    } catch (_: InterruptedException) {
                        break
                    } ?: continue

                    completed++
                    val res = try { done.get() } catch (_: Exception) { null } ?: continue
                    resultsByIdx[res.index] = res
                    if (res.channels.isNotEmpty()) {
                        workingCount++
                        collected.addAll(res.channels)
                        // Pubblicazione immediata in memoria al primo server pronto: Eventi/Completa partono subito
                        if (workingCount == 1) {
                            memCatalog = MandraStreams.mergeChannels(collected)
                        }
                    }
                }

                // Interrompe subito eventuali server lenti/morti ancora in corso
                for (f in futures) {
                    if (!f.isDone) f.cancel(true)
                }
                pool.shutdownNow()
                abortActiveConnections()

                val elapsedAfterWave = SystemClock.elapsedRealtime() - startedMono
                if (workingCount >= MIN_FAST_SERVERS && elapsedAfterWave >= FAST_EXIT_MS) break
                if (workingCount >= 1 && elapsedAfterWave >= SINGLE_SERVER_EXIT_MS) break
            }

            // Se ci sono server italiani che non hanno fatto in tempo a scaricare l'intero catalogo canali,
            // interroga comunque in 2s `player_api.php` per leggere `active_cons / max_connections` così l'utente
            // vede il conteggio connessioni completo su TUTTE le playlist in Impostazioni › Playlist!
            val unprobed = italianServers.filter { it.index !in resultsByIdx }
            val extraConnByIdx = HashMap<Int, Pair<Int, Int>>()
            if (unprobed.isNotEmpty()) {
                val probePool = Executors.newFixedThreadPool(minOf(unprobed.size, 8))
                val probeDead = SystemClock.elapsedRealtime() + 2_500L
                try {
                    val futs = unprobed.map { srv ->
                        srv.index to probePool.submit(Callable {
                            val creds = parseXtreamCreds(srv.url)
                            if (creds != null) fetchXtreamAccountInfo(creds, probeDead) else (-1 to -1)
                        })
                    }
                    for ((idx, f) in futs) {
                        val rem = (probeDead - SystemClock.elapsedRealtime()).coerceAtLeast(50L)
                        try {
                            extraConnByIdx[idx] = f.get(rem, TimeUnit.MILLISECONDS)
                        } catch (_: Exception) {
                            f.cancel(true)
                        }
                    }
                } finally {
                    probePool.shutdownNow()
                }
            }

            // Ordina i server mettendo SEMPRE IN CIMA quelli con più posti liberi reali (`freeSlots` es. ∞ / 250 / 100)
            // e in fondo quelli da max_connections=1 o già pieni (`activeCons >= maxCons`)!
            val updatedServers = italianServers.map { srv ->
                val res = resultsByIdx[srv.index]
                val extraConn = extraConnByIdx[srv.index]
                when {
                    res != null -> {
                        srv.copy(
                            working = res.channels.isNotEmpty(),
                            channelCount = res.channels.size,
                            activeCons = res.activeCons,
                            maxCons = res.maxCons
                        )
                    }
                    extraConn != null && extraConn.second >= 0 -> srv.copy(
                        activeCons = extraConn.first,
                        maxCons = extraConn.second
                    )
                    else -> srv
                }
            }.sortedWith(
                compareByDescending<ServerInfo> { it.working }
                    .thenByDescending { srv ->
                        when {
                            srv.freeSlots == Int.MAX_VALUE -> 1_000_000
                            srv.freeSlots >= 20 -> srv.freeSlots
                            srv.freeSlots == -1 -> 15 // sconosciuto: prima dei singoli/pieni
                            srv.freeSlots >= 2 -> srv.freeSlots
                            srv.freeSlots == 1 && srv.maxCons == 1 -> -10 // linea singola max_conn=1
                            else -> -100 // 0 libere (PIENO)
                        }
                    }
                    .thenBy { it.index }
            )

            // Ricostruisce `collected` nell'ordine di capienza dei server (così url primario e primi fallback
            // di ogni canale puntano SEMPRE ai server multi-connessione e MAI a primark/max_conn=1 pieno!)
            val orderedCollected = ArrayList<Channel>(collected.size)
            for (srv in updatedServers) {
                val res = resultsByIdx[srv.index] ?: continue
                if (res.channels.isEmpty()) continue
                val penaltyRank = when {
                    srv.maxCons > 0 && srv.activeCons >= srv.maxCons -> SOURCE_RANK + 2 // PIENO -> ultimo
                    srv.maxCons == 1 -> SOURCE_RANK + 1 // max_connections=1 -> dopo i multi-connessione
                    else -> SOURCE_RANK
                }
                if (penaltyRank == SOURCE_RANK) {
                    orderedCollected.addAll(res.channels)
                } else {
                    res.channels.mapTo(orderedCollected) { it.copy(sourceRank = penaltyRank) }
                }
            }

            val totalMs = SystemClock.elapsedRealtime() - startedMono
            Log.d(
                TAG,
                "Vegeta TV (${totalMs}ms): ${allServers.size} server totali, ${italianServers.size} italiani, " +
                    "$workingCount attivi, ${collected.size} canali grezzi"
            )

            // Il catalogo Eventi resta italiano; Completa riceve anche i server di altre regioni.
            val italianByIndex = updatedServers.associateBy { it.index }
            val directory = allServers.map { italianByIndex[it.index] ?: it }
            if (collected.isEmpty()) {
                val prev = cached(cacheDir)
                memServers = directory
                diag = if (prev.isNotEmpty()) {
                    "${italianServers.size} playlist italiane rilevate · 0 attive ora (uso cache: ${prev.size} canali)"
                } else {
                    "${italianServers.size} playlist italiane rilevate · nessun canale disponibile ora"
                }
                saveCache(cacheDir, prev, directory, payload.serversVersion)
                return prev
            }

            val merged = MandraStreams.mergeChannels(orderedCollected.ifEmpty { collected })
            memCatalog = merged
            memServers = directory
            memFetchedAt = System.currentTimeMillis()
            diag = "$workingCount/${updatedServers.size} server Vegeta TV con canali italiani · ${merged.size} canali"
            saveCache(cacheDir, merged, directory, payload.serversVersion)
            return merged
        }
    }

    private fun abortActiveConnections() {
        val it = activeConns.iterator()
        while (it.hasNext()) {
            val c = it.next()
            it.remove()
            try { c.disconnect() } catch (_: Exception) {}
        }
    }

    // ---------- 1) Bootstrap Vegeta TV (replica fedele di Lf52, compatibile con HTTP 426 / force_update) ----------

    private fun fetchBootstrap(): BootstrapPayload? {
        for (base in BOOTSTRAP_BASES) {
            fetchBootstrapFromBase(base)?.let {
                activeBootstrapBase = base
                return it
            }
        }
        return null
    }

    private fun fetchBootstrapFromBase(base: String): BootstrapPayload? {
        val startVer = activeVersionCode
        val first = fetchBootstrapOnce(base, startVer) ?: return null
        val serverLatest = maxOf(
            first.optInt("latest_version_code", 0),
            first.optInt("minimum_version_code", 0)
        )
        if (serverLatest in (startVer + 1)..MAX_SANE_VERSION_CODE) {
            activeVersionCode = serverLatest
        }

        extractBootstrapServers(base, first, activeVersionCode)?.let { return it }

        // Se Vegeta TV rilascia un nuovo aggiornamento (HTTP 426 force_update), il server ci comunica
        // l'esatto `latest_version_code` della nuova release ufficiale: ci allineiamo a quel preciso numero
        // (esattamente come un utente che ha appena aggiornato l'APK ufficiale). Se per qualche motivo i campi
        // non fossero presenti, proviamo solo +1 / +2 incrementali realistici, mai numeri anomali.
        val candidates = LinkedHashSet<Int>()
        if (serverLatest in 1..MAX_SANE_VERSION_CODE && serverLatest != startVer) {
            candidates.add(serverLatest)
        } else {
            candidates.add(startVer + 1)
            candidates.add(startVer + 2)
        }

        for (candVer in candidates) {
            val resp = fetchBootstrapOnce(base, candVer) ?: continue
            val respLatest = maxOf(
                resp.optInt("latest_version_code", 0),
                resp.optInt("minimum_version_code", 0)
            )
            val resolvedVer = if (respLatest in (candVer + 1)..MAX_SANE_VERSION_CODE) respLatest else candVer
            extractBootstrapServers(base, resp, resolvedVer)?.let {
                activeVersionCode = resolvedVer
                return it
            }
            if (respLatest in (candVer + 1)..MAX_SANE_VERSION_CODE && respLatest !in candidates) {
                val resp2 = fetchBootstrapOnce(base, respLatest)
                if (resp2 != null) {
                    extractBootstrapServers(base, resp2, respLatest)?.let {
                        activeVersionCode = respLatest
                        return it
                    }
                }
            }
        }
        return null
    }

    private fun extractBootstrapServers(base: String, json: JSONObject, versionCode: Int): BootstrapPayload? {
        val version = json.optString("servers_version", "").trim()
        val text = json.optString("servers_text", "")
        if (text.isNotBlank()) return BootstrapPayload(text, version)
        val url = json.optString("servers_url", "").trim()
        if (url.isNotBlank()) {
            fetchServersUrl(base, url, versionCode)?.let { return BootstrapPayload(it, version) }
        }
        return null
    }

    /**
     * Replica fedele di `Lf52.v`: legge SIA `inputStream` (200..299) SIA `errorStream` (es. HTTP 426
     * Upgrade Required quando Vegeta TV rilascia una nuova versione come la 11.8!), così possiamo
     * leggere `minimum_version_code` / `latest_version_code` e rinegoziare istantaneamente.
     */
    private fun fetchBootstrapOnce(base: String, versionCode: Int): JSONObject? {
        val url = "$base/bootstrap.php?v=${System.currentTimeMillis()}"
        var conn: HttpURLConnection? = null
        val body = try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = BOOT_CONNECT_MS
                readTimeout = BOOT_READ_MS
                useCaches = false
                instanceFollowRedirects = true
                setRequestProperty("X-Vegeta-Version-Code", versionCode.toString())
                setRequestProperty("X-Vegeta-Servers-Direct", "1")
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Accept-Encoding", "gzip")
                setRequestProperty("Cache-Control", "no-cache, no-store")
                setRequestProperty("Pragma", "no-cache")
                setRequestProperty("User-Agent", UA_ANDROID)
            }
            activeConns.add(conn)
            val code = conn.responseCode
            val raw = if (code in 200..299) conn.inputStream else conn.errorStream
            if (raw == null) null
            else {
                val enc = conn.contentEncoding ?: ""
                val decoded = if (enc.contains("gzip", ignoreCase = true)) GZIPInputStream(raw) else raw
                BufferedReader(InputStreamReader(decoded, Charsets.UTF_8), 8192).use { it.readText() }
            }
        } catch (_: Exception) {
            null
        } finally {
            conn?.let {
                activeConns.remove(it)
                try { it.disconnect() } catch (_: Exception) {}
            }
        } ?: return null

        return try {
            JSONObject(body.removePrefix("\uFEFF").trim())
        } catch (_: Exception) {
            null
        }
    }

    private fun fetchServersUrl(base: String, serversUrl: String, versionCode: Int): String? {
        val resolved = try {
            if (serversUrl.startsWith("http://", true) || serversUrl.startsWith("https://", true)) serversUrl
            else URI("$base/").resolve(serversUrl).toString()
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
        return httpGetText(resolved, headers, BOOT_CONNECT_MS, BOOT_READ_MS)?.removePrefix("\uFEFF")?.takeIf { it.isNotBlank() }
    }

    internal fun parseServersText(text: String): List<ServerInfo> {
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

    /**
     * Eventi usa soltanto server con Italia dichiarata, anche se multiregione.
     * Completa mostra l'intero elenco, senza passarne i canali al catalogo Eventi.
     */
    internal fun selectItalianServers(all: List<ServerInfo>): List<ServerInfo> {
        // Server 15 espone il gruppo DAZN - LaLiga; gli altri server italiani restano disponibili.
        val dedicated = all.filter { it.dedicatedItaly }.sortedBy { it.index != 15 }
        val primaryMulti = all.filter { it.primaryItaly && !it.dedicatedItaly }
        val secondaryMulti = all.filter { hasItalyFlags(it.flags) && !it.primaryItaly && !it.dedicatedItaly }
        return dedicated + primaryMulti + secondaryMulti
    }

    // ---------- 3) Caricamento canali da un singolo server (Xtream Live API + fallback M3U streaming) ----------

    private fun remainingMs(deadlineMs: Long): Long = deadlineMs - SystemClock.elapsedRealtime()

    private fun fetchServerChannels(server: ServerInfo, deadlineMs: Long): ServerFetchResult {
        if (Thread.currentThread().isInterrupted || remainingMs(deadlineMs) < 800L) {
            return ServerFetchResult(server.index, emptyList())
        }
        val creds = parseXtreamCreds(server.url)
        if (creds != null) {
            // Interroga in parallelo (veloce, 2.2s max) `player_api.php` senza action per leggere `active_cons` e `max_connections`
            val connFuture = Executors.newSingleThreadExecutor().let { ex ->
                val f = ex.submit(Callable { fetchXtreamAccountInfo(creds, minOf(deadlineMs, SystemClock.elapsedRealtime() + 2_400L)) })
                ex.shutdown()
                f
            }
            var chs = fetchXtreamItalianLive(creds, server.dedicatedItaly, deadlineMs)
            // Fallback M3U (`get.php`) su QUALSIASI server quando l'API Xtream `player_api.php` non ha restituito canali
            // (alcuni pannelli come Server 1 hanno `player_api.php` disabilitato o dietro Cloudflare/UA check ma erogano regolarmente `get.php`!)
            if (chs.isEmpty() && !Thread.currentThread().isInterrupted && remainingMs(deadlineMs) >= 1_500L) {
                val m3uUrl = livePlaylistUrl(server.url, creds)
                chs = fetchM3uLive(m3uUrl, server.dedicatedItaly, deadlineMs)
                if (chs.isEmpty() && server.url != m3uUrl && !Thread.currentThread().isInterrupted && remainingMs(deadlineMs) >= 1_500L) {
                    chs = fetchM3uLive(server.url, server.dedicatedItaly, deadlineMs)
                }
            }
            val (activeC, maxC) = try {
                connFuture.get(900L, TimeUnit.MILLISECONDS)
            } catch (_: Exception) {
                connFuture.cancel(true)
                -1 to -1
            }
            return ServerFetchResult(server.index, chs, activeC, maxC)
        }
        val chs = fetchM3uLive(server.url, server.dedicatedItaly, deadlineMs)
        return ServerFetchResult(server.index, chs)
    }

    private fun livePlaylistUrl(url: String, creds: XtreamCreds): String =
        if (url.contains("get.php", ignoreCase = true)) withXtreamM3uFormat(url, "m3u_plus", "m3u8")
        else "${creds.baseUrl}/get.php?username=${encodeQuery(creds.username)}" +
            "&password=${encodeQuery(creds.password)}&type=m3u_plus&output=m3u8"

    private data class BrowseCache(val loadedAt: Long, val channels: List<Channel>)
    private val browsingServer = ThreadLocal<Boolean>()
    private val browseCache = LinkedHashMap<String, BrowseCache>(4, 0.75f, true)

    /** Caricamento su richiesta: nessuna scansione internazionale in background e nessuna unione con Eventi. */
    fun loadServerGroups(server: ServerInfo, timeoutMs: Long = 40_000L): List<Channel> {
        val now = SystemClock.elapsedRealtime()
        val cached = synchronized(browseCache) { browseCache[server.url] }
        if (cached != null && now - cached.loadedAt < REFRESH_MS) return cached.channels
        val deadline = now + timeoutMs
        val channels = try {
            // I timeout del refresh italiano non devono interrompere questa lettura manuale.
            browsingServer.set(true)
            val creds = parseXtreamCreds(server.url)
            var channels = if (creds != null) fetchXtreamProviderLive(creds, deadline) else emptyList()
            if (channels.isEmpty() || channels.none { it.category != Categorizer.ALTRI }) {
                val m3uUrl = if (creds != null) livePlaylistUrl(server.url, creds) else server.url
                val m3u = fetchM3uLive(m3uUrl, dedicatedItaly = false, deadlineMs = deadline, providerGroups = true)
                if (m3u.isNotEmpty()) channels = m3u
                else if (channels.isEmpty() && m3uUrl != server.url) {
                    channels = fetchM3uLive(server.url, dedicatedItaly = false, deadlineMs = deadline, providerGroups = true)
                }
            }
            channels
        } finally {
            browsingServer.remove()
        }
        if (channels.isEmpty()) return cached?.channels.orEmpty()
        synchronized(browseCache) {
            browseCache[server.url] = BrowseCache(SystemClock.elapsedRealtime(), channels)
            while (browseCache.size > 2) browseCache.remove(browseCache.keys.first())
        }
        return channels
    }

    private fun fetchXtreamProviderLive(creds: XtreamCreds, deadlineMs: Long): List<Channel> {
        val (categories, proxyFailed) = fetchXtreamCategories(creds, tryProxy = true, deadlineMs = deadlineMs)
        val channels = fetchXtreamLiveStreams(
            creds, categoryId = null, allowedCatNames = emptyMap(),
            allCatNames = categories.associate { it.id to it.name }, dedicatedItaly = false,
            tryProxy = !proxyFailed, onProxyFailed = {}, limit = MAX_BROWSE_CHANNELS,
            deadlineMs = deadlineMs, providerGroups = true
        )
        return inProviderOrder(channels, categories.map { it.name })
    }

    internal fun inProviderOrder(channels: List<Channel>, groups: List<String>): List<Channel> {
        if (groups.isEmpty() || channels.isEmpty()) return channels
        val byGroup = channels.groupBy { it.category }.toMutableMap()
        return buildList(channels.size) {
            groups.forEach { group -> byGroup.remove(group)?.let { addAll(it) } }
            byGroup.values.forEach { addAll(it) }
        }
    }

    /**
     * Legge `user_info.active_cons` e `user_info.max_connections` da qualsiasi URL Xtream (`get.php` / `player_api.php`).
     * Restituisce `(activeCons, maxCons)` oppure `(-1, -1)` se il server non espone `player_api.php`.
     */
    fun inspectPlaylistConnections(rawUrl: String, timeoutMs: Int = 3_000): Pair<Int, Int> {
        val creds = parseXtreamCreds(rawUrl) ?: return -1 to -1
        return fetchXtreamAccountInfo(creds, SystemClock.elapsedRealtime() + timeoutMs)
    }

    private fun fetchXtreamAccountInfo(creds: XtreamCreds, deadlineMs: Long): Pair<Int, Int> {
        val directUrl = buildPlayerApiUrl(creds, "", emptyMap())
        val body = httpGetText(
            directUrl,
            mapOf("User-Agent" to UA_XTREAM_DIRECT, "Accept" to "application/json,text/plain,*/*", "Accept-Encoding" to "gzip"),
            2_000,
            2_200,
            deadlineMs
        ) ?: postXtreamCacheText(creds, "", emptyMap(), 2_000, 2_200, deadlineMs) ?: return -1 to -1
        return try {
            val uInfo = JSONObject(body.removePrefix("\uFEFF").trim()).optJSONObject("user_info") ?: return -1 to -1
            val active = uInfo.optString("active_cons", "").trim().toIntOrNull() ?: uInfo.optInt("active_cons", -1)
            val maxStr = uInfo.optString("max_connections", "").trim()
            val max = when {
                maxStr.equals("Unlimited", ignoreCase = true) || maxStr.equals("null", ignoreCase = true) -> 0
                maxStr.isNotEmpty() -> maxStr.toIntOrNull() ?: -1
                uInfo.has("max_connections") && uInfo.isNull("max_connections") -> 0
                else -> uInfo.optInt("max_connections", -1)
            }
            active to max
        } catch (_: Exception) {
            -1 to -1
        }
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

    private fun categoryPriority(name: String): Int {
        val n = normalizeForMatch(name)
        return when {
            isDaznLaLigaGroup(name) -> -1
            "dazn" in n || "sport" in n || "calcio" in n || "serie a" in n || "champions" in n -> 0
            "sky" in n || "prime" in n || "now" in n || "eurosport" in n -> 1
            "general" in n || "nazional" in n || "rai" in n || "mediaset" in n || "digitale" in n || "dtt" in n -> 2
            "cinema" in n || "intratten" in n || "doc" in n -> 3
            else -> 4
        }
    }

    private fun fetchXtreamItalianLive(creds: XtreamCreds, dedicatedItaly: Boolean, deadlineMs: Long): List<Channel> {
        if (Thread.currentThread().isInterrupted || remainingMs(deadlineMs) < 800L) return emptyList()
        var useCacheProxy = true
        val catsRes = fetchXtreamCategories(creds, tryProxy = true, deadlineMs = deadlineMs)
        if (catsRes.second) useCacheProxy = false
        val cats = catsRes.first
        val selectedCats = selectItalianCategories(cats, dedicatedItaly)
        val catNames = selectedCats.associate { it.id to it.name }
        val allCatNames = cats.associate { it.id to it.name }

        if (Thread.currentThread().isInterrupted || remainingMs(deadlineMs) < 800L) return emptyList()

        // 1) Se conosciamo già le categorie italiane (sottoinsieme <= 24 di un pannello multi-nazione),
        //    scarica SUBITO solo le categorie italiane in parallelo (come fa l'app ufficiale Vegeta TV!):
        //    su pannelli globali da 30.000-80.000 canali (come Server 1) è 10x più veloce che scaricare
        //    l'intero JSON globale `get_live_streams` da 25 MB che andrebbe in timeout!
        if (selectedCats.isNotEmpty() && selectedCats.size <= 24 && cats.size > selectedCats.size) {
            val topCats = selectedCats.sortedBy { categoryPriority(it.name) }.take(MAX_PARALLEL_CAT_FALLBACK)
            val catPool = Executors.newFixedThreadPool(minOf(topCats.size, 6))
            val byCatOut = ArrayList<Channel>()
            try {
                val futs = topCats.map { cat ->
                    catPool.submit(Callable {
                        fetchXtreamLiveStreams(
                            creds = creds,
                            categoryId = cat.id,
                            allowedCatNames = catNames,
                            allCatNames = allCatNames,
                            dedicatedItaly = dedicatedItaly,
                            tryProxy = useCacheProxy,
                            onProxyFailed = { useCacheProxy = false },
                            limit = (MAX_CHANNELS_PER_SERVER / topCats.size.coerceAtLeast(1)).coerceAtLeast(250),
                            deadlineMs = deadlineMs
                        )
                    })
                }
                for (f in futs) {
                    val rem = remainingMs(deadlineMs)
                    if (rem <= 0L) {
                        f.cancel(true)
                        continue
                    }
                    val batch = try { f.get(rem, TimeUnit.MILLISECONDS) } catch (_: Exception) {
                        f.cancel(true)
                        emptyList()
                    }
                    byCatOut.addAll(batch)
                    if (byCatOut.size >= MAX_CHANNELS_PER_SERVER) break
                }
            } finally {
                catPool.shutdownNow()
            }
            if (byCatOut.isNotEmpty()) return byCatOut
        }

        // 2) Chiamata streaming gzip `get_live_streams` globale (O(1) RAM via JsonReader):
        //    funziona anche quando le categorie sul pannello hanno nomi generici (es. "VIP SPORT", "DAZN", "SKY")
        //    perché ispeziona i singoli canali italiani per nome (`IT: ...`, `🇮🇹`, `Sky Sport Uno`, `Rai 1`, ecc.)!
        val allInOne = fetchXtreamLiveStreams(
            creds = creds,
            categoryId = null,
            allowedCatNames = catNames,
            allCatNames = allCatNames,
            dedicatedItaly = dedicatedItaly,
            tryProxy = useCacheProxy,
            onProxyFailed = { useCacheProxy = false },
            limit = MAX_CHANNELS_PER_SERVER,
            deadlineMs = deadlineMs
        )
        if (allInOne.isNotEmpty()) return allInOne

        // 3) Ultimo tentativo per-categoria se `selectedCats` > 24 o su server interamente dedicati 🇮🇹
        if (selectedCats.isEmpty() || Thread.currentThread().isInterrupted || remainingMs(deadlineMs) < 1_500L) {
            return emptyList()
        }
        val topCats = selectedCats.sortedBy { categoryPriority(it.name) }.take(MAX_PARALLEL_CAT_FALLBACK)
        val catPool = Executors.newFixedThreadPool(minOf(topCats.size, 6))
        val out = ArrayList<Channel>()
        try {
            val futs = topCats.map { cat ->
                catPool.submit(Callable {
                    fetchXtreamLiveStreams(
                        creds = creds,
                        categoryId = cat.id,
                        allowedCatNames = catNames,
                        allCatNames = allCatNames,
                        dedicatedItaly = dedicatedItaly,
                        tryProxy = useCacheProxy,
                        onProxyFailed = { useCacheProxy = false },
                        limit = (MAX_CHANNELS_PER_SERVER / topCats.size.coerceAtLeast(1)).coerceAtLeast(250),
                        deadlineMs = deadlineMs
                    )
                })
            }
            for (f in futs) {
                val rem = remainingMs(deadlineMs)
                if (rem <= 0L) {
                    f.cancel(true)
                    continue
                }
                val batch = try { f.get(rem, TimeUnit.MILLISECONDS) } catch (_: Exception) {
                    f.cancel(true)
                    emptyList()
                }
                out.addAll(batch)
                if (out.size >= MAX_CHANNELS_PER_SERVER) break
            }
        } finally {
            catPool.shutdownNow()
        }
        return out
    }

    /** Restituisce (categorie, proxyFailed). */
    private fun fetchXtreamCategories(
        creds: XtreamCreds,
        tryProxy: Boolean,
        deadlineMs: Long
    ): Pair<List<XtreamCat>, Boolean> {
        var proxyFailed = false
        if (tryProxy && remainingMs(deadlineMs) >= 800L) {
            val proxyBody = postXtreamCacheText(creds, "get_live_categories", emptyMap(), API_CONNECT_MS, API_READ_MS, deadlineMs)
            val parsed = parseCategoriesJson(proxyBody)
            if (parsed.isNotEmpty()) return parsed to false
            proxyFailed = true
        }
        if (Thread.currentThread().isInterrupted || remainingMs(deadlineMs) < 800L) {
            return emptyList<XtreamCat>() to proxyFailed
        }
        val directUrl = buildPlayerApiUrl(creds, "get_live_categories", emptyMap())
        for (ua in listOf(UA_PLAYER, UA_XTREAM_DIRECT, "VLC/3.0.20 LibVLC/3.0.20")) {
            if (Thread.currentThread().isInterrupted || remainingMs(deadlineMs) < 800L) break
            val directBody = httpGetText(
                directUrl,
                mapOf("User-Agent" to ua, "Accept" to "application/json,text/plain,*/*", "Accept-Encoding" to "gzip"),
                API_CONNECT_MS,
                API_READ_MS,
                deadlineMs
            )
            val parsed = parseCategoriesJson(directBody)
            if (parsed.isNotEmpty()) return parsed to proxyFailed
        }
        return emptyList<XtreamCat>() to proxyFailed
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
        allCatNames: Map<String, String>,
        dedicatedItaly: Boolean,
        tryProxy: Boolean,
        onProxyFailed: () -> Unit,
        limit: Int,
        deadlineMs: Long,
        providerGroups: Boolean = false
    ): List<Channel> {
        if (limit <= 0 || Thread.currentThread().isInterrupted || remainingMs(deadlineMs) < 800L) return emptyList()
        val extra = if (!categoryId.isNullOrBlank()) mapOf("category_id" to categoryId) else emptyMap()
        if (tryProxy) {
            val viaProxy = openXtreamCacheStream(creds, "get_live_streams", extra, API_CONNECT_MS, STREAMS_READ_MS, deadlineMs) { stream ->
                parseXtreamLiveReader(stream, creds, categoryId, allowedCatNames, allCatNames, dedicatedItaly, limit, deadlineMs, providerGroups)
            }
            if (viaProxy != null && viaProxy.isNotEmpty()) return viaProxy
            if (viaProxy == null) onProxyFailed()
        }
        if (Thread.currentThread().isInterrupted || remainingMs(deadlineMs) < 800L) return emptyList()
        val directUrl = buildPlayerApiUrl(creds, "get_live_streams", extra)
        val headers = mapOf(
            "User-Agent" to UA_XTREAM_DIRECT,
            "Accept" to "application/json,text/plain,*/*",
            "Accept-Encoding" to "gzip",
            "Cache-Control" to "no-cache"
        )
        return openGetStream(directUrl, headers, API_CONNECT_MS, STREAMS_READ_MS, deadlineMs) { stream ->
            parseXtreamLiveReader(stream, creds, categoryId, allowedCatNames, allCatNames, dedicatedItaly, limit, deadlineMs, providerGroups)
        } ?: emptyList()
    }

    private fun parseXtreamLiveReader(
        input: InputStream,
        creds: XtreamCreds,
        forcedCategoryId: String?,
        allowedCatNames: Map<String, String>,
        allCatNames: Map<String, String>,
        dedicatedItaly: Boolean,
        limit: Int,
        deadlineMs: Long,
        providerGroups: Boolean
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
                        reader, livePrefix, forcedCategoryId, allowedCatNames, allCatNames, dedicatedItaly,
                        limit, deadlineMs, providerGroups, explicitMatches, genericMatches
                    ) { sawForeign = true }
                }
                JsonToken.BEGIN_OBJECT -> {
                    reader.beginObject()
                    var stoppedEarly = false
                    while (reader.hasNext()) {
                        if (Thread.currentThread().isInterrupted || SystemClock.elapsedRealtime() > deadlineMs) {
                            stoppedEarly = true
                            break
                        }
                        val key = reader.nextName()
                        if (key in jsonArrayWrapperKeys && reader.peek() == JsonToken.BEGIN_ARRAY) {
                            stoppedEarly = readLiveArray(
                                reader, livePrefix, forcedCategoryId, allowedCatNames, allCatNames, dedicatedItaly,
                                limit, deadlineMs, providerGroups, explicitMatches, genericMatches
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

        if (providerGroups || allowedCatNames.isNotEmpty() || forcedCategoryId != null) return explicitMatches
        return if (sawForeign) explicitMatches
        else if (dedicatedItaly) explicitMatches + genericMatches
        else explicitMatches
    }

    private fun readLiveArray(
        reader: JsonReader,
        livePrefix: String,
        forcedCategoryId: String?,
        allowedCatNames: Map<String, String>,
        allCatNames: Map<String, String>,
        dedicatedItaly: Boolean,
        limit: Int,
        deadlineMs: Long,
        providerGroups: Boolean,
        explicitOut: MutableList<Channel>,
        genericOut: MutableList<Channel>,
        onForeign: () -> Unit
    ): Boolean {
        reader.beginArray()
        var itemsSeen = 0
        while (reader.hasNext()) {
            if ((++itemsSeen and 127) == 0 && (Thread.currentThread().isInterrupted || SystemClock.elapsedRealtime() > deadlineMs)) {
                return true
            }
            if (reader.peek() != JsonToken.BEGIN_OBJECT) {
                reader.skipValue()
                continue
            }
            var streamId = ""
            var name = ""
            var icon = ""
            var catId = forcedCategoryId ?: ""
            var inlineCatName = ""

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
                    "category_name", "group_title" -> {
                        val cn = readScalarString(reader)
                        if (cn.isNotEmpty()) inlineCatName = cn
                    }
                    else -> reader.skipValue()
                }
            }
            reader.endObject()

            if (streamId.isEmpty() || name.isEmpty()) continue
            if (isAdult(name) || isSeparatorChannel(name)) continue

            if (providerGroups) {
                if (explicitOut.size >= limit) return true
                val group = allCatNames[catId]?.takeIf { it.isNotBlank() } ?: inlineCatName
                val hlsUrl = "$livePrefix${encodeSegment(streamId)}.m3u8"
                buildProviderChannel(name, group, icon, hlsUrl)?.let { explicitOut.add(it) }
                continue
            }

            val allowedCat = allowedCatNames[catId] ?: forcedCategoryId?.let { allowedCatNames[it] }
            if (allowedCat != null) {
                // Canale in una categoria italiana riconosciuta: scarta solo eventuali infiltrati esteri espliciti
                if (!isAllowedInItalianGroup(name, allowedCat)) continue
                if (explicitOut.size >= limit) {
                    if (forcedCategoryId != null) return true
                    continue
                }
                buildXtreamChannel(name, allowedCat, icon, livePrefix, streamId)?.let { explicitOut.add(it) }
            } else if (forcedCategoryId == null) {
                // Anche se la categoria sul pannello non aveva "IT" nel titolo (es. "VIP SPORT", "DAZN", "LIVE"),
                // controlla se il canale stesso è esplicitamente italiano e la sua categoria non è estera!
                val rawCat = allCatNames[catId] ?: inlineCatName
                val isItalianGroup = isItalianServerGroup(rawCat, dedicatedItaly)
                if (isAdult(rawCat) || (!isItalianGroup && isExplicitForeign(rawCat))) {
                    onForeign()
                    continue
                }
                val explicitIt = if (isItalianGroup) isAllowedInItalianGroup(name, rawCat) else isExplicitItalianName(name)
                if (explicitIt) {
                    if (explicitOut.size < limit) {
                        buildXtreamChannel(name, rawCat, icon, livePrefix, streamId)?.let { explicitOut.add(it) }
                    }
                } else if (isItalianGroup || isExplicitForeign(name)) {
                    onForeign()
                } else if (dedicatedItaly && allowedCatNames.isEmpty() && genericOut.size < limit) {
                    buildXtreamChannel(name, rawCat, icon, livePrefix, streamId)?.let { genericOut.add(it) }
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
        return buildItalianChannel(cleaned, group, icon, hlsUrl)
    }

    // ---------- 4) Parser streaming M3U (per playlist dirette o fallback get.php) ----------

    private fun fetchM3uLive(
        url: String, dedicatedItaly: Boolean, deadlineMs: Long, providerGroups: Boolean = false
    ): List<Channel> {
        if (Thread.currentThread().isInterrupted || remainingMs(deadlineMs) < 1_000L) return emptyList()
        for (ua in listOf(UA_PLAYER, "VLC/3.0.20 LibVLC/3.0.20")) {
            if (Thread.currentThread().isInterrupted || remainingMs(deadlineMs) < 1_000L) break
            val headers = mapOf(
                "User-Agent" to ua,
                "Accept" to "*/*",
                "Accept-Encoding" to "gzip",
                "Cache-Control" to "no-cache"
            )
            val res = openGetStream(url, headers, API_CONNECT_MS, STREAMS_READ_MS, deadlineMs) { rawStream ->
                val maxBytes = if (providerGroups) MAX_BROWSE_M3U_BYTES else MAX_M3U_BYTES
                parseM3uStream(LimitedInputStream(rawStream, maxBytes), dedicatedItaly, providerGroups) {
                    Thread.currentThread().isInterrupted || remainingMs(deadlineMs) <= 0L
                }
            }
            if (!res.isNullOrEmpty()) return res
        }
        return emptyList()
    }

    internal fun parseM3uStream(
        input: InputStream, dedicatedItaly: Boolean, providerGroups: Boolean = false, shouldStop: () -> Boolean
    ): List<Channel> {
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
            val maxLines = if (providerGroups) MAX_BROWSE_M3U_LINES else MAX_M3U_LINES
            while (linesRead < maxLines) {
                if (providerGroups && explicitOut.size >= MAX_BROWSE_CHANNELS) break
                if ((linesRead and 255) == 0 && shouldStop()) {
                    break
                }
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

                    var isIt = false
                    if (!providerGroups) {
                        val groupIsIt = isItalianServerGroup(curGroup, dedicatedItaly)
                        val rejectedGroup = !groupIsIt && isExplicitForeign(curGroup)
                        val foreignLaLigaChannel = groupIsIt && isDaznLaLigaGroup(curGroup) &&
                            !isAllowedInItalianGroup(curName, curGroup)
                        if (rejectedGroup || foreignLaLigaChannel) {
                            sawForeign = true
                            continue
                        }
                        isIt = groupIsIt || isExplicitItalianName(curName)
                        val isFor = !isIt && isExplicitForeign(curName)
                        if (isFor) {
                            sawForeign = true
                            continue
                        }
                        if (!isIt && !dedicatedItaly) continue
                        if (isIt && explicitOut.size >= MAX_CHANNELS_PER_SERVER) continue
                        if (!isIt && genericOut.size >= MAX_CHANNELS_PER_SERVER) continue
                    }

                    var playUrl = XtreamHls.normalize(rawUrl)
                    if (XtreamHls.isExplicitTs(playUrl)) continue
                    if ((curUa.isNotEmpty() || curRef.isNotEmpty() || curOrigin.isNotEmpty()) && !playUrl.contains('|')) {
                        val parts = ArrayList<String>(3)
                        if (curUa.isNotEmpty()) parts.add("User-Agent=" + URLEncoder.encode(curUa, "UTF-8"))
                        if (curRef.isNotEmpty()) parts.add("Referer=" + URLEncoder.encode(curRef, "UTF-8"))
                        if (curOrigin.isNotEmpty()) parts.add("Origin=" + URLEncoder.encode(curOrigin, "UTF-8"))
                        playUrl = "$playUrl|${parts.joinToString("&")}"
                    }

                    if (providerGroups) {
                        buildProviderChannel(curName, curGroup, curLogo, playUrl)?.let { explicitOut.add(it) }
                        continue
                    }
                    val cleaned = cleanChannelName(curName)
                    if (cleaned.isEmpty()) continue
                    val ch = buildItalianChannel(cleaned, cleanCategoryLabel(curGroup), curLogo, playUrl)
                    if (isIt) explicitOut.add(ch) else genericOut.add(ch)
                }
            }
        }

        return if (providerGroups || sawForeign) explicitOut
        else if (dedicatedItaly) explicitOut + genericOut
        else explicitOut
    }

    // ---------- 5) Filtri italiani e pulizia nomi ----------

    internal fun buildProviderChannel(name: String, group: String, icon: String, url: String): Channel? {
        if (name.isBlank() || isAdultOrSeparator(name, group)) return null
        val label = group.trim().ifBlank { Categorizer.ALTRI }
        return Categorizer.build(name.trim(), label, icon, url, sourceRank = SOURCE_RANK).copy(category = label)
    }

    internal fun isAdultOrSeparator(name: String, group: String): Boolean =
        isAdult(name) || isAdult(group) || isSeparatorChannel(name)

    internal fun isItalianGroup(group: String): Boolean = isExplicitItalianCat(group)

    internal fun isItalianChannel(name: String): Boolean = isExplicitItalianName(name)

    internal fun isForeignText(s: String): Boolean = isExplicitForeign(s)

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

    private val serieCEventLabel = Regex("""\b(?:serie c|lega pro)\b""")

    private fun isExplicitItalianName(name: String): Boolean {
        if (name.isBlank()) return false
        if (FLAG_ITALY in name) return true
        val norm = normalizeForMatch(name)
        if (foreignPrefixRe.containsMatchIn(norm)) return false
        if (explicitItalyCatPrefixRe.containsMatchIn(norm)) return true
        if (explicitItalyCatDelimRe.containsMatchIn(norm)) return true
        if (explicitItalyCatSuffixRe.containsMatchIn(norm)) return true
        return !isExplicitForeign(name) && (italianChannelNameRe.containsMatchIn(norm) ||
            (norm.contains("sky") && ItalianEventChannels.skyKey(name) != null) || serieCEventLabel.containsMatchIn(norm))
    }

    private val daznLaLigaGroupRe = Regex("""(?:(?:it|ita|italia|italy) )?dazn la ?liga(?: (?:it|ita|italia|italy))?""")
    private val laLigaWordRe = Regex("""\bla ?liga\b""")

    private fun isDaznLaLigaGroup(group: String): Boolean =
        group.contains("dazn", ignoreCase = true) && !hasOtherRegionFlag(group) &&
            daznLaLigaGroupRe.matches(nonAlnumRe.replace(normalizeForMatch(group), " ").trim())

    internal fun isItalianServerGroup(group: String, dedicatedItalyServer: Boolean): Boolean =
        isExplicitItalianCat(group) || (dedicatedItalyServer && isDaznLaLigaGroup(group))

    private fun isAllowedInItalianGroup(name: String, group: String): Boolean {
        if (isExplicitItalianName(name)) return true
        // In questo gruppo italiano «LaLiga» identifica il campionato, non la regione del flusso.
        if (!isDaznLaLigaGroup(group)) return !isExplicitForeign(name)
        val normalizedName = normalizeForMatch(name)
        return !hasOtherRegionFlag(name) && !foreignPrefixRe.containsMatchIn(normalizedName) &&
            !foreignWordRe.containsMatchIn(laLigaWordRe.replace(normalizedName, " "))
    }

    private fun buildItalianChannel(name: String, group: String, icon: String, url: String): Channel {
        val channel = Categorizer.build(name, group, icon, url, sourceRank = SOURCE_RANK)
        return if (isDaznLaLigaGroup(group)) channel.copy(category = Categorizer.DAZN_LALIGA) else channel
    }

    private fun selectItalianCategories(cats: List<XtreamCat>, dedicatedItalyServer: Boolean): List<XtreamCat> {
        val nonAdult = cats.filter { !isAdult(it.name) }
        if (nonAdult.isEmpty()) return emptyList()
        val explicitIt = nonAdult.filter { isItalianServerGroup(it.name, dedicatedItalyServer) }
        if (explicitIt.isNotEmpty()) return explicitIt
        if (!dedicatedItalyServer) return emptyList()
        // Server dedicato 🇮🇹 senza prefissi paese (es. "Generali", "Sport", "Cinema"): tiene tutte le categorie non estere
        val hasForeignCats = nonAdult.any { isExplicitForeign(it.name) }
        return if (!hasForeignCats) nonAdult else emptyList()
    }

    internal fun cleanDisplayName(raw: String): String = cleanChannelName(raw)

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
            val savedVer = root.optInt("versionCode", 0)
            if (savedVer in (DEFAULT_VERSION_CODE + 1)..MAX_SANE_VERSION_CODE) {
                activeVersionCode = savedVer
            }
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
                        flags = o.optString("f", ""),
                        primaryItaly = o.optBoolean("p", false),
                        dedicatedItaly = o.optBoolean("d", false),
                        working = o.optBoolean("ok", false),
                        channelCount = o.optInt("cnt", 0),
                        activeCons = o.optInt("ac", -1),
                        maxCons = o.optInt("mc", -1)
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
                val savedCat = o.optString("c", Categorizer.ALTRI)
                channels.add(
                    Channel(
                        name = n,
                        rawName = o.optString("rn", n),
                        quality = o.optString("q", ""),
                        category = savedCat,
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
                diag = "${servers.size} server rilevati · $okCount con canali italiani in cache (${channels.size} canali)"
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
                        .put("ac", s.activeCons)
                        .put("mc", s.maxCons)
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
                .put("versionCode", activeVersionCode)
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

    private fun httpGetText(
        url: String,
        headers: Map<String, String>,
        connectMs: Int,
        readMs: Int,
        deadlineMs: Long = Long.MAX_VALUE
    ): String? = openGetStream(url, headers, connectMs, readMs, deadlineMs) { stream ->
        BufferedReader(InputStreamReader(stream, Charsets.UTF_8), 8192).use { it.readText() }
    }

    private fun <T> openGetStream(
        url: String,
        headers: Map<String, String>,
        connectMs: Int,
        readMs: Int,
        deadlineMs: Long = Long.MAX_VALUE,
        consumer: (InputStream) -> T
    ): T? {
        if (Thread.currentThread().isInterrupted) return null
        val rem = if (deadlineMs == Long.MAX_VALUE) Long.MAX_VALUE else deadlineMs - SystemClock.elapsedRealtime()
        if (rem < 600L) return null
        val effConnect = minOf(connectMs.toLong(), rem).toInt().coerceAtLeast(600)
        val effRead = minOf(readMs.toLong(), rem).toInt().coerceAtLeast(600)
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = effConnect
                readTimeout = effRead
                useCaches = false
                instanceFollowRedirects = true
                headers.forEach { (k, v) -> setRequestProperty(k, v) }
            }
            if (browsingServer.get() != true) activeConns.add(conn)
            if (conn.responseCode !in 200..299) null
            else openDecodedStream(conn).use(consumer)
        } catch (_: Exception) {
            null
        } finally {
            conn?.let {
                activeConns.remove(it)
                try { it.disconnect() } catch (_: Exception) {}
            }
        }
    }

    private fun postXtreamCacheText(
        creds: XtreamCreds,
        action: String,
        extra: Map<String, String>,
        connectMs: Int,
        readMs: Int,
        deadlineMs: Long = Long.MAX_VALUE
    ): String? = openXtreamCacheStream(creds, action, extra, connectMs, readMs, deadlineMs) { stream ->
        BufferedReader(InputStreamReader(stream, Charsets.UTF_8), 8192).use { it.readText() }
    }

    private fun <T> openXtreamCacheStream(
        creds: XtreamCreds,
        action: String,
        extra: Map<String, String>,
        connectMs: Int,
        readMs: Int,
        deadlineMs: Long = Long.MAX_VALUE,
        consumer: (InputStream) -> T
    ): T? {
        if (Thread.currentThread().isInterrupted) return null
        val rem = if (deadlineMs == Long.MAX_VALUE) Long.MAX_VALUE else deadlineMs - SystemClock.elapsedRealtime()
        if (rem < 600L) return null
        val effConnect = minOf(connectMs.toLong(), rem).toInt().coerceAtLeast(600)
        val effRead = minOf(readMs.toLong(), rem).toInt().coerceAtLeast(600)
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
            conn = (URL("$activeBootstrapBase/xtream_cache.php").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = effConnect
                readTimeout = effRead
                useCaches = false
                instanceFollowRedirects = true
                doOutput = true
                setRequestProperty("X-Vegeta-Version-Code", activeVersionCode.toString())
                setRequestProperty("Accept", "application/json,text/plain,*/*")
                setRequestProperty("Accept-Encoding", "gzip")
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                setRequestProperty("Cache-Control", "no-cache")
                setRequestProperty("Pragma", "no-cache")
                setRequestProperty("User-Agent", UA_ANDROID)
                setFixedLengthStreamingMode(bytes.size)
            }
            if (browsingServer.get() != true) activeConns.add(conn)
            conn.outputStream.use { it.write(bytes) }
            if (conn.responseCode !in 200..299) null
            else openDecodedStream(conn).use(consumer)
        } catch (_: Exception) {
            null
        } finally {
            conn?.let {
                activeConns.remove(it)
                try { it.disconnect() } catch (_: Exception) {}
            }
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
