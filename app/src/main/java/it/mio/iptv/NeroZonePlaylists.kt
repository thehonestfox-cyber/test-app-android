package it.mio.iptv

import android.util.Base64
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
 * Funzionamento completo (v2):
 *  1. Replica la chiamata `config.php` di NeroZone Lite (`idapp=3634278`, `v=202`, `vname=9.8`,
 *     `pn=iptv.apupl`, `User-Agent: Android Vinebre Software`) con fallback su `config.e-droid3.net`.
 *  2. Decodifica `[chiave=valore]` e decifra URL, playlist e licenze DRM protette con `@y@` + `cr` (`CAD_REP_ORIG`).
 *  3. Supporta tutti i tipi di sezione dell'app:
 *     - `T_VIDEO` (6) / `T_RADIO` (7): flussi diretti (inclusi header `@@Y@@`/`@@X@@` e DRM `_i3`/`_li`/`_hd`),
 *       playlist JSON PlayerJS (`_pl` e `playerjs_configs/c3634278.txt`), playlist M3U o server Xtream;
 *     - `T_HTML` (2): HTML inline o da `html.e-droid.net/html/get_html.php?ida=3634278&ids=...`, con supporto per
 *       link `intent://`, `wvc-x-callback://`, `vlc://`, `go:`/`goid:`, `<video><source>`, `hls.loadSource`,
 *       Clappr/JWPlayer/PlayerJS, `atob(...)` base64, array JSON inline, iframe e crawl 1-livello di pagine canale;
 *     - `T_URL` (1): rilevamento `Content-Type` per stream diretti/redirect (senza scaricare MB di video),
 *       playlist M3U/Xtream/JSON o pagine web con player/elenchi canali;
 *     - `T_CARD` (14): scarica le card paginate da `/srv/obtener_cards.php?idusu=...&ind_ini=...&idsec=...`;
 *     - `T_ANDROID` (3): legge gli `AndItem` (`it<id>_*`) da `config.php`;
 *     - `T_MENU` (12) / `T_MENU_ULTIMAS` (22): propaga i titoli dei menu come categorie dei canali figli.
 *  4. Preserva integralmente le categorie italiane (inclusi Sky, Sky Sport, Sky Cinema, DAZN, Primafila, Sport,
 *     Cinema, Intrattenimento, Documentari, Bambini) senza scartarle quando convivono con RAI/Mediaset o con
 *     singoli canali internazionali (es. France 24 / BBC), e supporta `#KODIPROP` ClearKey/Widevine nelle M3U.
 *  5. Deduplica tramite [MandraStreams.mergeChannels] e salva la cache locale (`nerozone_v2.json`).
 */
object NeroZonePlaylists {
    private const val TAG = "NeroZonePlaylists"
    private const val CACHE_FILE = "nerozone_v2.json"
    private const val LEGACY_CACHE_V1 = "nerozone_v1.json"
    private const val REFRESH_MS = 15 * 60_000L
    private const val SOURCE_RANK = 2

    private const val ID_APP = 3634278
    private const val V_SOURCE = 202
    private const val V_NAME = "9.8"
    private const val PKG_NAME = "iptv.apupl"
    private const val UA_AC24 = "Android Vinebre Software"
    private const val UA_BROWSER =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/135.0.0.0 Mobile Safari/537.36"

    private const val CAD_REP_ORIG =
        " !#$%&()+,-./023456789:;<=>?ABCDEFGHIJKLMNOPQRSTUVWXYZ[^_abcdefghijklmnopqrstuvwxz{}~"

    // Costanti Seccion.tipo di AppCreator24 (verificate da Liptv/apupl/Seccion;)
    private const val T_URL = 1
    private const val T_HTML = 2
    private const val T_ANDROID = 3
    private const val T_VIDEO = 6
    private const val T_RADIO = 7
    private const val T_RSS = 8
    private const val T_MENU = 12
    private const val T_CARD = 14
    private const val T_MENU_ULTIMAS = 22

    // Budget e cap generosi con alto parallelismo per non tagliare nessuna sezione (Sky, Sport, Cinema, ecc.)
    private const val REFRESH_BUDGET_MS = 90_000L
    private const val MAX_HTML_FETCHES = 250
    private const val MAX_CARD_FETCHES = 40
    private const val MAX_CARD_PAGES = 5
    private const val MAX_PAGE_FETCHES = 120
    private const val MAX_LINK_PAGES = 120
    private const val MAX_PLAYLIST_FETCHES = 40
    private const val MAX_IFRAME_FETCHES = 80
    private const val MAX_CHANNELS_PER_PLAYLIST = 8000
    private const val MAX_DIRECT_CAT_CALLS = 60
    private const val MAX_M3U_BYTES = 28L * 1024L * 1024L
    private const val MAX_M3U_LINES = 350_000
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
        val drmType: Int,
        val drmLicense: String,
        val drmHeaders: List<Pair<String, String>>,
        val tipoPlayer: Int,
        val html: String,
        val childIds: List<String>,
        val logo: String,
        val itemIds: List<String>
    )

    private data class PendingLinkPage(
        val url: String,
        val title: String,
        val catHint: String,
        val logo: String,
        val referer: String,
        val sec: Ac24Section
    )

    private data class SmartFetchResult(
        val finalUrl: String,
        val isStream: Boolean,
        val text: String?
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
        """(?i)(t\.me|telegram\.me|telegram\.org|wa\.me|whatsapp\.com|facebook\.com|fb\.com|instagram\.com|twitter\.com|x\.com|tiktok\.com|paypal\.com|paypal\.me|ko-fi\.com|buymeacoffee\.com|patreon\.com|play\.google\.com|appcreator24\.com|doubleclick\.net|googlesyndication\.com|googleadservices\.com|admob\.com|facebook\.net|applovin\.com|unity3d\.com|startapp|appnext|wortise|mbridge|vungle|ogury|chartboost|inmobi|ironsource|fyber|cloudflareinsights|googletagmanager|google-analytics|privacy\.e-droid|join-app\.net|fonts\.googleapis\.com|fonts\.gstatic\.com|cdnjs\.cloudflare\.com|cdn\.jsdelivr\.net|unpkg\.com|w3\.org|schema\.org)"""
    )
    private val vodExtRe = Regex("""\.(mp4|mkv|avi|mov|wmv|flv|webm|m4v)$""", RegexOption.IGNORE_CASE)
    private val streamExtRe = Regex("""\.(m3u8|ts|mpd|flv|aac|mp3|pls|isml)(\?|$|/)""", RegexOption.IGNORE_CASE)
    private val staticAssetRe = Regex(
        """\.(png|jpe?g|gif|webp|svg|ico|css|js|woff2?|ttf|eot|otf|pdf|apk|zip|rar|xml)(\?|$)""",
        RegexOption.IGNORE_CASE
    )
    private val streamKwRe = Regex(
        """(?i)(/live/|/play/|/stream/|/hls/|/dash/|/manifest|chunklist|playlist\.m3u8|index\.m3u8|mono\.m3u8|master\.m3u8|\.isml/)"""
    )
    // URL Xtream live numerici senza /live/ e senza estensione: http(s)://host[:port]/user/pass/12345
    private val xtreamNumericStreamRe = Regex(
        """^https?://[^/\s]+/[^/\s?#]{2,}/[^/\s?#]{2,}/\d+(?:\.(?:m3u8|ts))?(?:\?.*)?$""",
        RegexOption.IGNORE_CASE
    )

    private val goLinkRe = Regex("""(?i)(?:https?://)?go:([A-Za-z0-9_.\-]+)""")
    private val goIdLinkRe = Regex("""(?i)(?:https?://)?goid:(\d+)""")
    private val intentUrlRe = Regex("""intent://[^\s"'<>`]+#Intent;[^\s"'<>`]*;end""", RegexOption.IGNORE_CASE)
    private val wvcUrlRe = Regex("""wvc-x-callback://[^\s"'<>`]+""", RegexOption.IGNORE_CASE)
    private val vlcSchemeRe = Regex("""(?:vlc|mxplayer|nsplayer|networkstream)://(https?://[^\s"'<>`]+)""", RegexOption.IGNORE_CASE)

    private val anchorRe = Regex("""<a\b([^>]*)>([\s\S]*?)</a>""", RegexOption.IGNORE_CASE)
    private val hrefAttrRe = Regex("""\bhref\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
    private val titleAttrRe = Regex("""\b(?:title|aria-label|data-title|data-name|data-channel|alt)\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
    private val imgSrcRe = Regex("""<img\b[^>]*\bsrc\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
    private val htmlTagRe = Regex("""<[^>]+>""")
    private val dataUrlAttrRe = Regex(
        """\b(?:data-url|data-src|data-stream|data-file|data-href|data-link|data-video|data-hls|data-mpd|src)\s*=\s*["'](https?://[^"'\s<>]+)["']""",
        RegexOption.IGNORE_CASE
    )
    private val onclickUrlRe = Regex(
        """\bonclick\s*=\s*["'][^"']*?((?:https?|intent|wvc-x-callback|vlc)://[^"'\s<>)]+)""",
        RegexOption.IGNORE_CASE
    )
    private val sourceTagRe = Regex("""<source\b[^>]*\bsrc\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
    private val iframeSrcRe = Regex("""<iframe\b[^>]*\bsrc\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
    private val playerJsArrayRe = Regex(
        """(?i)\b(?:file|playlist|sources?|channels?|streams?|canali|lista)\s*[:=]\s*(\[[\s\S]{10,250000}?\])"""
    )
    private val playerJsSingleRe = Regex(
        """(?i)(?:\b(?:file|source|src|stream_url|streamUrl|videoUrl|hlsUrl|dashUrl|manifestUri|mpdUrl|channelUrl|url)\s*[:=]|loadSource\s*\(|open\s*\()\s*["'](https?://[^"'\s<>]+)["']"""
    )
    private val clearKeyPairRe = Regex(
        """(?i)(?:clearKeys?|clearkey|drm_key|license_key|key)\s*[:=]\s*["']?([0-9a-f]{32}\s*:\s*[0-9a-f]{32})["']?"""
    )
    private val clearKeyObjRe = Regex(
        """(?i)clearKeys?\s*[:=]\s*\{\s*["']([0-9a-f]{32})["']\s*:\s*["']([0-9a-f]{32})["']\s*\}"""
    )
    private val atobCallRe = Regex("""atob\s*\(\s*["']([A-Za-z0-9+/=_\-]{16,600})["']\s*\)""")
    private val rawStreamUrlRe = Regex(
        """https?://[^\s"'<>\\`]+(?:\.m3u8[^\s"'<>\\`]*|\.mpd[^\s"'<>\\`]*|\.isml/[^\s"'<>\\`]+|/live/[^\s"'<>\\`]+|get\.php\?[^\s"'<>\\`]+|player_api\.php\?[^\s"'<>\\`]+|\.m3u(?:\?[^\s"'<>\\`]+)?)""",
        RegexOption.IGNORE_CASE
    )
    private val rawAnyHttpUrlRe = Regex("""https?://[^\s"'<>\\`,;]+""", RegexOption.IGNORE_CASE)
    private val playerJsQualityTagRe = Regex("""^\[[^\]]{1,24}\]""")
    private val groupRe = Regex("group-title=\"([^\"]*)\"", RegexOption.IGNORE_CASE)
    private val logoRe = Regex("tvg-logo=\"([^\"]*)\"", RegexOption.IGNORE_CASE)

    // Pattern ampi per riconoscere categorie e canali italiani (inclusi TUTTI i pacchetti Sky/DAZN/Sport/Cinema!)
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
        """\b(rai|mediaset|tivusat|tivu sat|digitale terrestre|dtt|sky|sky italia|sky sport|sky cinema|sky calcio|sky uno|sky serie|sky doc|sky bambini|sky intrattenimento|sky primafila|prima fila|primafila|dazn|zona dazn|eurosport|serie a|serie b|serie c|calcio|sportitalia|canali italiani|canali tv|tv italiana|intrattenimento|documentari|bambini|notizie|regionali|nazionali|cinema|sport|musica)\b""",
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
        """\b(rai ?[1-5]|rai ?(news|sport|movie|premium|storia|scuola|gulp|yoyo|play)|canale ?5|italia ?1|italia ?2|rete ?4|la ?7|la ?5|tv ?8|20 ?mediaset|mediaset|iris|cine ?34|focus|top ?crime|giallo|dmax|real ?time|nove|cielo|sportitalia|super ?tennis|sky ?sport|sky ?cinema|sky ?atlantic|sky ?uno|sky ?tg ?24|sky ?arte|sky ?serie|sky ?calcio|sky ?crime|sky ?investigation|sky ?doc|sky ?documentaries|sky ?nature|sky ?bambini|sky ?family|sky ?comedy|sky ?action|sky ?drama|sky ?romance|sky ?suspense|sky ?collection|sky ?hits|sky ?stories|sky ?news|primafila|prima fila|zona ?dazn|dazn|eurosport|motor ?trend|tgcom ?24|tv ?2000|canale ?italia|twenty ?seven|warner ?tv|paramount|boing|cartoonito|k2|frisbee|deakids|boomerang|comedy ?central|discovery|history|national ?geographic|rtl ?102|deejay ?tv|radio ?italia)\b""",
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
     * (diretti, PlayerJS, HTML, Card, pagine web, link 1-livello, playlist M3U, server Xtream e iframe).
     * Da chiamare fuori dal thread UI.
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

            cfgMap["idusu"]?.toLongOrNull()?.let { if (it > 0) savedIdUsu = it }
            cfgMap["cod_g"]?.takeIf { it.isNotBlank() }?.let { savedCodG = it }

            val cadRep = cfgMap["cr"]
            val domCdn = cfgMap["imgs"]?.trim().orEmpty().ifEmpty { "imgs1.e-droid.net" }
            val domSrv = cfgMap["srv"]?.trim().orEmpty().ifEmpty { "srv1.e-droid.net" }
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

            // Statistiche per tipo sezione (mostrate in diagnostica per massima trasparenza)
            val nVid = sections.count { it.tipo == T_VIDEO || it.tipo == T_RADIO }
            val nHtml = sections.count { it.tipo == T_HTML }
            val nUrl = sections.count { it.tipo == T_URL }
            val nCard = sections.count { it.tipo == T_CARD }
            val nAnd = sections.count { it.tipo == T_ANDROID }
            val nMenu = sections.count { it.tipo == T_MENU || it.tipo == T_MENU_ULTIMAS }
            val secSummary = "V:$nVid H:$nHtml U:$nUrl C:$nCard A:$nAnd M:$nMenu"

            val byId = sections.associateBy { it.id }
            val byIdGo = HashMap<String, Ac24Section>()
            for (s in sections) {
                if (s.idgo.isNotBlank()) byIdGo[s.idgo.lowercase(Locale.ROOT)] = s
            }

            // Propaga le categorie padre dai menu su 3 livelli (menu -> sottomenu -> sezione canale)
            val parentCat = ConcurrentHashMap<String, String>()
            for (pass in 0 until 3) {
                for (s in sections) {
                    if ((s.tipo == T_MENU || s.tipo == T_MENU_ULTIMAS) && s.childIds.isNotEmpty()) {
                        val own = cleanCategoryLabel(s.title)
                        val label = if (own.isNotEmpty() && !isGenericMenuTitle(own)) own else parentCat[s.id].orEmpty()
                        if (label.isNotEmpty() && !isGenericMenuTitle(label)) {
                            for (cid in s.childIds) {
                                parentCat.putIfAbsent(cid, label)
                            }
                        }
                    }
                }
            }

            val collected = ArrayList<Channel>()
            val sources = ArrayList<SourceInfo>()
            val visitedPlaylists = ConcurrentHashMap.newKeySet<String>()
            val visitedPages = ConcurrentHashMap.newKeySet<String>()
            val pendingHtmlSections = ArrayList<Ac24Section>()
            val pendingCardSections = ArrayList<Ac24Section>()
            val pendingPageSections = ArrayList<Ac24Section>()
            val pendingLinkPages = ArrayList<PendingLinkPage>()
            val pendingPlaylists = ArrayList<Triple<String, String, Ac24Section>>()
            val pendingIframes = ArrayList<Triple<String, String, Ac24Section>>()

            // Fase 1: estrazione immediata (senza rete extra) da T_VIDEO, T_RADIO, T_HTML inline, T_URL, T_ANDROID, T_CARD
            for (sec in sections) {
                if (isAdult(sec.title) || isAdult(sec.descr)) continue
                val catHint = parentCat[sec.id] ?: ""
                val extraHeaders = buildHeaderMap(sec.ua, sec.headers, sec.drmType, sec.drmLicense, sec.drmHeaders)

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
                        if (sec.url.isNotBlank()) {
                            val decoded = unwrapSpecialLink(sec.url)
                            val targetUrl = decoded?.first ?: sec.url
                            val mergedHdrs = mergeHeaders(extraHeaders, decoded?.second)
                            if (isHttpUrl(targetUrl) && !isSocialOrAdUrl(targetUrl)) {
                                if (isPlaylistOrXtreamUrl(targetUrl)) {
                                    pendingPlaylists.add(Triple(targetUrl, catHint.ifEmpty { sec.title }, sec))
                                } else if (!isVodUrl(targetUrl)) {
                                    val ch = buildDirectChannel(
                                        rawTitle = sec.title,
                                        catHint = catHint,
                                        logo = sec.logo,
                                        rawUrl = targetUrl,
                                        headers = mergedHdrs
                                    )
                                    if (ch != null) {
                                        collected.add(ch)
                                        foundHere++
                                    }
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
                                outIframes = pendingIframes,
                                outLinkPages = pendingLinkPages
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
                        val decoded = unwrapSpecialLink(sec.url)
                        val u = (decoded?.first ?: sec.url).trim()
                        val mergedHdrs = mergeHeaders(extraHeaders, decoded?.second)
                        if (isHttpUrl(u) && !isSocialOrAdUrl(u) && !isStaticAsset(u)) {
                            when {
                                isPlaylistOrXtreamUrl(u) -> {
                                    pendingPlaylists.add(Triple(u, catHint.ifEmpty { sec.title }, sec))
                                }
                                isDirectStreamUrl(u) && !isVodUrl(u) -> {
                                    val ch = buildDirectChannel(sec.title, catHint, sec.logo, u, mergedHdrs)
                                    if (ch != null) {
                                        collected.add(ch)
                                        sources.add(SourceInfo(sec.id, sec.title.ifBlank { "Stream ${sec.id}" }, "Stream", u, 1))
                                    }
                                }
                                else -> {
                                    pendingPageSections.add(sec.copy(url = u))
                                }
                            }
                        }
                    }

                    T_CARD -> {
                        pendingCardSections.add(sec)
                        val inlineCardChs = extractFromAndroidItems(cfgMap, sec, catHint.ifEmpty { sec.title }, cadRep, pendingPlaylists, pendingLinkPages)
                        if (inlineCardChs.isNotEmpty()) {
                            collected.addAll(inlineCardChs)
                            sources.add(SourceInfo(sec.id, sec.title.ifBlank { "Card ${sec.id}" }, "Card", "inline", inlineCardChs.size))
                        }
                    }

                    T_ANDROID -> {
                        val andChs = extractFromAndroidItems(cfgMap, sec, catHint.ifEmpty { sec.title }, cadRep, pendingPlaylists, pendingLinkPages)
                        if (andChs.isNotEmpty()) {
                            collected.addAll(andChs)
                            sources.add(SourceInfo(sec.id, sec.title.ifBlank { "And ${sec.id}" }, "Android", "", andChs.size))
                        }
                    }
                }
            }

            // Fase 2: scarica in parallelo TUTTE le sezioni T_HTML remote da html.e-droid.net/html/get_html.php
            if (pendingHtmlSections.isNotEmpty() && !budgetExpired(startedAt)) {
                val htmlBatch = pendingHtmlSections.take(MAX_HTML_FETCHES)
                val pool = Executors.newFixedThreadPool(minOf(htmlBatch.size, 8))
                val futures = htmlBatch.map { sec ->
                    pool.submit(Callable<Pair<Ac24Section, String>> {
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
                        outIframes = pendingIframes,
                        outLinkPages = pendingLinkPages
                    )
                    if (found.isNotEmpty()) {
                        collected.addAll(found)
                        sources.add(SourceInfo(sec.id, sec.title.ifBlank { "HTML ${sec.id}" }, "HTML", "get_html.php?ids=${sec.id}", found.size))
                    }
                }
                pool.shutdown()
            }

            // Fase 2B: scarica in parallelo le sezioni T_CARD da /srv/obtener_cards.php (paginato!)
            if (pendingCardSections.isNotEmpty() && !budgetExpired(startedAt)) {
                val cardBatch = pendingCardSections.take(MAX_CARD_FETCHES)
                val pool = Executors.newFixedThreadPool(minOf(cardBatch.size, 6))
                val futures = cardBatch.map { sec ->
                    pool.submit(Callable<Pair<Ac24Section, List<String>>> {
                        if (budgetExpired(startedAt)) return@Callable sec to emptyList()
                        sec to fetchCardSectionRaw(domSrv, sec.id)
                    })
                }
                for (f in futures) {
                    val (sec, rawPages) = try { f.get() } catch (_: Exception) { continue }
                    if (rawPages.isEmpty()) continue
                    val catHint = parentCat[sec.id] ?: sec.title
                    val found = extractFromCardsData(
                        rawPages = rawPages,
                        domCdn = domCdn,
                        sec = sec,
                        catHint = catHint,
                        byId = byId,
                        byIdGo = byIdGo,
                        parentCat = parentCat,
                        outPlaylists = pendingPlaylists,
                        outLinkPages = pendingLinkPages
                    )
                    if (found.isNotEmpty()) {
                        collected.addAll(found)
                        sources.add(SourceInfo(sec.id, sec.title.ifBlank { "Card ${sec.id}" }, "Card", "obtener_cards.php?idsec=${sec.id}", found.size))
                    }
                }
                pool.shutdown()
            }

            // Fase 3: scarica in parallelo le sezioni T_URL (con rilevamento Content-Type per stream diretti/redirect!)
            if (pendingPageSections.isNotEmpty() && !budgetExpired(startedAt)) {
                val pageBatch = pendingPageSections
                    .filter { visitedPages.add(it.url) }
                    .take(MAX_PAGE_FETCHES)
                if (pageBatch.isNotEmpty()) {
                    val pool = Executors.newFixedThreadPool(minOf(pageBatch.size, 8))
                    val futures = pageBatch.map { sec ->
                        pool.submit(Callable<Pair<Ac24Section, SmartFetchResult?>> {
                            if (budgetExpired(startedAt)) return@Callable sec to null
                            val hdrs = buildHttpHeaders(sec.ua.ifBlank { UA_BROWSER }, sec.headers)
                            sec to smartHttpFetch(sec.url, hdrs, 7_000, 10_000, MAX_TEXT_BYTES)
                        })
                    }
                    for (f in futures) {
                        val (sec, res) = try { f.get() } catch (_: Exception) { continue }
                        if (res == null) continue
                        val catHint = parentCat[sec.id] ?: sec.title
                        val extraHeaders = buildHeaderMap(sec.ua, sec.headers, sec.drmType, sec.drmLicense, sec.drmHeaders)
                        if (res.isStream) {
                            val ch = buildDirectChannel(sec.title, catHint, sec.logo, res.finalUrl, extraHeaders)
                            if (ch != null) {
                                collected.add(ch)
                                sources.add(SourceInfo(sec.id, sec.title.ifBlank { "Stream ${sec.id}" }, "Stream", res.finalUrl, 1))
                            }
                            continue
                        }
                        val body = res.text ?: continue
                        if (body.isBlank()) continue
                        val trimmed = body.removePrefix("\uFEFF").trim()
                        val found = when {
                            trimmed.startsWith("#EXTM3U", ignoreCase = true) || trimmed.startsWith("#EXTINF", ignoreCase = true) -> {
                                parseM3uText(trimmed, defaultCategory = cleanCategoryLabel(catHint))
                            }
                            trimmed.startsWith("[") || trimmed.startsWith("{") -> {
                                parsePlayerJsPlaylist(trimmed, catHint, sec.logo, extraHeaders)
                            }
                            else -> {
                                extractFromHtml(
                                    html = body,
                                    baseUrl = res.finalUrl,
                                    sec = sec,
                                    catHint = catHint,
                                    byId = byId,
                                    byIdGo = byIdGo,
                                    parentCat = parentCat,
                                    outPlaylists = pendingPlaylists,
                                    outIframes = pendingIframes,
                                    outLinkPages = pendingLinkPages
                                )
                            }
                        }
                        if (found.isNotEmpty()) {
                            collected.addAll(found)
                            sources.add(SourceInfo(sec.id, sec.title.ifBlank { "Web ${sec.id}" }, "Web", res.finalUrl, found.size))
                        }
                    }
                    pool.shutdown()
                }
            }

            // Fase 3B: crawl di 1 livello su pagine canale trovate come <a href="..."> dentro T_HTML / T_URL / T_CARD
            if (pendingLinkPages.isNotEmpty() && !budgetExpired(startedAt)) {
                val linkBatch = pendingLinkPages
                    .filter { visitedPages.add(it.url) }
                    .take(MAX_LINK_PAGES)
                if (linkBatch.isNotEmpty()) {
                    val pool = Executors.newFixedThreadPool(minOf(linkBatch.size, 8))
                    val futures = linkBatch.map { lp ->
                        pool.submit(Callable<Pair<PendingLinkPage, SmartFetchResult?>> {
                            if (budgetExpired(startedAt)) return@Callable lp to null
                            val hdrs = LinkedHashMap<String, String>().apply {
                                put("User-Agent", lp.sec.ua.ifBlank { UA_BROWSER })
                                if (lp.referer.isNotBlank() && isHttpUrl(lp.referer) && !lp.referer.contains("e-droid")) {
                                    put("Referer", lp.referer)
                                }
                                lp.sec.headers.forEach { (k, v) -> put(k, v) }
                            }
                            lp to smartHttpFetch(lp.url, hdrs, 6_000, 9_000, MAX_TEXT_BYTES)
                        })
                    }
                    var linkChannelsFound = 0
                    for (f in futures) {
                        val (lp, res) = try { f.get() } catch (_: Exception) { continue }
                        if (res == null) continue
                        val playHdrs = LinkedHashMap<String, String>().apply {
                            put("User-Agent", lp.sec.ua.ifBlank { UA_BROWSER })
                            if (isHttpUrl(res.finalUrl)) {
                                put("Referer", res.finalUrl)
                                originOf(res.finalUrl)?.let { put("Origin", it) }
                            }
                        }
                        if (res.isStream) {
                            val title = lp.title.ifBlank { guessNameFromUrl(res.finalUrl, lp.sec.title) }
                            val ch = buildDirectChannel(title, lp.catHint, lp.logo, res.finalUrl, playHdrs)
                            if (ch != null) {
                                collected.add(ch)
                                linkChannelsFound++
                            }
                            continue
                        }
                        val body = res.text ?: continue
                        if (body.isBlank()) continue
                        val trimmed = body.removePrefix("\uFEFF").trim()
                        val found = when {
                            trimmed.startsWith("#EXTM3U", ignoreCase = true) || trimmed.startsWith("#EXTINF", ignoreCase = true) -> {
                                parseM3uText(trimmed, defaultCategory = cleanCategoryLabel(lp.catHint))
                            }
                            trimmed.startsWith("[") || trimmed.startsWith("{") -> {
                                parsePlayerJsPlaylist(trimmed, lp.catHint, lp.logo, playHdrs)
                            }
                            else -> {
                                val direct = extractDirectStreamsFromEmbed(
                                    html = body,
                                    titleHint = lp.title.ifBlank { lp.sec.title },
                                    catHint = lp.catHint,
                                    logo = lp.logo,
                                    headers = playHdrs,
                                    outPlaylists = pendingPlaylists,
                                    sec = lp.sec
                                )
                                if (direct.isEmpty()) {
                                    for (m in iframeSrcRe.findAll(body)) {
                                        val r = resolveUrl(res.finalUrl, m.groupValues[1]) ?: continue
                                        if (isHttpUrl(r) && !isSocialOrAdUrl(r) && !isStaticAsset(r)) {
                                            val synthSec = lp.sec.copy(title = lp.title.ifBlank { lp.sec.title }, logo = lp.logo)
                                            pendingIframes.add(Triple(r, res.finalUrl, synthSec))
                                        }
                                    }
                                }
                                direct
                            }
                        }
                        if (found.isNotEmpty()) {
                            collected.addAll(found)
                            linkChannelsFound += found.size
                        }
                    }
                    if (linkChannelsFound > 0) {
                        sources.add(SourceInfo("links", "Pagine canali collegate", "Web", "${linkBatch.size} pagine", linkChannelsFound))
                    }
                    pool.shutdown()
                }
            }

            // Fase 4: scarica in parallelo le playlist M3U / Xtream / JSON scoperte
            if (pendingPlaylists.isNotEmpty() && !budgetExpired(startedAt)) {
                val uniquePl = pendingPlaylists
                    .filter { visitedPlaylists.add(it.first) }
                    .take(MAX_PLAYLIST_FETCHES)
                if (uniquePl.isNotEmpty()) {
                    val pool = Executors.newFixedThreadPool(minOf(uniquePl.size, 4))
                    val futures = uniquePl.map { (plUrl, catHint, sec) ->
                        pool.submit(Callable<Triple<String, Ac24Section, List<Channel>>> {
                            if (budgetExpired(startedAt)) return@Callable Triple(plUrl, sec, emptyList())
                            val chs = fetchRemotePlaylist(
                                plUrl,
                                catHint,
                                sec.logo,
                                buildHeaderMap(sec.ua, sec.headers, sec.drmType, sec.drmLicense, sec.drmHeaders)
                            )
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

            // Fase 5: risolve gli iframe embed player scoperti
            if (pendingIframes.isNotEmpty() && !budgetExpired(startedAt)) {
                val uniqueIf = pendingIframes
                    .filter { visitedPages.add(it.first) }
                    .take(MAX_IFRAME_FETCHES)
                if (uniqueIf.isNotEmpty()) {
                    val pool = Executors.newFixedThreadPool(minOf(uniqueIf.size, 8))
                    val futures = uniqueIf.map { (iframeUrl, referer, sec) ->
                        pool.submit(Callable<Triple<String, Ac24Section, List<Channel>>> {
                            if (budgetExpired(startedAt)) return@Callable Triple(iframeUrl, sec, emptyList())
                            val hdrs = LinkedHashMap<String, String>().apply {
                                put("User-Agent", sec.ua.ifBlank { UA_BROWSER })
                                if (referer.isNotBlank() && isHttpUrl(referer) && !referer.contains("e-droid")) {
                                    put("Referer", referer)
                                    originOf(referer)?.let { put("Origin", it) }
                                }
                            }
                            val res = smartHttpFetch(iframeUrl, hdrs, 6_000, 8_000, MAX_TEXT_BYTES)
                                ?: return@Callable Triple(iframeUrl, sec, emptyList())
                            val catHint = parentCat[sec.id] ?: sec.title
                            val playHdrs = LinkedHashMap<String, String>().apply {
                                put("User-Agent", sec.ua.ifBlank { UA_BROWSER })
                                put("Referer", res.finalUrl)
                                originOf(res.finalUrl)?.let { put("Origin", it) }
                            }
                            if (res.isStream) {
                                val ch = buildDirectChannel(sec.title, catHint, sec.logo, res.finalUrl, playHdrs)
                                return@Callable Triple(iframeUrl, sec, listOfNotNull(ch))
                            }
                            val html = res.text ?: return@Callable Triple(iframeUrl, sec, emptyList())
                            var streams = extractDirectStreamsFromEmbed(html, sec.title, catHint, sec.logo, playHdrs, null, sec)
                            // Supporta anche un secondo livello di iframe annidato (frequente nei player Sky/Sport)
                            if (streams.isEmpty() && !budgetExpired(startedAt)) {
                                for (m in iframeSrcRe.findAll(html).take(2)) {
                                    val nested = resolveUrl(res.finalUrl, m.groupValues[1]) ?: continue
                                    if (!isHttpUrl(nested) || isSocialOrAdUrl(nested) || isStaticAsset(nested)) continue
                                    if (!visitedPages.add(nested)) continue
                                    val nh = LinkedHashMap<String, String>().apply {
                                        put("User-Agent", sec.ua.ifBlank { UA_BROWSER })
                                        put("Referer", res.finalUrl)
                                        originOf(res.finalUrl)?.let { put("Origin", it) }
                                    }
                                    val nres = smartHttpFetch(nested, nh, 5_000, 7_000, MAX_TEXT_BYTES) ?: continue
                                    val nplay = LinkedHashMap<String, String>().apply {
                                        put("User-Agent", sec.ua.ifBlank { UA_BROWSER })
                                        put("Referer", nres.finalUrl)
                                        originOf(nres.finalUrl)?.let { put("Origin", it) }
                                    }
                                    if (nres.isStream) {
                                        buildDirectChannel(sec.title, catHint, sec.logo, nres.finalUrl, nplay)?.let {
                                            streams = listOf(it)
                                        }
                                    } else if (!nres.text.isNullOrBlank()) {
                                        streams = extractDirectStreamsFromEmbed(nres.text, sec.title, catHint, sec.logo, nplay, null, sec)
                                    }
                                    if (streams.isNotEmpty()) break
                                }
                            }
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

            // Raffina eventuali canali rimasti in "Altri" con categorie padre scoperte da go:/goid: in Fase 2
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

            Log.d(TAG, "NeroZone Lite: ${sections.size} sezioni ($secSummary), ${sources.size} fonti, ${refined.size} grezzi")

            if (refined.isEmpty()) {
                val prev = cached(cacheDir)
                memSources = sources
                diag = if (prev.isNotEmpty()) {
                    "NeroZone Lite ($secSummary) · 0 nuovi canali (uso cache: ${prev.size})"
                } else {
                    "NeroZone Lite ($secSummary) · nessun flusso trovato"
                }
                saveCache(cacheDir, prev, sources)
                return prev
            }

            val activeSecIds = sources.map { it.id }.toHashSet()
            val emptyNotable = sections.filter { s ->
                s.id !in activeSecIds &&
                    s.tipo in setOf(T_VIDEO, T_RADIO, T_HTML, T_URL, T_CARD, T_ANDROID) &&
                    !isAdult(s.title) &&
                    !isGenericMenuTitle(s.title) &&
                    s.title.isNotBlank()
            }.sortedByDescending { s ->
                val low = s.title.lowercase(Locale.ROOT)
                if ("sky" in low || "dazn" in low || "sport" in low || "calcio" in low || "cinema" in low) 1 else 0
            }.take(5).map { s ->
                val tCode = when (s.tipo) {
                    T_VIDEO -> "V"
                    T_RADIO -> "R"
                    T_HTML -> "H"
                    T_URL -> "U"
                    T_CARD -> "C"
                    T_ANDROID -> "A"
                    else -> "${s.tipo}"
                }
                val host = try { if (isHttpUrl(s.url)) ":${URL(s.url).host}" else "" } catch (_: Exception) { "" }
                "${s.title}[$tCode$host]"
            }
            val emptyNote = if (emptyNotable.isNotEmpty()) " · 0ch: ${emptyNotable.joinToString(", ")}" else ""

            val merged = MandraStreams.mergeChannels(refined)
            memCatalog = merged
            memSources = sources
            memFetchedAt = System.currentTimeMillis()
            diag = "${sources.size} fonti · ${merged.size} canali ($secSummary)$emptyNote"
            saveCache(cacheDir, merged, sources)
            return merged
        }
    }

    // ---------- 1) Download e parsing config.php / HTML / Card AppCreator24 ----------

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

    private fun parseConfigPayload(raw: String): Map<String, String> {
        val out = LinkedHashMap<String, String>(512)
        val parts = raw.split(']')
        for (part in parts) {
            val clean = part.trimStart('\r', '\n', ' ', '\t')
            if (clean.length < 2) continue
            val body = if (clean[0] == '[') clean.substring(1) else clean
            val eq = body.indexOf('=')
            if (eq > 0) {
                out[body.substring(0, eq)] = body.substring(eq + 1)
            } else if (body.isNotEmpty()) {
                out[body] = ""
            }
        }
        return out
    }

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
            val drmType = map["${p}_i3"]?.toIntOrNull() ?: 0
            val drmLicense = decodeAc24String(map["${p}_li"], cadRep)
            val drmHeaders = parseAc24Headers(map["${p}_hd"])
            val tipoPlayer = map["${p}_tp"]?.toIntOrNull() ?: 0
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
                    drmType = drmType,
                    drmLicense = drmLicense,
                    drmHeaders = drmHeaders,
                    tipoPlayer = tipoPlayer,
                    html = html,
                    childIds = childIds,
                    logo = logo,
                    itemIds = itemIds
                )
            )
        }
        return out
    }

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

    /** Replica fedele di `Liptv/apupl/t_card$cargar_cards;.doInBackground` con paginazione `ind_ini`. */
    private fun fetchCardSectionRaw(domSrv: String, sectionId: String): List<String> {
        val headers = mapOf(
            "User-Agent" to UA_AC24,
            "Accept" to "*/*",
            "Accept-Encoding" to "gzip"
        )
        val hosts = listOf("https://$domSrv", "https://srv1.e-droid.net", "https://srv1.e-droid3.net").distinct()
        val pages = ArrayList<String>()
        var indIni = 0
        for (page in 0 until MAX_CARD_PAGES) {
            val path = "/srv/obtener_cards.php?idusu=$savedIdUsu&ind_ini=$indIni&idsec=${encodeQuery(sectionId)}"
            var datos: String? = null
            for (host in hosts) {
                val resp = httpGetText("$host$path", headers, 7_000, 12_000, MAX_TEXT_BYTES) ?: continue
                val marker = resp.indexOf("DATOS:")
                if (marker >= 0) {
                    datos = resp.substring(marker + 6).trim()
                    break
                }
            }
            if (datos.isNullOrBlank()) break
            pages.add(datos)
            // In AppCreator24 il primo flag "S;" indica che esistono altre pagine; "N;" indica ultima pagina
            val records = datos.split(';').filter { it.isNotBlank() }
            if (records.size < 2 || !datos.startsWith("S;")) break
            indIni += (records.size - 1)
        }
        return pages
    }

    private fun extractFromCardsData(
        rawPages: List<String>,
        domCdn: String,
        sec: Ac24Section,
        catHint: String,
        byId: Map<String, Ac24Section>,
        byIdGo: Map<String, Ac24Section>,
        parentCat: ConcurrentHashMap<String, String>,
        outPlaylists: MutableList<Triple<String, String, Ac24Section>>,
        outLinkPages: MutableList<PendingLinkPage>
    ): List<Channel> {
        val out = ArrayList<Channel>()
        val extraHeaders = buildHeaderMap(sec.ua, sec.headers, sec.drmType, sec.drmLicense, sec.drmHeaders)
        val seenUrls = HashSet<String>()

        for (raw in rawPages) {
            for (record in raw.split(';')) {
                val trimmedRec = record.trim()
                if (trimmedRec.length < 4 || trimmedRec == "S" || trimmedRec == "N") continue
                val fields = trimmedRec.split(',').map { it.replace("@X@", ",").replace("@Y@", ";").trim() }
                val cardId = fields.firstOrNull()?.takeIf { it.all { ch -> ch.isDigit() } }.orEmpty()
                val cardLogo = if (cardId.isNotEmpty()) {
                    "https://$domCdn/srv/imgs/cards/c${ID_APP}_${cardId}_main.png"
                } else sec.logo

                // Trova il miglior titolo leggibile nella card (stringa non numerica, non colore hex, non URL)
                val cardTitle = fields.firstOrNull { f ->
                    f.length in 2..80 &&
                        !f.all { it.isDigit() } &&
                        !f.startsWith("#") &&
                        !f.startsWith("http", true) &&
                        !f.startsWith("go:", true) &&
                        !f.startsWith("goid:", true) &&
                        !f.startsWith("intent://", true) &&
                        !f.startsWith("wvc-x-callback://", true) &&
                        f !in setOf("S", "N", "0", "1", "2")
                }.orEmpty().ifBlank { sec.title }

                val cleanCat = cleanCategoryLabel(catHint).ifEmpty { cleanCategoryLabel(cardTitle) }

                for (f in fields) {
                    if (f.isBlank()) continue
                    // Link interni go:/goid: -> propagano categoria
                    goLinkRe.find(f)?.groupValues?.get(1)?.let { go ->
                        byIdGo[go.lowercase(Locale.ROOT)]?.let { target ->
                            if (cleanCat.isNotEmpty() && !isGenericMenuTitle(cleanCat)) {
                                parentCat.putIfAbsent(target.id, cleanCat)
                            }
                        }
                    }
                    goIdLinkRe.find(f)?.groupValues?.get(1)?.let { gid ->
                        byId[gid]?.let { target ->
                            if (cleanCat.isNotEmpty() && !isGenericMenuTitle(cleanCat)) {
                                parentCat.putIfAbsent(target.id, cleanCat)
                            }
                        }
                    }

                    // Link speciali (intent://, wvc-x-callback://, vlc://) o HTTP/HTTPS
                    val special = unwrapSpecialLink(f)
                    if (special != null) {
                        val (u, hdrs, specialTitle) = special
                        if (isHttpUrl(u) && !isSocialOrAdUrl(u) && !isStaticAsset(u)) {
                            val title = specialTitle.ifBlank { cardTitle }
                            val mh = mergeHeaders(extraHeaders, hdrs)
                            if (isPlaylistOrXtreamUrl(u)) {
                                outPlaylists.add(Triple(u, title.ifEmpty { catHint }, sec))
                            } else if (!isVodUrl(u) && seenUrls.add(u)) {
                                buildDirectChannel(title, catHint, cardLogo, u, mh)?.let { out.add(it) }
                            }
                        }
                        continue
                    }

                    for (m in rawAnyHttpUrlRe.findAll(f)) {
                        val u = unescapeJsUrl(m.value)
                        if (!isHttpUrl(u) || isSocialOrAdUrl(u) || isStaticAsset(u)) continue
                        when {
                            isPlaylistOrXtreamUrl(u) -> outPlaylists.add(Triple(u, cardTitle.ifEmpty { catHint }, sec))
                            isDirectStreamUrl(u) && !isVodUrl(u) -> {
                                if (seenUrls.add(u)) {
                                    buildDirectChannel(cardTitle, catHint, cardLogo, u, extraHeaders)?.let { out.add(it) }
                                }
                            }
                            !isVodUrl(u) -> {
                                outLinkPages.add(PendingLinkPage(u, cardTitle, catHint, cardLogo, "", sec))
                            }
                        }
                    }
                }
            }
        }
        return out
    }

    // ---------- 2) Estrattori PlayerJS, HTML, AndItem, Link speciali ed Embed ----------

    /**
     * Decodifica link speciali AppCreator24 usati nei pulsanti HTML/Card per aprire player IPTV esterni:
     * - `intent://host/path#Intent;scheme=https;S.title=...;S.headers=...;end`
     * - `wvc-x-callback://open?url=https%3A%2F%2F...&title=...`
     * - `vlc://https://...` / `mxplayer://...` / `nsplayer://...`
     * Ritorna Triple(httpUrl, extraHeaders, optionalTitle).
     */
    private fun unwrapSpecialLink(raw: String): Triple<String, Map<String, String>, String>? {
        val s = htmlEntityDecode(raw.trim())
        if (s.startsWith("intent://", ignoreCase = true)) {
            val idx = s.indexOf("#Intent;", ignoreCase = true)
            if (idx <= 9) return null
            val body = s.substring(9, idx)
            val tail = s.substring(idx + 8).removeSuffix(";end").removeSuffix("end")
            var scheme = "https"
            var title = ""
            var fallback = ""
            val hdrs = LinkedHashMap<String, String>()
            for (part in tail.split(';')) {
                val eq = part.indexOf('=')
                if (eq <= 0) continue
                val k = part.substring(0, eq).trim()
                val v = urlDecodeSafe(part.substring(eq + 1).trim())
                when (k.lowercase(Locale.ROOT)) {
                    "scheme" -> if (v.equals("http", true) || v.equals("https", true)) scheme = v.lowercase(Locale.ROOT)
                    "s.title", "s.name" -> if (v.isNotBlank()) title = v
                    "s.browser_fallback_url" -> if (isHttpUrl(v)) fallback = v
                    "s.user_agent", "s.user-agent", "s.ua" -> if (v.isNotBlank()) hdrs["User-Agent"] = v
                    "s.referer", "s.referrer" -> if (v.isNotBlank()) hdrs["Referer"] = v
                    "s.origin" -> if (v.isNotBlank()) hdrs["Origin"] = v
                    "s.headers", "s.http_headers" -> parseInlineHeaders(v, hdrs)
                }
            }
            val url = if (body.startsWith("http://", true) || body.startsWith("https://", true)) {
                body
            } else {
                "$scheme://$body"
            }
            val finalUrl = if (isHttpUrl(url)) url else fallback
            return if (isHttpUrl(finalUrl)) Triple(finalUrl, hdrs, title) else null
        }

        if (s.startsWith("wvc-x-callback://", ignoreCase = true)) {
            val qIdx = s.indexOf('?')
            if (qIdx < 0) return null
            val hdrs = LinkedHashMap<String, String>()
            var url = ""
            var title = ""
            for (pair in s.substring(qIdx + 1).split('&')) {
                val eq = pair.indexOf('=')
                if (eq <= 0) continue
                val k = urlDecodeSafe(pair.substring(0, eq)).lowercase(Locale.ROOT)
                val v = urlDecodeSafe(pair.substring(eq + 1))
                when (k) {
                    "url", "uri", "video_url" -> if (isHttpUrl(v)) url = v
                    "title", "name" -> if (v.isNotBlank()) title = v
                    "user_agent", "user-agent", "ua" -> if (v.isNotBlank()) hdrs["User-Agent"] = v
                    "referer", "referrer" -> if (v.isNotBlank()) hdrs["Referer"] = v
                    "origin" -> if (v.isNotBlank()) hdrs["Origin"] = v
                    "headers" -> parseInlineHeaders(v, hdrs)
                }
            }
            return if (isHttpUrl(url)) Triple(url, hdrs, title) else null
        }

        vlcSchemeRe.find(s)?.let { m ->
            val u = m.groupValues[1]
            if (isHttpUrl(u)) return Triple(u, emptyMap(), "")
        }
        return null
    }

    private fun parseInlineHeaders(raw: String, out: MutableMap<String, String>) {
        val trimmed = raw.trim()
        if (trimmed.startsWith("{")) {
            try {
                val obj = JSONObject(trimmed)
                val it = obj.keys()
                while (it.hasNext()) {
                    val k = it.next()
                    val v = obj.optString(k, "").trim()
                    if (k.isNotBlank() && v.isNotBlank()) out[k] = v
                }
                return
            } catch (_: Exception) {
            }
        }
        for (line in trimmed.split('\n', '&', '|')) {
            val sep = if (':' in line) ':' else '='
            val idx = line.indexOf(sep)
            if (idx > 0) {
                val k = line.substring(0, idx).trim()
                val v = line.substring(idx + 1).trim()
                if (k.isNotBlank() && v.isNotBlank()) out[k] = v
            }
        }
    }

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
            .ifBlank { obj.optString("nome", "") }
            .trim()
        val poster = obj.optString("poster", "")
            .ifBlank { obj.optString("logo", "") }
            .ifBlank { obj.optString("img", "") }
            .ifBlank { obj.optString("image", "") }
            .ifBlank { obj.optString("icon", "") }
            .trim()
            .ifEmpty { defaultLogo }
        val group = obj.optString("group", "")
            .ifBlank { obj.optString("category", "") }
            .ifBlank { obj.optString("categoria", "") }
            .trim()
            .ifEmpty { catHint }

        val folder = obj.optJSONArray("folder")
            ?: obj.optJSONArray("items")
            ?: obj.optJSONArray("channels")
            ?: obj.optJSONArray("streams")
            ?: obj.optJSONArray("canali")
        if (folder != null) {
            val nextCat = cleanCategoryLabel(title).ifEmpty { group }
            collectPlayerJsArray(folder, nextCat, poster, headers, out)
            return
        }

        val fileVal = obj.optString("file", "")
            .ifBlank { obj.optString("url", "") }
            .ifBlank { obj.optString("src", "") }
            .ifBlank { obj.optString("stream", "") }
            .ifBlank { obj.optString("stream_url", "") }
            .ifBlank { obj.optString("hls", "") }
            .ifBlank { obj.optString("mpd", "") }
            .ifBlank { obj.optString("link", "") }
            .trim()
        if (fileVal.isBlank() || title.isBlank()) return
        if (isAdult(title) || isAdult(group) || isSeparatorChannel(title)) return

        val itemHdrs = LinkedHashMap(headers)
        obj.optString("ua", "").ifBlank { obj.optString("user_agent", "") }.trim().takeIf { it.isNotEmpty() }?.let {
            itemHdrs["User-Agent"] = it
        }
        obj.optString("referer", "").ifBlank { obj.optString("referrer", "") }.trim().takeIf { it.isNotEmpty() }?.let {
            itemHdrs["Referer"] = it
        }
        obj.optString("clearkey", "").ifBlank { obj.optString("key", "") }.trim().takeIf { it.contains(':') }?.let {
            itemHdrs["drm_scheme"] = "clearkey"
            itemHdrs["drm_license"] = it
        }

        val urls = splitPlayerJsFileUrls(fileVal)
        if (urls.isEmpty()) return
        val formatted = urls.map { attachHeaders(it, itemHdrs) }
        val ch = buildDirectChannel(title, group, poster, formatted.first(), emptyMap()) ?: return
        out.add(if (formatted.size > 1) ch.copy(fallbacks = formatted.drop(1)) else ch)
    }

    private fun splitPlayerJsFileUrls(raw: String): List<String> {
        val out = ArrayList<String>()
        val chunks = raw.split(Regex("""\s+or\s+|,(?=\s*(?:\[[^\]]{1,24}\])?https?://)""", RegexOption.IGNORE_CASE))
        for (c in chunks) {
            val cleaned = playerJsQualityTagRe.replace(c.trim(), "").trim()
            val special = unwrapSpecialLink(cleaned)
            val u = special?.first ?: cleaned
            if (isHttpUrl(u) && !isSocialOrAdUrl(u) && !isVodUrl(u)) {
                out.add(u)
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
        outIframes: MutableList<Triple<String, String, Ac24Section>>?,
        outLinkPages: MutableList<PendingLinkPage>?
    ): List<Channel> {
        val out = ArrayList<Channel>()
        val extraHeaders = LinkedHashMap(buildHeaderMap(sec.ua, sec.headers, sec.drmType, sec.drmLicense, sec.drmHeaders))
        val cleanCat = cleanCategoryLabel(catHint)

        // Rileva eventuali chiavi ClearKey inline nella pagina HTML/JS (es. Sky DASH .mpd)
        detectInlineClearKey(html)?.let { ck ->
            extraHeaders.putIfAbsent("drm_scheme", "clearkey")
            extraHeaders.putIfAbsent("drm_license", ck)
        }

        // 1) Link interni AppCreator24 go:<idgo> e goid:<id> (con o senza http://)
        if (cleanCat.isNotEmpty() && !isGenericMenuTitle(cleanCat)) {
            for (m in goLinkRe.findAll(html)) {
                byIdGo[m.groupValues[1].lowercase(Locale.ROOT)]?.let { target ->
                    parentCat.putIfAbsent(target.id, cleanCat)
                }
            }
            for (m in goIdLinkRe.findAll(html)) {
                byId[m.groupValues[1]]?.let { target ->
                    parentCat.putIfAbsent(target.id, cleanCat)
                }
            }
        }

        // 2) Configurazioni PlayerJS / array JSON inline (file/playlist/channels/canali)
        for (m in playerJsArrayRe.findAll(html)) {
            out.addAll(parsePlayerJsPlaylist(m.groupValues[1], catHint, sec.logo, extraHeaders))
        }

        val seenUrls = HashSet<String>()
        for (ch in out) seenUrls.add(ch.url.substringBefore('|'))

        // 3) Tag <a href="...">: supporta intent://, wvc-x-callback://, vlc://, playlist, stream diretti E pagine canale 1-livello
        for (m in anchorRe.findAll(html)) {
            val attrs = m.groupValues[1]
            val inner = m.groupValues[2]
            val rawHref = htmlEntityDecode(hrefAttrRe.find(attrs)?.groupValues?.get(1)?.trim() ?: continue)
            if (rawHref.isEmpty() || rawHref.startsWith("#") || rawHref.startsWith("javascript:", true) ||
                rawHref.startsWith("go:", true) || rawHref.startsWith("goid:", true) ||
                rawHref.startsWith("http://go:", true) || rawHref.startsWith("https://go:", true) ||
                rawHref.startsWith("http://goid:", true) || rawHref.startsWith("https://goid:", true)
            ) continue

            val label = htmlEntityDecode(
                htmlTagRe.replace(inner, " ").replace(multiSpaceRe, " ").trim()
                    .ifEmpty { titleAttrRe.find(attrs)?.groupValues?.get(1).orEmpty() }
                    .ifEmpty { titleAttrRe.find(inner)?.groupValues?.get(1).orEmpty() }
            ).trim()
            val logo = imgSrcRe.find(inner)?.groupValues?.get(1)?.let { resolveUrl(baseUrl, it) }.orEmpty()
                .ifEmpty { sec.logo }

            val special = unwrapSpecialLink(rawHref)
            if (special != null) {
                val (u, hdrs, sTitle) = special
                if (isHttpUrl(u) && !isSocialOrAdUrl(u) && !isStaticAsset(u)) {
                    val title = label.ifEmpty { sTitle }.ifEmpty { guessNameFromUrl(u, sec.title) }
                    val mh = mergeHeaders(extraHeaders, hdrs)
                    if (isPlaylistOrXtreamUrl(u)) {
                        outPlaylists.add(Triple(u, title.ifEmpty { catHint }, sec))
                    } else if (!isVodUrl(u) && seenUrls.add(u)) {
                        buildDirectChannel(title, catHint, logo, u, mh)?.let { out.add(it) }
                    }
                }
                continue
            }

            val resolved = resolveUrl(baseUrl, rawHref) ?: continue
            if (!isHttpUrl(resolved) || isSocialOrAdUrl(resolved) || isStaticAsset(resolved)) continue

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
                !isVodUrl(resolved) && outLinkPages != null -> {
                    // Pagina esterna collegata da una griglia canali HTML (es. link ai singoli canali Sky!)
                    outLinkPages.add(PendingLinkPage(resolved, label, catHint, logo, baseUrl, sec))
                }
            }
        }

        // 4) Link speciali intent://, wvc-x-callback://, vlc:// ovunque nel sorgente HTML/JS (es. onclick="...")
        for (regex in listOf(intentUrlRe, wvcUrlRe, vlcSchemeRe)) {
            for (m in regex.findAll(html)) {
                val special = unwrapSpecialLink(m.value) ?: continue
                val (u, hdrs, sTitle) = special
                if (!isHttpUrl(u) || isSocialOrAdUrl(u) || isStaticAsset(u)) continue
                val mh = mergeHeaders(extraHeaders, hdrs)
                if (isPlaylistOrXtreamUrl(u)) {
                    outPlaylists.add(Triple(u, sTitle.ifEmpty { catHint }, sec))
                } else if (!isVodUrl(u) && seenUrls.add(u)) {
                    buildDirectChannel(sTitle.ifEmpty { guessNameFromUrl(u, sec.title) }, catHint, sec.logo, u, mh)?.let { out.add(it) }
                }
            }
        }

        // 5) Tag <source src="...">, attributi data-url/src, JS player e onclick
        for (regex in listOf(sourceTagRe, dataUrlAttrRe, playerJsSingleRe, onclickUrlRe)) {
            for (m in regex.findAll(html)) {
                val rawVal = unescapeJsUrl(m.groupValues[1])
                val special = unwrapSpecialLink(rawVal)
                if (special != null) {
                    val (u, hdrs, sTitle) = special
                    if (isHttpUrl(u) && !isSocialOrAdUrl(u) && !isStaticAsset(u) && !isVodUrl(u) && seenUrls.add(u)) {
                        buildDirectChannel(sTitle.ifEmpty { guessNameFromUrl(u, sec.title) }, catHint, sec.logo, u, mergeHeaders(extraHeaders, hdrs))
                            ?.let { out.add(it) }
                    }
                    continue
                }
                val u = resolveUrl(baseUrl, rawVal) ?: continue
                if (!isHttpUrl(u) || isSocialOrAdUrl(u) || isStaticAsset(u)) continue
                when {
                    isPlaylistOrXtreamUrl(u) -> outPlaylists.add(Triple(u, catHint, sec))
                    isDirectStreamUrl(u) && !isVodUrl(u) && seenUrls.add(u) -> {
                        val title = guessNameFromUrl(u, sec.title)
                        buildDirectChannel(title, catHint, sec.logo, u, extraHeaders)?.let { out.add(it) }
                    }
                    regex === onclickUrlRe && !isVodUrl(u) && outLinkPages != null -> {
                        outLinkPages.add(PendingLinkPage(u, sec.title, catHint, sec.logo, baseUrl, sec))
                    }
                }
            }
        }

        // 6) Decodifica stringhe atob("...") base64 inline (usate per nascondere URL .m3u8/.mpd)
        for (m in atobCallRe.findAll(html)) {
            val dec = decodeBase64Safe(m.groupValues[1]) ?: continue
            for (um in rawStreamUrlRe.findAll(dec)) {
                val u = unescapeJsUrl(um.value)
                if (!isHttpUrl(u) || isSocialOrAdUrl(u) || isStaticAsset(u)) continue
                when {
                    isPlaylistOrXtreamUrl(u) -> outPlaylists.add(Triple(u, catHint, sec))
                    isDirectStreamUrl(u) && !isVodUrl(u) && seenUrls.add(u) -> {
                        buildDirectChannel(sec.title.ifBlank { guessNameFromUrl(u, "") }, catHint, sec.logo, u, extraHeaders)
                            ?.let { out.add(it) }
                    }
                }
            }
        }

        // 7) Scan grezzo di eventuali URL stream/playlist nello script/HTML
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

        // 8) Raccoglie <iframe> embed (sempre, anche se trovati link, se non abbiamo ancora stream diretti)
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
        titleHint: String,
        catHint: String,
        logo: String,
        headers: Map<String, String>,
        outPlaylists: MutableList<Triple<String, String, Ac24Section>>?,
        sec: Ac24Section
    ): List<Channel> {
        val out = ArrayList<Channel>()
        val seen = HashSet<String>()
        val enrichedHdrs = LinkedHashMap(headers)
        detectInlineClearKey(html)?.let { ck ->
            enrichedHdrs.putIfAbsent("drm_scheme", "clearkey")
            enrichedHdrs.putIfAbsent("drm_license", ck)
        }

        for (m in playerJsArrayRe.findAll(html)) {
            out.addAll(parsePlayerJsPlaylist(m.groupValues[1], catHint, logo, enrichedHdrs))
        }
        for (ch in out) seen.add(ch.url.substringBefore('|'))

        for (regex in listOf(intentUrlRe, wvcUrlRe, vlcSchemeRe)) {
            for (m in regex.findAll(html)) {
                val special = unwrapSpecialLink(m.value) ?: continue
                val (u, hdrs, sTitle) = special
                if (!isHttpUrl(u) || isSocialOrAdUrl(u) || isStaticAsset(u) || isVodUrl(u)) continue
                if (isPlaylistOrXtreamUrl(u)) {
                    outPlaylists?.add(Triple(u, sTitle.ifEmpty { catHint }, sec))
                } else if (seen.add(u)) {
                    buildDirectChannel(sTitle.ifEmpty { titleHint }, catHint, logo, u, mergeHeaders(enrichedHdrs, hdrs))
                        ?.let { out.add(it) }
                }
            }
        }

        for (m in atobCallRe.findAll(html)) {
            val dec = decodeBase64Safe(m.groupValues[1]) ?: continue
            for (um in rawStreamUrlRe.findAll(dec)) {
                val u = unescapeJsUrl(um.value)
                if (!isHttpUrl(u) || isSocialOrAdUrl(u) || isStaticAsset(u) || isVodUrl(u)) continue
                if (isDirectStreamUrl(u) && seen.add(u)) {
                    buildDirectChannel(titleHint.ifBlank { guessNameFromUrl(u, "") }, catHint, logo, u, enrichedHdrs)
                        ?.let { out.add(it) }
                }
            }
        }

        for (regex in listOf(sourceTagRe, playerJsSingleRe, rawStreamUrlRe)) {
            for (m in regex.findAll(html)) {
                val u = unescapeJsUrl(if (m.groups.size > 1 && m.groups[1] != null) m.groupValues[1] else m.value)
                if (!isHttpUrl(u) || isSocialOrAdUrl(u) || isStaticAsset(u) || isVodUrl(u)) continue
                if (isPlaylistOrXtreamUrl(u)) {
                    outPlaylists?.add(Triple(u, catHint, sec))
                    continue
                }
                if (!isDirectStreamUrl(u)) continue
                if (seen.add(u)) {
                    val title = titleHint.ifBlank { guessNameFromUrl(u, "") }
                    buildDirectChannel(title, catHint, logo, u, enrichedHdrs)?.let { out.add(it) }
                }
            }
        }
        return out
    }

    private fun extractFromAndroidItems(
        map: Map<String, String>,
        sec: Ac24Section,
        catHint: String,
        cadRep: String?,
        outPlaylists: MutableList<Triple<String, String, Ac24Section>>,
        outLinkPages: MutableList<PendingLinkPage>
    ): List<Channel> {
        if (sec.itemIds.isEmpty()) return emptyList()
        val out = ArrayList<Channel>()
        val extraHeaders = buildHeaderMap(sec.ua, sec.headers, sec.drmType, sec.drmLicense, sec.drmHeaders)
        for (itemId in sec.itemIds) {
            val title = map["it${itemId}_tit1"].orEmpty().ifBlank { map["it${itemId}_tit2"].orEmpty() }.trim()
            val urlRaw = decodeAc24String(map["it${itemId}_fcab_url"], cadRep)
            val txt = map["it${itemId}_txt"].orEmpty()
            val candidates = ArrayList<String>()
            if (urlRaw.isNotBlank()) candidates.add(urlRaw)
            for (m in intentUrlRe.findAll(txt)) candidates.add(m.value)
            for (m in wvcUrlRe.findAll(txt)) candidates.add(m.value)
            for (m in rawAnyHttpUrlRe.findAll(txt)) candidates.add(unescapeJsUrl(m.value))
            for (rawCand in candidates.distinct()) {
                val special = unwrapSpecialLink(rawCand)
                val u = special?.first ?: rawCand
                val mh = mergeHeaders(extraHeaders, special?.second)
                if (!isHttpUrl(u) || isSocialOrAdUrl(u) || isStaticAsset(u)) continue
                when {
                    isPlaylistOrXtreamUrl(u) -> outPlaylists.add(Triple(u, title.ifEmpty { catHint }, sec))
                    isDirectStreamUrl(u) && !isVodUrl(u) -> {
                        buildDirectChannel(title.ifEmpty { sec.title }, catHint, sec.logo, u, mh)?.let { out.add(it) }
                    }
                    !isVodUrl(u) -> {
                        outLinkPages.add(PendingLinkPage(u, title.ifEmpty { sec.title }, catHint, sec.logo, "", sec))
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
            headers.forEach { (k, v) -> if (!k.startsWith("drm_")) put(k, v) }
        }
        return openGetStream(url, reqHdrs, 10_000, 24_000) { rawStream ->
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
                val k = urlDecodeSafe(pair.substring(0, eq)).lowercase(Locale.ROOT)
                val v = urlDecodeSafe(pair.substring(eq + 1))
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
        return openGetStream(allUrl, hdrs, 8_000, 22_000) { stream ->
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
        var foreignCount = 0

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
                            foreignCount++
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
        val isMultiCountry = foreignCount >= 15 && foreignCount > (explicitOut.size + genericOut.size) / 6
        return if (isMultiCountry && explicitOut.isNotEmpty()) explicitOut else explicitOut + genericOut
    }

    private fun parseM3uText(text: String, defaultCategory: String): List<Channel> =
        parseM3uReader(BufferedReader(java.io.StringReader(text)), defaultCategory)

    private fun parseM3uReader(br: BufferedReader, defaultCategory: String): List<Channel> {
        val explicitOut = ArrayList<Channel>()
        val genericOut = ArrayList<Channel>()
        var foreignCount = 0

        var name = ""
        var group = ""
        var logo = ""
        var ua = ""
        var ref = ""
        var origin = ""
        var drmScheme = ""
        var drmLicense = ""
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
                    ua = ""; ref = ""; origin = ""; drmScheme = ""; drmLicense = ""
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
                } else if (l.startsWith("#KODIPROP:", ignoreCase = true)) {
                    val prop = l.substringAfter(':')
                    val eq = prop.indexOf('=')
                    if (eq > 0) {
                        val pk = prop.substring(0, eq).trim().lowercase(Locale.ROOT)
                        val pv = prop.substring(eq + 1).trim()
                        when {
                            pk.endsWith("license_type") -> {
                                drmScheme = when {
                                    "clearkey" in pv.lowercase(Locale.ROOT) -> "clearkey"
                                    "widevine" in pv.lowercase(Locale.ROOT) -> "widevine"
                                    else -> drmScheme
                                }
                            }
                            pk.endsWith("license_key") -> {
                                drmLicense = pv
                                if (drmScheme.isEmpty()) {
                                    drmScheme = if (pv.startsWith("http", true)) "widevine" else "clearkey"
                                }
                            }
                            pk.endsWith("stream_headers") -> {
                                val tmp = LinkedHashMap<String, String>()
                                parseInlineHeaders(pv, tmp)
                                tmp["User-Agent"]?.let { if (ua.isEmpty()) ua = it }
                                tmp["Referer"]?.let { if (ref.isEmpty()) ref = it }
                                tmp["Origin"]?.let { if (origin.isEmpty()) origin = it }
                            }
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
                    val curDrmScheme = drmScheme
                    val curDrmLicense = drmLicense
                    name = ""; group = ""; logo = ""; ua = ""; ref = ""; origin = ""; drmScheme = ""; drmLicense = ""

                    if (!isHttpUrl(rawUrl) || isVodUrl(rawUrl) || isSocialOrAdUrl(rawUrl)) continue
                    if (curName.isEmpty() || isAdult(curName) || isAdult(curGroup) || isSeparatorChannel(curName)) continue

                    val groupIsIt = isExplicitItalianCat(curGroup)
                    val groupIsFor = !groupIsIt && isExplicitForeign(curGroup)
                    if (groupIsFor) {
                        foreignCount++
                        continue
                    }
                    val isIt = groupIsIt || isExplicitItalianName(curName)
                    val isFor = !isIt && isExplicitForeign(curName)
                    if (isFor) {
                        foreignCount++
                        continue
                    }
                    if (isIt && explicitOut.size >= MAX_CHANNELS_PER_PLAYLIST) continue
                    if (!isIt && genericOut.size >= MAX_CHANNELS_PER_PLAYLIST) continue

                    val hdrs = LinkedHashMap<String, String>(5)
                    if (curUa.isNotEmpty()) hdrs["User-Agent"] = curUa
                    if (curRef.isNotEmpty()) hdrs["Referer"] = curRef
                    if (curOrigin.isNotEmpty()) hdrs["Origin"] = curOrigin
                    if (curDrmScheme.isNotEmpty() && curDrmLicense.isNotEmpty()) {
                        hdrs["drm_scheme"] = curDrmScheme
                        hdrs["drm_license"] = curDrmLicense
                    }

                    val ch = buildDirectChannel(curName, curGroup, curLogo, rawUrl, hdrs) ?: continue
                    if (isIt) explicitOut.add(ch) else genericOut.add(ch)
                }
            }
        }

        // Considera la playlist multi-paese solo se contiene davvero molti canali esteri (non 1-2 canali come BBC / France 24)
        val isMultiCountry = foreignCount >= 15 && foreignCount > (explicitOut.size + genericOut.size) / 6
        return if (isMultiCountry && explicitOut.isNotEmpty()) explicitOut else explicitOut + genericOut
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

    private fun buildHttpHeaders(ua: String, list: List<Pair<String, String>>): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        if (ua.isNotBlank()) out["User-Agent"] = ua.trim()
        for ((k, v) in list) {
            if (k.isNotBlank() && v.isNotBlank()) out[k.trim()] = v.trim()
        }
        return out
    }

    private fun buildHeaderMap(
        ua: String,
        list: List<Pair<String, String>>,
        drmType: Int = 0,
        drmLicense: String = "",
        drmHeaders: List<Pair<String, String>> = emptyList()
    ): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        if (ua.isNotBlank()) out["User-Agent"] = ua.trim()
        for ((k, v) in list) {
            if (k.isNotBlank() && v.isNotBlank()) out[k.trim()] = v.trim()
        }
        if (drmLicense.isNotBlank()) {
            val scheme = when {
                drmType == 2 || (!drmLicense.startsWith("http", true) && ':' in drmLicense) -> "clearkey"
                drmType == 1 || drmLicense.startsWith("http", true) -> "widevine"
                else -> "clearkey"
            }
            out["drm_scheme"] = scheme
            out["drm_license"] = drmLicense.trim()
            for ((k, v) in drmHeaders) {
                if (k.isNotBlank() && v.isNotBlank()) out["drm_h_${k.trim()}"] = v.trim()
            }
        }
        return out
    }

    private fun mergeHeaders(base: Map<String, String>, extra: Map<String, String>?): Map<String, String> {
        if (extra.isNullOrEmpty()) return base
        val out = LinkedHashMap(base)
        out.putAll(extra)
        return out
    }

    private fun attachHeaders(url: String, headers: Map<String, String>): String {
        if (headers.isEmpty()) return url
        val parts = ArrayList<String>(headers.size)
        for ((k, v) in headers) {
            if (k.equals("User-Agent", true) || k.equals("Referer", true) || k.equals("Origin", true) ||
                k.equals("Cookie", true) || k.equals("Authorization", true) ||
                k == "drm_scheme" || k == "drm_license" || k.startsWith("drm_h_")
            ) {
                if (!url.contains("$k=", ignoreCase = true)) {
                    parts.add("$k=${URLEncoder.encode(v, "UTF-8")}")
                }
            }
        }
        if (parts.isEmpty()) return url
        val sep = if (url.contains('|')) "&" else "|"
        return "$url$sep${parts.joinToString("&")}"
    }

    private fun detectInlineClearKey(html: String): String? {
        clearKeyObjRe.find(html)?.let { m ->
            return "${m.groupValues[1].lowercase(Locale.ROOT)}:${m.groupValues[2].lowercase(Locale.ROOT)}"
        }
        clearKeyPairRe.find(html)?.let { m ->
            return m.groupValues[1].replace(" ", "").lowercase(Locale.ROOT)
        }
        return null
    }

    private fun decodeBase64Safe(s: String): String? = try {
        val norm = s.replace('-', '+').replace('_', '/')
        val bytes = Base64.decode(norm, Base64.DEFAULT)
        String(bytes, Charsets.UTF_8)
    } catch (_: Exception) {
        null
    }

    private fun urlDecodeSafe(s: String): String = try {
        URLDecoder.decode(s, "UTF-8")
    } catch (_: Exception) {
        s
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
        return streamExtRe.containsMatchIn(clean) ||
            streamKwRe.containsMatchIn(clean) ||
            xtreamNumericStreamRe.matches(clean)
    }

    private fun isGenericMenuTitle(title: String): Boolean {
        val low = normalizeForMatch(title)
        return low in setOf(
            "home", "menu", "inizio", "start", "principale", "nerozone", "nerozone lite",
            "info", "contatti", "chat", "impostazioni", "disclaimer", "canali", "tv", "live"
        )
    }

    private fun guessNameFromUrl(url: String, fallback: String): String {
        if (fallback.isNotBlank() && !isGenericMenuTitle(fallback)) return fallback
        return try {
            val seg = URL(url.substringBefore('|')).path
                .split('/')
                .lastOrNull {
                    it.isNotBlank() &&
                        !it.all { ch -> ch.isDigit() } &&
                        !it.equals("index.m3u8", true) &&
                        !it.equals("master.m3u8", true) &&
                        !it.equals("mono.m3u8", true) &&
                        !it.equals("playlist.m3u8", true) &&
                        !it.equals("manifest.mpd", true)
                }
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

    /**
     * Se la playlist NON è multi-paese (< 3 categorie chiaramente estere), tiene TUTTE le categorie non-adult
     * (evitando di scartare SKY/DAZN/Cinema/Sport quando esistono anche RAI/Mediaset/DTT Italia!).
     */
    private fun selectItalianCategories(cats: List<XtreamCat>): List<XtreamCat> {
        val nonAdult = cats.filter { !isAdult(it.name) }
        if (nonAdult.isEmpty()) return emptyList()
        val foreignCount = nonAdult.count { isExplicitForeign(it.name) }
        if (foreignCount < 3) {
            return nonAdult.filter { !isExplicitForeign(it.name) }
        }
        val explicitIt = nonAdult.filter { isExplicitItalianCat(it.name) }
        return if (explicitIt.isNotEmpty()) explicitIt else emptyList()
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
        try {
            val legacy = File(cacheDir, LEGACY_CACHE_V1)
            if (legacy.exists()) legacy.delete()
        } catch (_: Exception) {
        }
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

    /**
     * Fetch intelligente per URL che possono essere sia pagine web/playlist sia stream diretti/redirect:
     * controlla URL finale e Content-Type PRIMA di leggere il body, così un flusso MPEG-TS / HLS / DASH
     * viene riconosciuto istantaneamente senza scaricare megabyte di video.
     */
    private fun smartHttpFetch(
        url: String,
        headers: Map<String, String>,
        connectMs: Int,
        readMs: Int,
        maxBytes: Int
    ): SmartFetchResult? {
        var conn: HttpURLConnection? = null
        return try {
            var current = url
            var redirects = 0
            while (redirects < 5) {
                conn?.disconnect()
                conn = (URL(current).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = connectMs
                    readTimeout = readMs
                    useCaches = false
                    instanceFollowRedirects = false
                    headers.forEach { (k, v) -> setRequestProperty(k, v) }
                }
                val code = conn.responseCode
                if (code in 301..308) {
                    val loc = conn.getHeaderField("Location")?.trim()
                    if (loc.isNullOrEmpty()) break
                    val next = resolveUrl(current, loc) ?: break
                    current = next
                    redirects++
                    // Se il redirect punta direttamente a uno stream live (.m3u8/.mpd/.ts/Xtream), fermati subito!
                    if (isDirectStreamUrl(current) && !isPlaylistOrXtreamUrl(current) && !isVodUrl(current)) {
                        return SmartFetchResult(current, isStream = true, text = null)
                    }
                    continue
                }
                if (code !in 200..299) return null
                val ctype = (conn.contentType ?: "").lowercase(Locale.ROOT)
                val isVideoMime = ctype.startsWith("video/") ||
                    ctype.startsWith("audio/") ||
                    "mpegurl" in ctype ||
                    "dash+xml" in ctype ||
                    ctype.startsWith("application/octet-stream")
                if (isVideoMime) {
                    // Nota: .m3u8 di tipo playlist multi-canale inizia con #EXTINF e ha tanti canali;
                    // un .m3u8 di singolo stream live contiene #EXT-X-TARGETDURATION o #EXT-X-STREAM-INF.
                    if ("mpegurl" in ctype && !isDirectStreamUrl(current)) {
                        val txt = openDecodedStream(conn).use { stream ->
                            val limited = LimitedInputStream(stream, maxBytes.toLong())
                            BufferedReader(InputStreamReader(limited, Charsets.UTF_8), 8192).use { it.readText() }
                        }
                        val isHlsManifest = "#EXT-X-TARGETDURATION" in txt || "#EXT-X-STREAM-INF" in txt || "#EXT-X-MEDIA-SEQUENCE" in txt
                        return if (isHlsManifest) SmartFetchResult(current, isStream = true, text = null)
                        else SmartFetchResult(current, isStream = false, text = txt)
                    }
                    return SmartFetchResult(current, isStream = true, text = null)
                }
                val txt = openDecodedStream(conn).use { stream ->
                    val limited = LimitedInputStream(stream, maxBytes.toLong())
                    BufferedReader(InputStreamReader(limited, Charsets.UTF_8), 8192).use { it.readText() }
                }
                if ("#EXT-X-TARGETDURATION" in txt || "#EXT-X-STREAM-INF" in txt || "#EXT-X-MEDIA-SEQUENCE" in txt) {
                    return SmartFetchResult(current, isStream = true, text = null)
                }
                return SmartFetchResult(current, isStream = false, text = txt)
            }
            null
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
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
