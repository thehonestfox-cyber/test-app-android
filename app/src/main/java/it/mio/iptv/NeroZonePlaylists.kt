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
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.SecureRandom
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.zip.GZIPInputStream

/**
 * Integrazione dei canali e delle playlist provenienti da NeroZone Lite (`iptv.apupl`, AppCreator24 id 3634278).
 *
 * Funzionamento:
 *  1. Replica esattamente la chiamata `config.php` di NeroZone Lite (stesso `idapp=3634278`, `v=202`, `vname=9.8`,
 *     `pn=iptv.apupl`, `User-Agent: Android Vinebre Software`) con fallback su `config.e-droid3.net`.
 *  2. Decodifica le coppie `[chiave=valore]` separate da `]` e decifra URL e playlist protetti dallo schema `@y@`
 *     di AppCreator24 usando la tabella `cr` (`CAD_REP_ORIG`) + sostituzioni `@yy1111@..@yy1@` e `@CCORCH@`.
 *  3. Ricostruisce la gerarchia di menu/categorie (`T_MENU`, link `go:`/`goid:`) ed estrae i canali da ogni
 *     tipo di sezione presente nell'app:
 *     - `T_VIDEO` / `T_RADIO`: flussi diretti (con User-Agent e header `@@Y@@`/`@@X@@`), playlist JSON PlayerJS,
 *       playlist M3U o server Xtream (`get.php` / `player_api.php`);
 *     - `T_HTML`: HTML inline o scaricato da `html.e-droid.net/html/get_html.php?ida=3634278&ids=...`
 *       (con estrazione di flussi `.m3u8`/`.ts`/`.mpd`, configurazioni PlayerJS, playlist M3U/JSON e iframe player);
 *     - `T_URL`: flussi diretti, playlist M3U/Xtream o pagine web con player/elenchi canali;
 *     - `T_CARD` / `T_ANDROID`: eventuali link stream/playlist presenti negli elementi card.
 *  4. Unisce i duplicati tramite [MandraStreams.mergeChannels] e salva la cache su disco (`nerozone_v1.json`).
 */
object NeroZonePlaylists {
    private const val TAG = "NeroZonePlaylists"
    private const val CACHE_FILE = "nerozone_v1.json"
    private const val REFRESH_MS = 15 * 60_000L
    private const val SOURCE_RANK = 2

    private const val ID_APP = 3634278
    private const val V_SOURCE = 202
    private const val V_NAME = "9.8"
    private const val PKG_NAME = "iptv.apupl"
    private const val UA_AC24 = "Android Vinebre Software"
    private const val UA_BROWSER =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/135.0.0.0 Mobile Safari/537.36"

    // Tabella originale a 85 caratteri usata da Liptv/apupl/config;.crear_globales per decifrare @y@...
    private const val CAD_REP_ORIG =
        " !#$%&()+,-./023456789:;<=>?ABCDEFGHIJKLMNOPQRSTUVWXYZ[^_abcdefghijklmnopqrstuvwxz{}~"

    // Costanti Seccion.tipo di AppCreator24 (Liptv/apupl/Seccion;)
    private const val T_URL = 1
    private const val T_HTML = 2
    private const val T_ANDROID = 3
    private const val T_VIDEO = 6
    private const val T_RADIO = 7
    private const val T_MENU = 12
    private const val T_CARD = 14

    private const val REFRESH_BUDGET_MS = 35_000L
    private const val MAX_HTML_FETCHES = 28
    private const val MAX_PAGE_FETCHES = 18
    private const val MAX_PLAYLIST_FETCHES = 12
    private const val MAX_IFRAME_FETCHES = 12
    private const val MAX_CHANNELS_PER_PLAYLIST = 3500
    private const val MAX_DIRECT_CAT_CALLS = 25
    private const val MAX_M3U_BYTES = 20L * 1024L * 1024L
    private const val MAX_M3U_LINES = 250_000
    private const val MAX_TEXT_BYTES = 2 * 1024 * 1024

    private const val FLAG_ITALY = "\uD83C\uDDEE\uD83C\uDDF9"
    private const val RI_START = 0x1F1E6
    private const val RI_END = 0x1F1FF
    private const val RI_I = 0x1F1EE
    private const val RI_T = 0x1F1F9

    data class SourceInfo(
        val id: String,
        val title: String,
        val kind: String,
        val url: String,
        val channelCount: Int = 0
    )

    private data class Ac24Section(
        val id: String,
        val tipo: Int,
        val title: String,
        val descr: String,
        val idgo: String,
        val oculta: Boolean,
        val url: String,
        val playlist: String,
        val ua: String,
        val headers: List<Pair<String, String>>,
        val html: String,
        val childIds: List<String>,
        val logo: String,
        val itemIds: List<String>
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

    private val refreshLock = Any()
    @Volatile private var memCatalog: List<Channel>? = null
    @Volatile private var memSources: List<SourceInfo>? = null
    @Volatile private var memFetchedAt = 0L
    @Volatile private var savedAid: String = ""
    @Volatile private var savedIdUsu: Long = 0L
    @Volatile private var savedCodG: String = ""

    /** Stato sintetico mostrato in Impostazioni › Admin › Playlist. */
    @Volatile var diag = "Canali NeroZone Lite: in attesa di sincronizzazione"
        private set

    // --- Regex di estrazione e pulizia ---

    private val diacriticsRe = Regex("""\p{M}+""")
    private val adultRe = Regex(
        """\b(xxx|adult|adults|adulti|porn|porno|18\+|for adults|erotic|erotico|hot club|sex|sexy|playboy|brazzers|redlight|penthouse|dorcel|private tv|vivid)\b""",
        RegexOption.IGNORE_CASE
    )
    private val socialOrSkipHostRe = Regex(
        """(?i)(t\.me|telegram\.me|telegram\.org|wa\.me|whatsapp\.com|facebook\.com|fb\.com|instagram\.com|twitter\.com|x\.com|tiktok\.com|paypal\.com|paypal\.me|ko-fi\.com|buymeacoffee\.com|patreon\.com|play\.google\.com|appcreator24\.com|e-droid\d*\.net|doubleclick\.net|googlesyndication\.com|googleadservices\.com|admob\.com|facebook\.net|applovin\.com|unity3d\.com|startapp|appnext|wortise|mbridge|vungle|ogury|chartboost|inmobi|ironsource|fyber|cloudflareinsights|googletagmanager|google-analytics)"""
    )
    private val vodExtRe = Regex("""\.(mp4|mkv|avi|mov|wmv|flv|webm|m4v)$""", RegexOption.IGNORE_CASE)
    private val streamExtRe = Regex("""\.(m3u8|ts|mpd|flv|aac|mp3|pls)(\?|$)""", RegexOption.IGNORE_CASE)
    private val playlistExtRe = Regex("""\.(m3u|m3u8|txt|json)(\?|$)""", RegexOption.IGNORE_CASE)
    private val staticAssetRe = Regex(
        """\.(png|jpe?g|gif|webp|svg|ico|css|js|woff2?|ttf|eot|otf|pdf|apk|zip|rar)(\?|$)""",
        RegexOption.IGNORE_CASE
    )
    private val streamKwRe = Regex("""(?i)(/live/|/play/|/stream/|/hls/|/dash/|chunklist|playlist\.m3u8|index\.m3u8|mono\.m3u8|master\.m3u8)""")

    private val goLinkRe = Regex("""(?i)https?://go:([A-Za-z0-9_.\-]+)""")
    private val goIdLinkRe = Regex("""(?i)https?://goid:(\d+)""")
    private val anchorRe = Regex("""<a\b([^>]*)>([\s\S]*?)</a>""", RegexOption.IGNORE_CASE)
    private val hrefAttrRe = Regex("""\bhref\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
    private val titleAttrRe = Regex("""\b(?:title|aria-label|data-title|data-name|alt)\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
    private val imgSrcRe = Regex("""<img\b[^>]*\bsrc\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
    private val htmlTagRe = Regex("""<[^>]+>""")
    private val dataUrlAttrRe = Regex(
        """\b(?:data-url|data-src|data-stream|data-file|data-href|data-link|data-video|src)\s*=\s*["'](https?://[^"'\s<>]+)["']""",
        RegexOption.IGNORE_CASE
    )
    private val iframeSrcRe = Regex("""<iframe\b[^>]*\bsrc\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
    private val playerJsArrayRe = Regex("""(?i)\b(?:file|playlist|sources?)\s*[:=]\s*(\[[\s\S]{10,120000}?\])""")
    private val playerJsSingleRe = Regex("""(?i)\b(?:file|source|src|stream_url|streamUrl|videoUrl|hlsUrl)\s*[:=]\s*["'](https?://[^"'\s<>]+)["']""")
    private val rawStreamUrlRe = Regex("""https?://[^\s"'<>\\`]+(?:\.m3u8|\.mpd|/live/[^\s"'<>\\`]+|get\.php\?[^\s"'<>\\`]+|player_api\.php\?[^\s"'<>\\`]+|\.m3u(?:\?[^\s"'<>\\`]+)?)""", RegexOption.IGNORE_CASE)
    private val playerJsQualityTagRe = Regex("""^\[[^\]]{1,24}\]""")
    private val groupRe = Regex("group-title=\"([^\"]*)\"", RegexOption.IGNORE_CASE)
    private val logoRe = Regex("tvg-logo=\"([^\"]*)\"", RegexOption.IGNORE_CASE)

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

    fun isFresh(): Boolean = memCatalog != null && System.currentTimeMillis() - memFetchedAt < REFRESH_MS

    fun cached(cacheDir: File): List<Channel> {
        memCatalog?.let { return it }
        loadCache(cacheDir)
        return memCatalog ?: emptyList()
    }

    fun cachedSources(cacheDir: File): List<SourceInfo> {
        memSources?.let { return it }
        loadCache(cacheDir)
        return memSources ?: emptyList()
    }

    fun fallbacksForName(cacheDir: File, channelName: String): List<String> {
        val target = mergeKey(channelName)
        if (target.isEmpty()) return emptyList()
        val ch = cached(cacheDir).firstOrNull { mergeKey(it.name) == target } ?: return emptyList()
        return (listOf(ch.url) + ch.fallbacks).filter { it.isNotEmpty() }.distinct()
    }

    /**
     * Scarica la configurazione di NeroZone Lite da AppCreator24 ed estrae tutti i canali trovati
     * (diretti, PlayerJS, HTML, pagine web, playlist M3U e server Xtream). Da chiamare fuori dal thread UI.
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
            loadCache(cacheDir)
            val startedAt = System.currentTimeMillis()

            val cfgMap = fetchConfigMap()
            if (cfgMap == null) {
                val prev = cached(cacheDir)
                diag = if (prev.isNotEmpty()) {
                    "NeroZone Lite non raggiungibile · uso cache (${prev.size} canali)"
                } else {
                    "NeroZone Lite non raggiungibile al momento"
                }
                return prev
            }

            if (cfgMap.containsKey("APLICNODISP") || cfgMap.containsKey("APLICBLOQ")) {
                val msg = cfgMap["msg_err"].orEmpty().trim()
                val prev = cached(cacheDir)
                diag = buildString {
                    append("NeroZone Lite non disponibile sul server")
                    if (msg.isNotEmpty()) append(" ($msg)")
                    if (prev.isNotEmpty()) append(" · uso cache (${prev.size} canali)")
                }
                Log.d(TAG, diag)
                return prev
            }

            // Aggiorna eventuali credenziali di sessione assegnate da AppCreator24
            cfgMap["idusu"]?.toLongOrNull()?.let { if (it > 0) savedIdUsu = it }
            cfgMap["cod_g"]?.takeIf { it.isNotBlank() }?.let { savedCodG = it }

            val cadRep = cfgMap["cr"]
            val domCdn = cfgMap["imgs"]?.trim().orEmpty().ifEmpty { "imgs1.e-droid.net" }
            val sections = parseSections(cfgMap, cadRep, domCdn)
            if (sections.isEmpty()) {
                val prev = cached(cacheDir)
                diag = if (prev.isNotEmpty()) {
                    "NeroZone Lite: 0 sezioni ricevute · uso cache (${prev.size} canali)"
                } else {
                    "NeroZone Lite: nessuna sezione configurata sul server"
                }
                return prev
            }

            // Mappa di lookup rapido e gerarchia menu -> categoria padre
            val byId = sections.associateBy { it.id }
            val byIdGo = HashMap<String, Ac24Section>()
            for (s in sections) {
                if (s.idgo.isNotBlank()) byIdGo[s.idgo.lowercase(Locale.ROOT)] = s
            }
            val parentCat = ConcurrentHashMap<String, String>()
            for (s in sections) {
                if (s.tipo == T_MENU && s.childIds.isNotEmpty() && s.title.isNotBlank()) {
                    val catName = cleanCategoryLabel(s.title)
                    if (catName.isNotEmpty() && !isGenericMenuTitle(catName)) {
                        for (cid in s.childIds) {
                            parentCat.putIfAbsent(cid, catName)
                        }
                    }
                }
            }
            // Propaga la categoria anche a un secondo livello di sottomenu
            for (s in sections) {
                if (s.tipo == T_MENU && s.childIds.isNotEmpty()) {
                    val inherited = parentCat[s.id] ?: cleanCategoryLabel(s.title)
                    if (inherited.isNotEmpty() && !isGenericMenuTitle(inherited)) {
                        for (cid in s.childIds) {
                            parentCat.putIfAbsent(cid, inherited)
                        }
                    }
                }
            }

            val collected = ArrayList<Channel>()
            val sources = ArrayList<SourceInfo>()
            val visitedPlaylists = ConcurrentHashMap.newKeySet<String>()
            val visitedPages = ConcurrentHashMap.newKeySet<String>()
            val pendingHtmlSections = ArrayList<Ac24Section>()
            val pendingPageSections = ArrayList<Ac24Section>()
            val pendingPlaylists = ArrayList<Triple<String, String, Ac24Section>>() // (url, cat, sec)

            // Fase 1: estrazione immediata (senza rete extra) da T_VIDEO, T_RADIO, T_HTML inline, T_URL diretti e T_CARD
            for (sec in sections) {
                if (isAdult(sec.title) || isAdult(sec.descr)) continue
                val catHint = parentCat[sec.id] ?: ""
                val extraHeaders = buildHeaderMap(sec.ua, sec.headers)

                when (sec.tipo) {
                    T_VIDEO, T_RADIO -> {
                        var foundHere = 0
                        if (sec.playlist.isNotBlank()) {
                            val pl = sec.playlist.trim()
                            if (pl.startsWith("[") || pl.startsWith("{")) {
                                val chs = parsePlayerJsPlaylist(pl, catHint.ifEmpty { sec.title }, sec.logo, extraHeaders)
                                if (chs.isNotEmpty()) {
                                    collected.addAll(chs)
                                    foundHere += chs.size
                                }
                            } else if (isHttpUrl(pl) && !isSocialOrAdUrl(pl)) {
                                pendingPlaylists.add(Triple(pl, catHint.ifEmpty { sec.title }, sec))
                            }
                        }
                        if (sec.url.isNotBlank() && isHttpUrl(sec.url) && !isSocialOrAdUrl(sec.url)) {
                            if (isPlaylistOrXtreamUrl(sec.url)) {
                                pendingPlaylists.add(Triple(sec.url, catHint.ifEmpty { sec.title }, sec))
                            } else if (!isVodUrl(sec.url)) {
                                val ch = buildDirectChannel(
                                    rawTitle = sec.title,
                                    catHint = catHint,
                                    logo = sec.logo,
                                    rawUrl = sec.url,
                                    headers = extraHeaders
                                )
                                if (ch != null) {
                                    collected.add(ch)
                                    foundHere++
                                }
                            }
                        }
                        if (foundHere > 0) {
                            sources.add(SourceInfo(sec.id, sec.title.ifBlank { "Video ${sec.id}" }, "Video", sec.url.ifBlank { "playlist" }, foundHere))
                        }
                    }

                    T_HTML -> {
                        if (sec.html.isNotBlank() && sec.html.length > 20) {
                            val res = extractFromHtml(
                                html = sec.html,
                                baseUrl = "https://html.e-droid.net/",
                                sec = sec,
                                catHint = catHint.ifEmpty { sec.title },
                                byId = byId,
                                byIdGo = byIdGo,
                                parentCat = parentCat,
                                outPlaylists = pendingPlaylists,
                                outIframes = null
                            )
                            if (res.isNotEmpty()) {
                                collected.addAll(res)
                                sources.add(SourceInfo(sec.id, sec.title.ifBlank { "HTML ${sec.id}" }, "HTML", "inline", res.size))
                            }
                        } else {
                            pendingHtmlSections.add(sec)
                        }
                    }

                    T_URL -> {
                        val u = sec.url.trim()
                        if (isHttpUrl(u) && !isSocialOrAdUrl(u) && !isStaticAsset(u)) {
                            when {
                                isPlaylistOrXtreamUrl(u) -> {
                                    pendingPlaylists.add(Triple(u, catHint.ifEmpty { sec.title }, sec))
                                }
                                isDirectStreamUrl(u) && !isVodUrl(u) -> {
                                    val ch = buildDirectChannel(sec.title, catHint, sec.logo, u, extraHeaders)
                                    if (ch != null) {
                                        collected.add(ch)
                                        sources.add(SourceInfo(sec.id, sec.title.ifBlank { "Stream ${sec.id}" }, "Stream", u, 1))
                                    }
                                }
                                else -> {
                                    pendingPageSections.add(sec)
                                }
                            }
                        }
                    }

                    T_CARD, T_ANDROID -> {
                        val cardChs = extractFromCardItems(cfgMap, sec, catHint.ifEmpty { sec.title }, cadRep, pendingPlaylists)
                        if (cardChs.isNotEmpty()) {
                            collected.addAll(cardChs)
                            sources.add(SourceInfo(sec.id, sec.title.ifBlank { "Card ${sec.id}" }, "Card", "", cardChs.size))
                        }
                    }
                }
            }

            // Fase 2: scarica in parallelo le sezioni T_HTML remote da html.e-droid.net/html/get_html.php
            val pendingIframes = ArrayList<Triple<String, String, Ac24Section>>() // (iframeUrl, referer, sec)
            if (pendingHtmlSections.isNotEmpty() && !budgetExpired(startedAt)) {
                val htmlBatch = pendingHtmlSections.take(MAX_HTML_FETCHES)
                val pool = Executors.newFixedThreadPool(minOf(htmlBatch.size, 4))
                val futures = htmlBatch.map { sec ->
                    pool.submit(Callable {
                        if (budgetExpired(startedAt)) return@Callable sec to ""
                        sec to (fetchSectionHtml(sec.id) ?: "")
                    })
                }
                for (f in futures) {
                    val (sec, html) = try { f.get() } catch (_: Exception) { continue }
                    if (html.isBlank()) continue
                    val catHint = parentCat[sec.id] ?: sec.title
                    val found = extractFromHtml(
                        html = html,
                        baseUrl = "https://html.e-droid.net/",
                        sec = sec,
                        catHint = catHint,
                        byId = byId,
                        byIdGo = byIdGo,
                        parentCat = parentCat,
                        outPlaylists = pendingPlaylists,
                        outIframes = pendingIframes
                    )
                    if (found.isNotEmpty()) {
                        collected.addAll(found)
                        sources.add(SourceInfo(sec.id, sec.title.ifBlank { "HTML ${sec.id}" }, "HTML", "get_html.php?ids=${sec.id}", found.size))
                    }
                }
                pool.shutdown()
            }

            // Fase 3: scarica in parallelo le pagine T_URL esterne per cercare stream/playlist/PlayerJS/iframe
            if (pendingPageSections.isNotEmpty() && !budgetExpired(startedAt)) {
                val pageBatch = pendingPageSections
                    .filter { visitedPages.add(it.url) }
                    .take(MAX_PAGE_FETCHES)
                if (pageBatch.isNotEmpty()) {
                    val pool = Executors.newFixedThreadPool(minOf(pageBatch.size, 4))
                    val futures = pageBatch.map { sec ->
                        pool.submit(Callable<Pair<Ac24Section, String?>> {
                            if (budgetExpired(startedAt)) return@Callable sec to null
                            val hdrs = buildHeaderMap(sec.ua.ifBlank { UA_BROWSER }, sec.headers)
                            sec to httpGetText(sec.url, hdrs, 7_000, 10_000, MAX_TEXT_BYTES)
                        })
                    }
                    for (f in futures) {
                        val (sec, body) = try { f.get() } catch (_: Exception) { continue }
                        if (body.isNullOrBlank()) continue
                        val catHint = parentCat[sec.id] ?: sec.title
                        val trimmed = body.removePrefix("\uFEFF").trim()
                        val extraHeaders = buildHeaderMap(sec.ua, sec.headers)
                        val found = when {
                            trimmed.startsWith("#EXTM3U", ignoreCase = true) -> {
                                parseM3uText(trimmed, defaultCategory = cleanCategoryLabel(catHint))
                            }
                            trimmed.startsWith("[") || trimmed.startsWith("{") -> {
                                parsePlayerJsPlaylist(trimmed, catHint, sec.logo, extraHeaders)
                            }
                            else -> {
                                extractFromHtml(
                                    html = body,
                                    baseUrl = sec.url,
                                    sec = sec,
                                    catHint = catHint,
                                    byId = byId,
                                    byIdGo = byIdGo,
                                    parentCat = parentCat,
                                    outPlaylists = pendingPlaylists,
                                    outIframes = pendingIframes
                                )
                            }
                        }
                        if (found.isNotEmpty()) {
                            collected.addAll(found)
                            sources.add(SourceInfo(sec.id, sec.title.ifBlank { "Web ${sec.id}" }, "Web", sec.url, found.size))
                        }
                    }
                    pool.shutdown()
                }
            }

            // Fase 4: scarica le playlist M3U / Xtream / JSON scoperte nelle fasi precedenti
            if (pendingPlaylists.isNotEmpty() && !budgetExpired(startedAt)) {
                val uniquePl = pendingPlaylists
                    .filter { visitedPlaylists.add(it.first) }
                    .take(MAX_PLAYLIST_FETCHES)
                if (uniquePl.isNotEmpty()) {
                    val pool = Executors.newFixedThreadPool(minOf(uniquePl.size, 3))
                    val futures = uniquePl.map { (plUrl, catHint, sec) ->
                        pool.submit(Callable {
                            if (budgetExpired(startedAt)) return@Callable Triple(plUrl, sec, emptyList<Channel>())
                            val chs = fetchRemotePlaylist(plUrl, catHint, sec.logo, buildHeaderMap(sec.ua, sec.headers))
                            Triple(plUrl, sec, chs)
                        })
                    }
                    for (f in futures) {
                        val (plUrl, sec, chs) = try { f.get() } catch (_: Exception) { continue }
                        if (chs.isNotEmpty()) {
                            collected.addAll(chs)
                            sources.add(SourceInfo(sec.id, sec.title.ifBlank { "Playlist ${sec.id}" }, "Playlist", plUrl, chs.size))
                        }
                    }
                    pool.shutdown()
                }
            }

            // Fase 5: risolve eventuali iframe embed player scoperti in T_HTML / T_URL (1 solo livello)
            if (pendingIframes.isNotEmpty() && !budgetExpired(startedAt)) {
                val uniqueIf = pendingIframes
                    .filter { visitedPages.add(it.first) }
                    .take(MAX_IFRAME_FETCHES)
                if (uniqueIf.isNotEmpty()) {
                    val pool = Executors.newFixedThreadPool(minOf(uniqueIf.size, 4))
                    val futures = uniqueIf.map { (iframeUrl, referer, sec) ->
                        pool.submit(Callable {
                            if (budgetExpired(startedAt)) return@Callable Triple(iframeUrl, sec, emptyList<Channel>())
                            val hdrs = LinkedHashMap<String, String>().apply {
                                put("User-Agent", sec.ua.ifBlank { UA_BROWSER })
                                if (referer.isNotBlank()) put("Referer", referer)
                                originOf(referer)?.let { put("Origin", it) }
                            }
                            val html = httpGetText(iframeUrl, hdrs, 6_000, 8_000, MAX_TEXT_BYTES)
                                ?: return@Callable Triple(iframeUrl, sec, emptyList<Channel>())
                            val catHint = parentCat[sec.id] ?: sec.title
                            val playHdrs = LinkedHashMap<String, String>().apply {
                                put("User-Agent", sec.ua.ifBlank { UA_BROWSER })
                                put("Referer", iframeUrl)
                                originOf(iframeUrl)?.let { put("Origin", it) }
                            }
                            val streams = extractDirectStreamsFromEmbed(html, iframeUrl, sec.title, catHint, sec.logo, playHdrs)
                            Triple(iframeUrl, sec, streams)
                        })
                    }
                    for (f in futures) {
                        val (iframeUrl, sec, chs) = try { f.get() } catch (_: Exception) { continue }
                        if (chs.isNotEmpty()) {
                            collected.addAll(chs)
                            sources.add(SourceInfo(sec.id, sec.title.ifBlank { "Embed ${sec.id}" }, "Embed", iframeUrl, chs.size))
                        }
                    }
                    pool.shutdown()
                }
            }

            // Se un link interno go:/goid: in T_HTML ha rivelato la categoria padre di una sezione T_VIDEO
            // già raccolta in Fase 1, aggiorna eventuali canali rimasti in "Altri" con la categoria scoperta
            val refined = collected.map { ch ->
                if (ch.category == Categorizer.ALTRI) {
                    val secMatch = sections.firstOrNull { it.url.isNotEmpty() && ch.url.startsWith(it.url) }
                    val pCat = secMatch?.let { parentCat[it.id] }
                    if (!pCat.isNullOrBlank()) {
                        Categorizer.build(ch.name, pCat, ch.logos.firstOrNull().orEmpty(), ch.url, sourceRank = SOURCE_RANK)
                            .copy(fallbacks = ch.fallbacks, logos = ch.logos)
                    } else ch
                } else ch
            }

            Log.d(TAG, "NeroZone Lite: ${sections.size} sezioni, ${sources.size} fonti attive, ${refined.size} canali grezzi")

            if (refined.isEmpty()) {
                val prev = cached(cacheDir)
                memSources = sources
                diag = if (prev.isNotEmpty()) {
                    "NeroZone Lite: ${sections.size} sezioni lette · 0 nuovi canali (uso cache: ${prev.size})"
                } else {
                    "NeroZone Lite: ${sections.size} sezioni lette · nessun flusso diretto trovato"
                }
                saveCache(cacheDir, prev, sources)
                return prev
            }

            val merged = MandraStreams.mergeChannels(refined)
            memCatalog = merged
            memSources = sources
            memFetchedAt = System.currentTimeMillis()
            diag = "${sources.size} fonti NeroZone Lite · ${merged.size} canali"
            saveCache(cacheDir, merged, sources)
            return merged
        }
    }

    // ---------- 1) Download e parsing config.php AppCreator24 ----------

    private fun ensureAid(): String {
        if (savedAid.length == 16) return savedAid
        val bytes = ByteArray(8)
        SecureRandom().nextBytes(bytes)
        val hex = bytes.joinToString("") { "%02x".format(it) }
        savedAid = hex
        return hex
    }

    private fun fetchConfigMap(): Map<String, String>? {
        val aid = ensureAid()
        val query = "/srv/config.php?v=$V_SOURCE&vname=${encodeQuery(V_NAME)}" +
            "&idapp=$ID_APP&idusu=$savedIdUsu&cod_g=${encodeQuery(savedCodG)}" +
            "&gp=0&am=0&idl=it&pa_env=1&pa=IT&pn=${encodeQuery(PKG_NAME)}" +
            "&fus=010100000000&aid=${encodeQuery(aid)}&recup_todo=1"
        val headers = mapOf(
            "User-Agent" to UA_AC24,
            "Accept" to "*/*",
            "Accept-Encoding" to "gzip",
            "Cache-Control" to "no-cache"
        )
        val endpoints = listOf(
            "https://config.e-droid.net$query",
            "https://config.e-droid3.net$query",
            "http://config.e-droid.net$query"
        )
        var fallbackMap: Map<String, String>? = null
        for (ep in endpoints) {
            val raw = httpGetText(ep, headers, 10_000, 18_000, MAX_TEXT_BYTES * 2) ?: continue
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || trimmed.equals("KO", ignoreCase = true)) continue
            val map = parseConfigPayload(trimmed.replace("@EURO@", "€"))
            if (map.isEmpty()) continue
            if (!map.containsKey("APLICNODISP") && !map.containsKey("APLICBLOQ") &&
                (map.containsKey("idseccs") || map.keys.any { it.endsWith("_tipo") })
            ) {
                return map
            }
            if (fallbackMap == null) fallbackMap = map
        }
        return fallbackMap
    }

    /** Replica fedele di `Liptv/apupl/empezar$cargarconfig;.onPostExecute`. */
    private fun parseConfigPayload(raw: String): Map<String, String> {
        val out = LinkedHashMap<String, String>(256)
        val parts = raw.split(']')
        for (part in parts) {
            val clean = part.trimStart('\r', '\n', ' ', '\t')
            if (clean.length < 2) continue
            val body = if (clean[0] == '[') clean.substring(1) else clean
            val eq = body.indexOf('=')
            if (eq > 0) {
                val key = body.substring(0, eq)
                val value = body.substring(eq + 1)
                out[key] = value
            } else if (body.isNotEmpty()) {
                out[body] = ""
            }
        }
        return out
    }

    /** Replica fedele della decifratura `@y@` in `Liptv/apupl/config;.crear_globales`. */
    private fun decodeAc24String(raw: String?, cadRep: String?): String {
        if (raw.isNullOrEmpty()) return ""
        var s = raw.replace("@CCORCH@", "]")
        if (s.startsWith("@y@") && !cadRep.isNullOrEmpty() && cadRep.length == 85) {
            val enc = s.substring(3)
            val sb = StringBuilder(enc.length)
            for (i in enc.indices) {
                val ch = enc[i]
                val idx = cadRep.indexOf(ch)
                if (idx in CAD_REP_ORIG.indices) sb.append(CAD_REP_ORIG[idx])
                else sb.append(ch)
            }
            s = sb.toString()
                .replace("@yy1111@", "https://")
                .replace("@yy111@", "https://www.")
                .replace("@yy11@", "http://")
                .replace("@yy1@", "http://www.")
        }
        return s.trim()
    }

    private fun parseAc24Headers(raw: String?): List<Pair<String, String>> {
        if (raw.isNullOrBlank()) return emptyList()
        val out = ArrayList<Pair<String, String>>()
        for (entry in raw.split("@@Y@@")) {
            val parts = entry.split("@@X@@", limit = 2)
            if (parts.size == 2) {
                val k = parts[0].trim()
                val v = parts[1].trim()
                if (k.isNotEmpty() && v.isNotEmpty()) out.add(k to v)
            }
        }
        return out
    }

    private fun parseSections(map: Map<String, String>, cadRep: String?, domCdn: String): List<Ac24Section> {
        val rawIds = map["idseccs"].orEmpty()
        val ids = LinkedHashSet<String>()
        if (rawIds.isNotBlank()) {
            for (id in rawIds.split(',')) {
                val t = id.trim()
                if (t.isNotEmpty()) ids.add(t)
            }
        }
        // Fallback: se idseccs manca o è incompleto, raccoglie tutte le chiavi s<digits>_tipo
        val secKeyRe = Regex("""^s(\d+)_tipo$""")
        for (k in map.keys) {
            secKeyRe.matchEntire(k)?.groupValues?.get(1)?.let { ids.add(it) }
        }
        val out = ArrayList<Ac24Section>(ids.size)
        for (id in ids) {
            val p = "s$id"
            val tipo = map["${p}_tipo"]?.toIntOrNull() ?: continue
            val title = map["${p}_tit"].orEmpty().trim()
            val descr = map["${p}_de"].orEmpty().trim()
            val idgo = map["${p}_idgo"].orEmpty().trim()
            val oculta = map["${p}_ocu"] == "1"
            val url = decodeAc24String(map["${p}_url"], cadRep)
            val playlist = decodeAc24String(map["${p}_pl"], cadRep)
            val ua = map["${p}_ua"].orEmpty().trim()
            val headers = parseAc24Headers(map["${p}_h"])
            val html = map["${p}_html"].orEmpty().replace("@MNQ@", "<").trim()
            val childIds = map["${p}_seccs"].orEmpty()
                .split(',')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            val itemIds = map["${p}_iditems"].orEmpty()
                .split(',')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            val icoId = map["${p}_ico_id"]?.toIntOrNull() ?: 0
            val vIco = map["${p}_v_ico"]?.toIntOrNull() ?: 0
            val logo = when {
                icoId > 0 -> "https://$domCdn/android-app-creator/icos_secc/$icoId.png"
                vIco > 0 -> "https://$domCdn/srv/imgs/seccs/${id}_ico.png?v=$vIco"
                else -> ""
            }
            out.add(
                Ac24Section(
                    id = id,
                    tipo = tipo,
                    title = title,
                    descr = descr,
                    idgo = idgo,
                    oculta = oculta,
                    url = url,
                    playlist = playlist,
                    ua = ua,
                    headers = headers,
                    html = html,
                    childIds = childIds,
                    logo = logo,
                    itemIds = itemIds
                )
            )
        }
        return out
    }

    /** Replica fedele di `Liptv/apupl/t_html$cargar_html;.doInBackground`. */
    private fun fetchSectionHtml(sectionId: String): String? {
        val path = "/html/get_html.php?ida=$ID_APP&ids=${encodeQuery(sectionId)}&fum=0"
        val headers = mapOf(
            "User-Agent" to UA_AC24,
            "Accept" to "*/*",
            "Accept-Encoding" to "gzip"
        )
        for (host in listOf("https://html.e-droid.net", "https://html.e-droid3.net", "http://html.e-droid.net")) {
            val resp = httpGetText("$host$path", headers, 7_000, 12_000, MAX_TEXT_BYTES) ?: continue
            val start = resp.indexOf('[')
            val end = resp.lastIndexOf(']')
            val body = if (start >= 0 && end > start) resp.substring(start + 1, end) else resp
            val decoded = body.replace("@MNQ@", "<").trim()
            if (decoded.isNotEmpty()) return decoded
        }
        return null
    }

    // ---------- 2) Estrattori PlayerJS, HTML, Card e Embed ----------

    private fun parsePlayerJsPlaylist(
        rawJson: String,
        catHint: String,
        defaultLogo: String,
        headers: Map<String, String>
    ): List<Channel> {
        val out = ArrayList<Channel>()
        val trimmed = rawJson.removePrefix("\uFEFF").trim()
        try {
            when {
                trimmed.startsWith("[") -> collectPlayerJsArray(JSONArray(trimmed), catHint, defaultLogo, headers, out)
                trimmed.startsWith("{") -> collectPlayerJsObject(JSONObject(trimmed), catHint, defaultLogo, headers, out)
            }
        } catch (_: Exception) {
        }
        return out
    }

    private fun collectPlayerJsArray(
        arr: JSONArray,
        catHint: String,
        defaultLogo: String,
        headers: Map<String, String>,
        out: MutableList<Channel>
    ) {
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            collectPlayerJsObject(obj, catHint, defaultLogo, headers, out)
        }
    }

    private fun collectPlayerJsObject(
        obj: JSONObject,
        catHint: String,
        defaultLogo: String,
        headers: Map<String, String>,
        out: MutableList<Channel>
    ) {
        val title = obj.optString("title", "")
            .ifBlank { obj.optString("name", "") }
            .ifBlank { obj.optString("channel", "") }
            .trim()
        val poster = obj.optString("poster", "")
            .ifBlank { obj.optString("logo", "") }
            .ifBlank { obj.optString("img", "") }
            .ifBlank { obj.optString("icon", "") }
            .trim()
            .ifEmpty { defaultLogo }

        val folder = obj.optJSONArray("folder")
            ?: obj.optJSONArray("items")
            ?: obj.optJSONArray("channels")
            ?: obj.optJSONArray("streams")
        if (folder != null) {
            val nextCat = cleanCategoryLabel(title).ifEmpty { catHint }
            collectPlayerJsArray(folder, nextCat, poster, headers, out)
            return
        }

        val fileVal = obj.optString("file", "")
            .ifBlank { obj.optString("url", "") }
            .ifBlank { obj.optString("src", "") }
            .ifBlank { obj.optString("stream", "") }
            .ifBlank { obj.optString("link", "") }
            .trim()
        if (fileVal.isBlank() || title.isBlank()) return
        if (isAdult(title) || isAdult(catHint) || isSeparatorChannel(title)) return

        // PlayerJS supporta sorgenti multiple separate da "," o " or " con etichette opzionali [720p]https://...
        val urls = splitPlayerJsFileUrls(fileVal)
        if (urls.isEmpty()) return
        val formatted = urls.map { attachHeaders(it, headers) }
        val ch = buildDirectChannel(title, catHint, poster, formatted.first(), emptyMap()) ?: return
        out.add(if (formatted.size > 1) ch.copy(fallbacks = formatted.drop(1)) else ch)
    }

    private fun splitPlayerJsFileUrls(raw: String): List<String> {
        val out = ArrayList<String>()
        val chunks = raw.split(Regex("""\s+or\s+|,(?=\s*(?:\[[^\]]{1,24}\])?https?://)""", RegexOption.IGNORE_CASE))
        for (c in chunks) {
            val cleaned = playerJsQualityTagRe.replace(c.trim(), "").trim()
            if (isHttpUrl(cleaned) && !isSocialOrAdUrl(cleaned) && !isVodUrl(cleaned)) {
                out.add(cleaned)
            }
        }
        return out.distinct()
    }

    private fun extractFromHtml(
        html: String,
        baseUrl: String,
        sec: Ac24Section,
        catHint: String,
        byId: Map<String, Ac24Section>,
        byIdGo: Map<String, Ac24Section>,
        parentCat: ConcurrentHashMap<String, String>,
        outPlaylists: MutableList<Triple<String, String, Ac24Section>>,
        outIframes: MutableList<Triple<String, String, Ac24Section>>?
    ): List<Channel> {
        val out = ArrayList<Channel>()
        val extraHeaders = buildHeaderMap(sec.ua, sec.headers)
        val cleanCat = cleanCategoryLabel(catHint)

        // 1) Link interni AppCreator24 go:<idgo> e goid:<id> -> propagano il titolo come categoria padre
        if (cleanCat.isNotEmpty() && !isGenericMenuTitle(cleanCat)) {
            for (m in goLinkRe.findAll(html)) {
                val target = byIdGo[m.groupValues[1].lowercase(Locale.ROOT)]
                if (target != null) parentCat.putIfAbsent(target.id, cleanCat)
            }
            for (m in goIdLinkRe.findAll(html)) {
                val target = byId[m.groupValues[1]]
                if (target != null) parentCat.putIfAbsent(target.id, cleanCat)
            }
        }

        // 2) Configurazioni PlayerJS / array JSON inline
        for (m in playerJsArrayRe.findAll(html)) {
            val arrText = m.groupValues[1]
            val parsed = parsePlayerJsPlaylist(arrText, catHint, sec.logo, extraHeaders)
            out.addAll(parsed)
        }

        val seenUrls = HashSet<String>()
        for (ch in out) seenUrls.add(ch.url.substringBefore('|'))

        // 3) Tag <a href="..."> con testo/immagine (tipici delle griglie canali AppCreator24 HTML)
        for (m in anchorRe.findAll(html)) {
            val attrs = m.groupValues[1]
            val inner = m.groupValues[2]
            val rawHref = hrefAttrRe.find(attrs)?.groupValues?.get(1)?.trim() ?: continue
            val resolved = resolveUrl(baseUrl, rawHref) ?: continue
            if (!isHttpUrl(resolved) || isSocialOrAdUrl(resolved) || isStaticAsset(resolved)) continue

            val label = htmlEntityDecode(
                htmlTagRe.replace(inner, " ").replace(multiSpaceRe, " ").trim()
                    .ifEmpty { titleAttrRe.find(attrs)?.groupValues?.get(1).orEmpty() }
                    .ifEmpty { titleAttrRe.find(inner)?.groupValues?.get(1).orEmpty() }
            ).trim()
            val logo = imgSrcRe.find(inner)?.groupValues?.get(1)?.let { resolveUrl(baseUrl, it) }.orEmpty()
                .ifEmpty { sec.logo }

            when {
                isPlaylistOrXtreamUrl(resolved) -> {
                    outPlaylists.add(Triple(resolved, label.ifEmpty { catHint }, sec))
                }
                isDirectStreamUrl(resolved) && !isVodUrl(resolved) -> {
                    if (seenUrls.add(resolved)) {
                        val ch = buildDirectChannel(
                            rawTitle = label.ifEmpty { guessNameFromUrl(resolved, sec.title) },
                            catHint = catHint,
                            logo = logo,
                            rawUrl = resolved,
                            headers = extraHeaders
                        )
                        if (ch != null) out.add(ch)
                    }
                }
            }
        }

        // 4) Attributi data-url / data-src / src e assegnazioni JS file/source/hlsUrl
        for (regex in listOf(dataUrlAttrRe, playerJsSingleRe)) {
            for (m in regex.findAll(html)) {
                val u = unescapeJsUrl(m.groupValues[1])
                if (!isHttpUrl(u) || isSocialOrAdUrl(u) || isStaticAsset(u)) continue
                when {
                    isPlaylistOrXtreamUrl(u) -> outPlaylists.add(Triple(u, catHint, sec))
                    isDirectStreamUrl(u) && !isVodUrl(u) && seenUrls.add(u) -> {
                        val title = guessNameFromUrl(u, sec.title)
                        buildDirectChannel(title, catHint, sec.logo, u, extraHeaders)?.let { out.add(it) }
                    }
                }
            }
        }

        // 5) Scan grezzo di eventuali URL .m3u8 / .mpd / .m3u / get.php / player_api.php nello script/HTML
        for (m in rawStreamUrlRe.findAll(html)) {
            val u = unescapeJsUrl(m.value)
            if (!isHttpUrl(u) || isSocialOrAdUrl(u) || isStaticAsset(u)) continue
            when {
                isPlaylistOrXtreamUrl(u) -> outPlaylists.add(Triple(u, catHint, sec))
                isDirectStreamUrl(u) && !isVodUrl(u) && seenUrls.add(u) -> {
                    val title = guessNameFromUrl(u, sec.title)
                    buildDirectChannel(title, catHint, sec.logo, u, extraHeaders)?.let { out.add(it) }
                }
            }
        }

        // 6) Raccoglie eventuali <iframe> embed (solo se non abbiamo già trovato canali in questa pagina)
        if (outIframes != null && out.isEmpty()) {
            for (m in iframeSrcRe.findAll(html)) {
                val rawSrc = m.groupValues[1].trim()
                val resolved = resolveUrl(baseUrl, rawSrc) ?: continue
                if (!isHttpUrl(resolved) || isSocialOrAdUrl(resolved) || isStaticAsset(resolved)) continue
                outIframes.add(Triple(resolved, baseUrl, sec))
            }
        }

        return out
    }

    private fun extractDirectStreamsFromEmbed(
        html: String,
        embedUrl: String,
        titleHint: String,
        catHint: String,
        logo: String,
        headers: Map<String, String>
    ): List<Channel> {
        val out = ArrayList<Channel>()
        val seen = HashSet<String>()
        for (m in playerJsArrayRe.findAll(html)) {
            out.addAll(parsePlayerJsPlaylist(m.groupValues[1], catHint, logo, headers))
        }
        for (ch in out) seen.add(ch.url.substringBefore('|'))
        for (regex in listOf(playerJsSingleRe, rawStreamUrlRe)) {
            for (m in regex.findAll(html)) {
                val u = unescapeJsUrl(if (m.groups.size > 1 && m.groups[1] != null) m.groupValues[1] else m.value)
                if (!isHttpUrl(u) || isSocialOrAdUrl(u) || isStaticAsset(u) || isVodUrl(u)) continue
                if (!isDirectStreamUrl(u)) continue
                if (seen.add(u)) {
                    val title = titleHint.ifBlank { guessNameFromUrl(u, "") }
                    buildDirectChannel(title, catHint, logo, u, headers)?.let { out.add(it) }
                }
            }
        }
        return out
    }

    private fun extractFromCardItems(
        map: Map<String, String>,
        sec: Ac24Section,
        catHint: String,
        cadRep: String?,
        outPlaylists: MutableList<Triple<String, String, Ac24Section>>
    ): List<Channel> {
        if (sec.itemIds.isEmpty()) return emptyList()
        val out = ArrayList<Channel>()
        val extraHeaders = buildHeaderMap(sec.ua, sec.headers)
        for (itemId in sec.itemIds) {
            val title = map["it${itemId}_tit1"].orEmpty().trim()
            val urlRaw = decodeAc24String(map["it${itemId}_fcab_url"], cadRep)
            val txt = map["it${itemId}_txt"].orEmpty()
            val candidates = ArrayList<String>()
            if (isHttpUrl(urlRaw)) candidates.add(urlRaw)
            for (m in rawStreamUrlRe.findAll(txt)) candidates.add(unescapeJsUrl(m.value))
            for (u in candidates.distinct()) {
                if (isSocialOrAdUrl(u) || isStaticAsset(u)) continue
                when {
                    isPlaylistOrXtreamUrl(u) -> outPlaylists.add(Triple(u, title.ifEmpty { catHint }, sec))
                    isDirectStreamUrl(u) && !isVodUrl(u) -> {
                        buildDirectChannel(title.ifEmpty { sec.title }, catHint, sec.logo, u, extraHeaders)?.let { out.add(it) }
                    }
                }
            }
        }
        return out
    }

    // ---------- 3) Playlist remote (Xtream API, M3U streaming, JSON PlayerJS) ----------

    private fun fetchRemotePlaylist(
        url: String,
        catHint: String,
        defaultLogo: String,
        headers: Map<String, String>
    ): List<Channel> {
        val creds = parseXtreamCreds(url)
        if (creds != null) {
            val fromApi = fetchXtreamLive(creds)
            if (fromApi.isNotEmpty()) return fromApi
        }
        val reqHdrs = LinkedHashMap<String, String>().apply {
            put("User-Agent", headers["User-Agent"] ?: UA_BROWSER)
            put("Accept", "*/*")
            put("Accept-Encoding", "gzip")
            put("Cache-Control", "no-cache")
            headers.forEach { (k, v) -> put(k, v) }
        }
        return openGetStream(url, reqHdrs, 10_000, 22_000) { rawStream ->
            val limited = LimitedInputStream(rawStream, MAX_M3U_BYTES)
            val br = BufferedReader(InputStreamReader(limited, Charsets.UTF_8), 16 * 1024)
            br.mark(4096)
            val peekBuf = CharArray(512)
            val n = br.read(peekBuf)
            if (n <= 0) return@openGetStream emptyList()
            br.reset()
            val head = String(peekBuf, 0, n).removePrefix("\uFEFF").trimStart()
            when {
                head.startsWith("#EXTM3U", ignoreCase = true) || head.startsWith("#EXTINF", ignoreCase = true) -> {
                    parseM3uReader(br, defaultCategory = cleanCategoryLabel(catHint))
                }
                head.startsWith("[") || head.startsWith("{") -> {
                    val sb = StringBuilder()
                    val buf = CharArray(8192)
                    var total = 0
                    while (total < MAX_TEXT_BYTES) {
                        val r = br.read(buf)
                        if (r <= 0) break
                        sb.append(buf, 0, r)
                        total += r
                    }
                    parsePlayerJsPlaylist(sb.toString(), catHint, defaultLogo, headers)
                }
                else -> {
                    // Può essere un elenco testuale semplice o M3U senza intestazione #EXTM3U
                    parseM3uReader(br, defaultCategory = cleanCategoryLabel(catHint))
                }
            }
        } ?: emptyList()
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
                val k = (try { URLDecoder.decode(pair.substring(0, eq), "UTF-8") } catch (_: Exception) { pair.substring(0, eq) }).lowercase(Locale.ROOT)
                val v = try { URLDecoder.decode(pair.substring(eq + 1), "UTF-8") } catch (_: Exception) { pair.substring(eq + 1) }
                params[k] = v
            }
            val user = params["username"] ?: params["user"] ?: ""
            val pass = params["password"] ?: params["pass"] ?: ""
            if (user.isBlank() || pass.isBlank()) return null
            XtreamCreds("${u.protocol}://${u.authority}".trimEnd('/'), user, pass)
        } catch (_: Exception) {
            null
        }
    }

    private fun fetchXtreamLive(creds: XtreamCreds): List<Channel> {
        val hdrs = mapOf(
            "User-Agent" to UA_BROWSER,
            "Accept" to "application/json,text/plain,*/*",
            "Accept-Encoding" to "gzip"
        )
        val catUrl = "${creds.baseUrl}/player_api.php?username=${encodeQuery(creds.username)}" +
            "&password=${encodeQuery(creds.password)}&action=get_live_categories"
        val catsBody = httpGetText(catUrl, hdrs, 8_000, 15_000, MAX_TEXT_BYTES)
        val allCats = parseCategoriesJson(catsBody)
        val selectedCats = selectItalianCategories(allCats)
        if (allCats.isNotEmpty() && selectedCats.isEmpty()) return emptyList()
        val catNames = selectedCats.associate { it.id to it.name }

        val out = ArrayList<Channel>()
        if (selectedCats.isNotEmpty() && selectedCats.size <= MAX_DIRECT_CAT_CALLS) {
            for (cat in selectedCats) {
                if (out.size >= MAX_CHANNELS_PER_PLAYLIST) break
                val stUrl = "${creds.baseUrl}/player_api.php?username=${encodeQuery(creds.username)}" +
                    "&password=${encodeQuery(creds.password)}&action=get_live_streams&category_id=${encodeQuery(cat.id)}"
                val batch = openGetStream(stUrl, hdrs, 8_000, 18_000) { stream ->
                    parseXtreamLiveReader(stream, creds, cat.id, catNames, MAX_CHANNELS_PER_PLAYLIST - out.size)
                } ?: emptyList()
                out.addAll(batch)
            }
            if (out.isNotEmpty()) return out
        }

        val allUrl = "${creds.baseUrl}/player_api.php?username=${encodeQuery(creds.username)}" +
            "&password=${encodeQuery(creds.password)}&action=get_live_streams"
        return openGetStream(allUrl, hdrs, 8_000, 20_000) { stream ->
            parseXtreamLiveReader(stream, creds, null, catNames, MAX_CHANNELS_PER_PLAYLIST)
        } ?: emptyList()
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

    private fun parseXtreamLiveReader(
        input: InputStream,
        creds: XtreamCreds,
        forcedCategoryId: String?,
        allowedCatNames: Map<String, String>,
        limit: Int
    ): List<Channel> {
        val br = BufferedReader(InputStreamReader(input, Charsets.UTF_8), 16 * 1024)
        br.mark(2)
        val first = br.read()
        if (first != -1 && first != 0xFEFF) br.reset()
        if (first == -1) return emptyList()

        val livePrefix = "${creds.baseUrl}/live/${encodeSegment(creds.username)}/${encodeSegment(creds.password)}/"
        val explicitOut = ArrayList<Channel>()
        val genericOut = ArrayList<Channel>()
        var sawForeign = false

        val reader = JsonReader(br)
        reader.isLenient = true
        try {
            if (reader.peek() == JsonToken.BEGIN_ARRAY) {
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
                            "category_id" -> {
                                val c = readScalarString(reader)
                                if (c.isNotEmpty()) catId = c
                            }
                            else -> reader.skipValue()
                        }
                    }
                    reader.endObject()
                    if (streamId.isEmpty() || name.isEmpty() || isAdult(name) || isSeparatorChannel(name)) continue
                    val encId = encodeSegment(streamId)
                    val hls = "$livePrefix$encId.m3u8"
                    val ts = "$livePrefix$encId.ts"
                    if (allowedCatNames.isNotEmpty()) {
                        val catName = allowedCatNames[catId] ?: forcedCategoryId?.let { allowedCatNames[it] } ?: continue
                        if (explicitOut.size >= limit) {
                            if (forcedCategoryId != null) break
                            continue
                        }
                        buildDirectChannel(name, catName, icon, hls, emptyMap())
                            ?.copy(fallbacks = listOf(ts))
                            ?.let { explicitOut.add(it) }
                    } else {
                        val isIt = isExplicitItalianName(name)
                        if (isIt && explicitOut.size < limit) {
                            buildDirectChannel(name, "", icon, hls, emptyMap())
                                ?.copy(fallbacks = listOf(ts))
                                ?.let { explicitOut.add(it) }
                        } else if (isExplicitForeign(name)) {
                            sawForeign = true
                        } else if (genericOut.size < limit) {
                            buildDirectChannel(name, "", icon, hls, emptyMap())
                                ?.copy(fallbacks = listOf(ts))
                                ?.let { genericOut.add(it) }
                        }
                    }
                }
                reader.endArray()
            }
        } catch (_: Exception) {
        } finally {
            try { reader.close() } catch (_: Exception) {}
        }

        if (allowedCatNames.isNotEmpty() || forcedCategoryId != null) return explicitOut
        return if (explicitOut.isNotEmpty() && sawForeign) explicitOut else explicitOut + genericOut
    }

    private fun parseM3uText(text: String, defaultCategory: String): List<Channel> =
        parseM3uReader(BufferedReader(java.io.StringReader(text)), defaultCategory)

    private fun parseM3uReader(br: BufferedReader, defaultCategory: String): List<Channel> {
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

        br.use { reader ->
            while (linesRead < MAX_M3U_LINES) {
                val raw = reader.readLine() ?: break
                linesRead++
                val l = raw.trim().removePrefix("\uFEFF")
                if (l.isEmpty()) continue
                if (l.startsWith("#EXTINF", ignoreCase = true)) {
                    name = if (l.contains(',')) l.substringAfterLast(',').trim() else ""
                    group = groupRe.find(l)?.groupValues?.get(1)?.trim() ?: ""
                    logo = logoRe.find(l)?.groupValues?.get(1)?.trim() ?: ""
                    ua = ""; ref = ""; origin = ""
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
                    val curGroup = group.ifEmpty { defaultCategory }
                    val curLogo = logo
                    val curUa = ua
                    val curRef = ref
                    val curOrigin = origin
                    name = ""; group = ""; logo = ""; ua = ""; ref = ""; origin = ""

                    if (!isHttpUrl(rawUrl) || isVodUrl(rawUrl) || isSocialOrAdUrl(rawUrl)) continue
                    if (curName.isEmpty() || isAdult(curName) || isAdult(curGroup) || isSeparatorChannel(curName)) continue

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
                    if (isIt && explicitOut.size >= MAX_CHANNELS_PER_PLAYLIST) continue
                    if (!isIt && genericOut.size >= MAX_CHANNELS_PER_PLAYLIST) continue

                    val hdrs = LinkedHashMap<String, String>(3)
                    if (curUa.isNotEmpty()) hdrs["User-Agent"] = curUa
                    if (curRef.isNotEmpty()) hdrs["Referer"] = curRef
                    if (curOrigin.isNotEmpty()) hdrs["Origin"] = curOrigin

                    val ch = buildDirectChannel(curName, curGroup, curLogo, rawUrl, hdrs) ?: continue
                    if (isIt) explicitOut.add(ch) else genericOut.add(ch)
                }
            }
        }

        // Se la playlist è multi-paese (ha canali esteri), tiene solo quelli italiani; altrimenti tutti (playlist IT dedicata)
        return if (sawForeign && explicitOut.isNotEmpty()) explicitOut else explicitOut + genericOut
    }

    // ---------- 4) Costruzione canale, filtri e normalizzazione ----------

    private fun buildDirectChannel(
        rawTitle: String,
        catHint: String,
        logo: String,
        rawUrl: String,
        headers: Map<String, String>
    ): Channel? {
        if (isAdult(rawTitle) || isAdult(catHint) || isSeparatorChannel(rawTitle)) return null
        val cleaned = cleanChannelName(rawTitle)
        if (cleaned.isEmpty()) return null
        val group = cleanCategoryLabel(catHint)
        val playUrl = attachHeaders(rawUrl, headers)
        return Categorizer.build(cleaned, group, logo, playUrl, sourceRank = SOURCE_RANK)
    }

    private fun buildHeaderMap(ua: String, list: List<Pair<String, String>>): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        if (ua.isNotBlank()) out["User-Agent"] = ua.trim()
        for ((k, v) in list) {
            if (k.isNotBlank() && v.isNotBlank()) out[k.trim()] = v.trim()
        }
        return out
    }

    private fun attachHeaders(url: String, headers: Map<String, String>): String {
        if (headers.isEmpty() || url.contains('|')) return url
        val parts = ArrayList<String>(headers.size)
        for ((k, v) in headers) {
            if (k.equals("User-Agent", true) || k.equals("Referer", true) || k.equals("Origin", true) || k.equals("Cookie", true)) {
                parts.add("$k=${URLEncoder.encode(v, "UTF-8")}")
            }
        }
        return if (parts.isEmpty()) url else "$url|${parts.joinToString("&")}"
    }

    private fun isHttpUrl(s: String): Boolean =
        s.startsWith("http://", ignoreCase = true) || s.startsWith("https://", ignoreCase = true)

    private fun isSocialOrAdUrl(url: String): Boolean = socialOrSkipHostRe.containsMatchIn(url)

    private fun isStaticAsset(url: String): Boolean = staticAssetRe.containsMatchIn(url.substringBefore('#'))

    private fun isVodUrl(url: String): Boolean {
        val clean = url.substringBefore('|').substringBefore('?').lowercase(Locale.ROOT)
        return "/movie/" in clean || "/series/" in clean || vodExtRe.containsMatchIn(clean)
    }

    private fun isPlaylistOrXtreamUrl(url: String): Boolean {
        val low = url.substringBefore('|').lowercase(Locale.ROOT)
        if ("get.php" in low || "player_api.php" in low || "type=m3u" in low) return true
        val pathOnly = low.substringBefore('?')
        if (pathOnly.endsWith(".m3u") || pathOnly.endsWith(".json")) return true
        if (pathOnly.endsWith(".txt") && ("playlist" in low || "iptv" in low || "lista" in low || "canali" in low)) return true
        return false
    }

    private fun isDirectStreamUrl(url: String): Boolean {
        val clean = url.substringBefore('|').substringBefore('#')
        return streamExtRe.containsMatchIn(clean) || streamKwRe.containsMatchIn(clean)
    }

    private fun isGenericMenuTitle(title: String): Boolean {
        val low = normalizeForMatch(title)
        return low in setOf("home", "menu", "inizio", "start", "principale", "nerozone", "nerozone lite", "info", "contatti", "chat", "impostazioni", "disclaimer")
    }

    private fun guessNameFromUrl(url: String, fallback: String): String {
        if (fallback.isNotBlank() && !isGenericMenuTitle(fallback)) return fallback
        return try {
            val seg = URL(url.substringBefore('|')).path
                .split('/')
                .lastOrNull { it.isNotBlank() && !it.equals("index.m3u8", true) && !it.equals("master.m3u8", true) && !it.equals("mono.m3u8", true) && !it.equals("playlist.m3u8", true) }
                .orEmpty()
                .substringBefore('.')
                .replace('_', ' ')
                .replace('-', ' ')
                .trim()
            seg.ifBlank { fallback }
        } catch (_: Exception) {
            fallback
        }
    }

    private fun unescapeJsUrl(raw: String): String =
        raw.replace("\\/", "/").replace("\\u0026", "&").replace("&amp;", "&").trim()

    private fun resolveUrl(baseUrl: String, href: String): String? {
        val h = href.trim()
        if (h.isEmpty() || h.startsWith("#") || h.startsWith("javascript:", true) || h.startsWith("mailto:", true) || h.startsWith("tel:", true)) {
            return null
        }
        return try {
            when {
                isHttpUrl(h) -> h
                h.startsWith("//") -> (URI(baseUrl).scheme ?: "https") + ":" + h
                else -> URI(baseUrl).resolve(h).toString()
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun originOf(url: String): String? = try {
        val u = URI(url)
        if (u.scheme != null && u.host != null) "${u.scheme}://${u.authority}" else null
    } catch (_: Exception) {
        null
    }

    private fun htmlEntityDecode(s: String): String = s
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&apos;", "'")
        .replace("&nbsp;", " ")

    private fun normalizeForMatch(s: String): String =
        diacriticsRe.replace(Normalizer.normalize(s, Normalizer.Form.NFD), "")
            .lowercase(Locale.ROOT)
            .replace('\u2019', '\'')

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

    private fun isAdult(s: String): Boolean =
        s.isNotEmpty() && ("\uD83D\uDD1E" in s || adultRe.containsMatchIn(normalizeForMatch(s)))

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

    private fun selectItalianCategories(cats: List<XtreamCat>): List<XtreamCat> {
        val nonAdult = cats.filter { !isAdult(it.name) }
        if (nonAdult.isEmpty()) return emptyList()
        val explicitIt = nonAdult.filter { isExplicitItalianCat(it.name) }
        if (explicitIt.isNotEmpty()) return explicitIt
        val hasForeign = nonAdult.any { isExplicitForeign(it.name) }
        return if (!hasForeign) nonAdult else emptyList()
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

    private fun budgetExpired(startedAt: Long): Boolean =
        System.currentTimeMillis() - startedAt > REFRESH_BUDGET_MS

    // ---------- 5) Cache su disco ----------

    @Synchronized
    private fun loadCache(cacheDir: File) {
        if (memCatalog != null && memSources != null) return
        val f = File(cacheDir, CACHE_FILE)
        if (!f.exists()) return
        try {
            val root = JSONObject(f.readText(Charsets.UTF_8))
            root.optString("aid", "").takeIf { it.length == 16 }?.let { savedAid = it }
            root.optLong("idusu", 0L).takeIf { it > 0L }?.let { savedIdUsu = it }
            root.optString("cod_g", "").takeIf { it.isNotBlank() }?.let { savedCodG = it }

            val sArr = root.optJSONArray("sources") ?: JSONArray()
            val sources = ArrayList<SourceInfo>(sArr.length())
            for (i in 0 until sArr.length()) {
                val o = sArr.optJSONObject(i) ?: continue
                sources.add(
                    SourceInfo(
                        id = o.optString("id", i.toString()),
                        title = o.optString("t", "Sezione ${i + 1}"),
                        kind = o.optString("k", "Stream"),
                        url = o.optString("u", ""),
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
            memSources = sources
            memCatalog = channels
            if (sources.isNotEmpty() || channels.isNotEmpty()) {
                diag = "${sources.size} fonti NeroZone Lite (cache) · ${channels.size} canali"
            }
        } catch (_: Exception) {
        }
    }

    private fun saveCache(cacheDir: File, channels: List<Channel>, sources: List<SourceInfo>) {
        try {
            val sArr = JSONArray()
            for (s in sources) {
                sArr.put(
                    JSONObject()
                        .put("id", s.id)
                        .put("t", s.title)
                        .put("k", s.kind)
                        .put("u", s.url)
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
                .put("aid", savedAid)
                .put("idusu", savedIdUsu)
                .put("cod_g", savedCodG)
                .put("sources", sArr)
                .put("channels", cArr)
            File(cacheDir, CACHE_FILE).writeText(root.toString(), Charsets.UTF_8)
        } catch (_: Exception) {
        }
    }

    // ---------- 6) Utilità HTTP / Stream ----------

    private fun encodeSegment(s: String): String =
        URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    private fun encodeQuery(s: String): String =
        URLEncoder.encode(s, "UTF-8")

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
        maxBytes: Int
    ): String? = openGetStream(url, headers, connectMs, readMs) { stream ->
        val limited = LimitedInputStream(stream, maxBytes.toLong())
        BufferedReader(InputStreamReader(limited, Charsets.UTF_8), 8192).use { it.readText() }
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
