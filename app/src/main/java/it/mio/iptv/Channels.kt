package it.mio.iptv

import android.content.Context
import java.text.Normalizer

/** Un canale già "pulito": nome senza FHD/HD, categoria e loghi candidati. */
data class Channel(
    val name: String,        // es. "RAI 1"
    val rawName: String,     // es. "RAI 1 FHD" (come scritto nella playlist)
    val quality: String,     // "4K", "FHD", "HD", "SD" oppure ""
    val category: String,    // es. "Canali TV", "SKY"
    val url: String,
    val logos: List<String>, // URL da provare in ordine
    val time: String = "",   // non si usa più (l'orario a mano è stato tolto); resta solo per i vecchi codici di esportazione
    val start: Long = 0L,    // inizio dell'evento in millisecondi (eventi creati da soli dai siti delle leghe); 0 = non noto
    val evKey: String = "",  // chiave stabile della partita (eventi automatici): serve a ricordare modifiche e rimozioni dell'admin
    val highlight: String = "",  // id del video YouTube con gli highlights DAZN (solo Serie A, partita finita); "" = nessuno
    val tv: String = "",     // canali della guida che trasmettono l'evento (calendario MandraKodi); "" = non noti
    val fallbacks: List<String> = emptyList(), // URL alternativi da provare se il flusso principale non parte
    val sourceRank: Int = 1  // priorità della fonte (0 = DTT ufficiale, 1 = playlist utente, 2 = Mandra auto, 3 = playlist default)
)

/**
 * Converte qualsiasi URL live Xtream (con `.ts`, senza estensione o senza `/live/`) direttamente in HLS (`.m3u8`),
 * preservando query e intestazioni `|...`. Così nessun flusso Xtream passa mai in MPEG-TS!
 */
object XtreamHls {
    private val liveUrlRe = Regex(
        """^(https?://[^/]+(?:/[^/?#]+)*?)/(live/)?([^/?#]+)/([^/?#]+)/([A-Za-z0-9_-]+)(?:\.(ts|m3u8))?(\?[^#]*)?$""",
        RegexOption.IGNORE_CASE
    )
    private val nonLiveSegs = setOf(
        "movie", "series", "timeshift", "live", "hls", "vod", "play",
        "vavoo-iptv", "live2", "channel", "channels", "stream", "streams"
    )

    fun normalize(url: String): String {
        val bar = url.indexOf('|')
        val raw = if (bar > 0) url.substring(0, bar) else url
        val pipe = if (bar > 0) url.substring(bar) else ""
        val m = liveUrlRe.matchEntire(raw) ?: return url
        val base = m.groupValues[1]
        val hasLiveSeg = m.groupValues[2].isNotEmpty()
        val user = m.groupValues[3]
        val pass = m.groupValues[4]
        val id = m.groupValues[5]
        val ext = m.groupValues[6]
        if (user.lowercase() in nonLiveSegs || pass.lowercase() in nonLiveSegs) return url
        // Se non c'è "/live/", converti solo quando la base è l'host radice e l'ID è numerico
        // (evita di riscrivere CDN normali come https://cdn.../content/ch01/master.m3u8!)
        val isRootHost = base.indexOf('/', startIndex = 8) < 0
        if (!hasLiveSeg && (!isRootHost || !id.all { it.isDigit() })) return url
        val query = m.groupValues[7]
        return "$base/live/$user/$pass/$id.m3u8$query$pipe"
    }

    fun isExplicitTs(url: String): Boolean =
        url.substringBefore('|').substringBefore('?').endsWith(".ts", ignoreCase = true)
}

/** Legge una playlist M3U e crea i Channel (con categoria e logo automatici). */
object M3U {
    private val groupRe = Regex("group-title=\"([^\"]*)\"", RegexOption.IGNORE_CASE)
    private val logoRe = Regex("tvg-logo=\"([^\"]*)\"", RegexOption.IGNORE_CASE)

    fun parse(text: String, sourceRank: Int = 1): List<Channel> =
        parse(java.io.BufferedReader(java.io.StringReader(text)), sourceRank)

    /** Parsing riga per riga: evita di caricare in RAM file M3U enormi (decine di MB) durante la riproduzione. */
    fun parse(reader: java.io.BufferedReader, sourceRank: Int = 1): List<Channel> {
        val out = ArrayList<Channel>()
        var name = ""
        var group = ""
        var logo = ""
        var ua = ""       // #EXTVLCOPT:http-user-agent=...
        var ref = ""      // #EXTVLCOPT:http-referrer=...
        var origin = ""   // #EXTVLCOPT:http-header=Origin: ...
        while (true) {
            val raw = reader.readLine() ?: break
            val l = raw.trim()
            if (l.isEmpty()) continue
            if (l.startsWith("#EXTINF")) {
                name = if (l.contains(',')) l.substringAfterLast(',').trim() else ""
                group = groupRe.find(l)?.groupValues?.get(1)?.trim() ?: ""
                logo = logoRe.find(l)?.groupValues?.get(1)?.trim() ?: ""
                ua = ""
                ref = ""
                origin = ""
            } else if (l.startsWith("#EXTVLCOPT:", ignoreCase = true)) {
                val opt = l.substringAfter(':')
                val v = opt.substringAfter('=', "").trim().removeSurrounding("\"")
                when (opt.substringBefore('=').trim().lowercase()) {
                    "http-user-agent" -> ua = v
                    "http-referrer", "http-referer" -> ref = v
                    "http-header" -> {
                        val hk = v.substringBefore(':').trim()
                        val hv = v.substringAfter(':', "").trim()
                        if (hk.equals("origin", ignoreCase = true) && hv.isNotEmpty()) origin = hv
                    }
                }
            } else if (!l.startsWith("#")) {
                var u = XtreamHls.normalize(l)
                if (XtreamHls.isExplicitTs(u)) {
                    ua = ""; ref = ""; origin = ""; name = ""; group = ""; logo = ""
                    continue
                }
                if ((ua.isNotEmpty() || ref.isNotEmpty() || origin.isNotEmpty()) && !u.contains('|')) {
                    val parts = mutableListOf<String>()
                    if (ua.isNotEmpty()) parts += "User-Agent=" + java.net.URLEncoder.encode(ua, "UTF-8")
                    if (ref.isNotEmpty()) parts += "Referer=" + java.net.URLEncoder.encode(ref, "UTF-8")
                    if (origin.isNotEmpty()) parts += "Origin=" + java.net.URLEncoder.encode(origin, "UTF-8")
                    u = u + "|" + parts.joinToString("&")
                }
                out.add(Categorizer.build(name.ifEmpty { u }, group, logo, u, sourceRank))
                ua = ""
                ref = ""
                origin = ""
                name = ""
                group = ""
                logo = ""
            }
        }
        return out
    }
}

/**
 * Pulisce i nomi e assegna la categoria in automatico.
 * Per aggiungere/cambiare categorie basta modificare la lista `rules` qui sotto:
 * vince la prima regola che corrisponde al nome del canale.
 */
object Categorizer {
    const val ALTRI = "Altri"

    // Ordine in cui compaiono le categorie (quelle non elencate vanno dopo, in ordine alfabetico)
    private val ORDER = listOf(
        "Canali TV", "SKY", "Sport", "Cinema e Serie", "Notizie", "Bambini", "Musica", "Documentari"
    )

    private val rules: List<Pair<String, Regex>> = listOf(
        "SKY" to Regex("""\bSKY\b"""),
        "Canali TV" to Regex(
            """^(RAI|CANALE ?5|ITALIA ?1|RETE ?4|LA ?7D?|LA ?7 ?CINEMA|LA ?5|TV ?8|NOVE|20|IRIS|MEDIASET|CIELO|""" +
                """REAL ?TIME|DMAX|GIALLO|TOP ?CRIME|FOCUS|WARNER ?TV|K2|FRISBEE|BOING|PARAMOUNT|TGCOM ?24|""" +
                """CINE ?34|CARTOONITO|SUPER ?TENNIS|TWENTY ?SEVEN|CANALE ?DIECI|CANALE ?OTTO|DEEJAY ?TV|""" +
                """CANALE ITALIA|RTL ?102\.?5|MTV|COMEDY CENTRAL|FOOD NETWORK|HGTV|MOTOR ?TREND|TV ?2000)\b"""
        ),
        "Sport" to Regex(
            """\b(DAZN|EUROSPORT|SPORT|CALCIO|SERIE A|SERIE B|F1|MOTOGP|TENNIS|BASKET|NBA|NFL|ARENA|""" +
                """PREMIER LEAGUE|LA LIGA|CHAMPIONS|ZONA|BEIN|RACING|GOLF)\b"""
        ),
        "Cinema e Serie" to Regex(
            """\b(CINEMA|MOVIE|MOVIES|FILM|PREMIUM|CRIME|SERIE|SERIES|FOX|AXN|COMEDY|HBO|ACTION|HORROR|""" +
                """THRILLER|DRAMA|ROMANCE|CINE)\b"""
        ),
        "Notizie" to Regex("""\b(NEWS|TG|TG24|NOTIZIE|EURONEWS|CNN|BBC|AL JAZEERA|BLOOMBERG|CNBC)\b"""),
        "Bambini" to Regex(
            """\b(KIDS|BAMBINI|CARTOON|CARTOONS|DISNEY|NICK|NICKELODEON|BABY|JUNIOR|DEAKIDS|DEA KIDS|""" +
                """GIM|BOOMERANG|TOONS)\b"""
        ),
        "Musica" to Regex(
            """\b(MTV|MUSIC|MUSICA|RADIO|VH1|HIT|HITS|DEEJAY|RTL|KISS|VIRGIN|CAPITAL|M2O|TRACE|HIP HOP)\b"""
        ),
        "Documentari" to Regex(
            """\b(DISCOVERY|HISTORY|NATIONAL GEOGRAPHIC|NAT GEO|DOCUMENTARIES|DOCUMENTARI|NATURE|GEO|""" +
                """ANIMAL|SCIENCE|CACCIA|PESCA)\b"""
        )
    )

    private val genericGroups = setOf("undefined", "uncategorized", "other", "others", "altri", "general", "")

    private val brackets = Regex("""[\[(][^\])]*[\])]""")
    private val langPrefix = Regex("""^\s*[|\[]?\s*(IT|ITA|ITALIA|ITALY)\s*[|\]:\-]+\s*""", RegexOption.IGNORE_CASE)
    private val q4k = Regex("""\b(4K|UHD)\b""", RegexOption.IGNORE_CASE)
    private val qFhd = Regex("""\b(FHD|FULL HD)\b""", RegexOption.IGNORE_CASE)
    private val qHd = Regex("""\b(HD|720P?)\b""", RegexOption.IGNORE_CASE)
    private val qSd = Regex("""\bSD\b""", RegexOption.IGNORE_CASE)
    private val junk = Regex(
        """\b(4K|UHD|FHD|FULL HD|HD|SD|HEVC|H265|H264|HDR|1080P?|720P?|50FPS|60FPS)\b""",
        RegexOption.IGNORE_CASE
    )
    private val spaces = Regex("""\s+""")
    private val diacritics = Regex("""\p{M}+""")

    private fun stripAccents(s: String): String {
        var ascii = true
        for (i in 0 until s.length) {
            if (s[i].code >= 128) {
                ascii = false
                break
            }
        }
        if (ascii) return s
        return Normalizer.normalize(s, Normalizer.Form.NFD).replace(diacritics, "")
    }

    /** "IT: RAI 1 FHD [50fps]" -> ("RAI 1", "FHD") */
    fun clean(raw: String): Pair<String, String> {
        var s = raw
        val quality = when {
            q4k.containsMatchIn(s) -> "4K"
            qFhd.containsMatchIn(s) -> "FHD"
            qHd.containsMatchIn(s) -> "HD"
            qSd.containsMatchIn(s) -> "SD"
            else -> ""
        }
        s = langPrefix.replace(s, "")
        s = junk.replace(s, " ")
        if (s.indexOf('[') >= 0 || s.indexOf('(') >= 0) s = brackets.replace(s, " ")
        if (s.indexOf('_') >= 0) s = s.replace('_', ' ')
        s = spaces.replace(s, " ").trim().trim('-', '|', ':', ' ')
        return (if (s.isEmpty()) raw.trim() else s) to quality
    }

    private fun categorize(cleanName: String, group: String): String {
        val n = stripAccents(cleanName).uppercase()
        for ((cat, re) in rules) if (re.containsMatchIn(n)) return cat
        val g = group.trim()
        return if (g.lowercase() in genericGroups) ALTRI else g
    }

    fun build(rawName: String, group: String, logo: String, url: String, sourceRank: Int = 1): Channel {
        val (name, quality) = clean(rawName)
        val logos = mutableListOf<String>()
        if (logo.startsWith("http", ignoreCase = true)) logos.add(logo)
        Logos.repoUrl(name)?.let { logos.add(it) }
        return Channel(name, rawName, quality, categorize(name, group), url, logos, sourceRank = sourceRank)
    }

    fun sortCategories(cats: Collection<String>): List<String> =
        cats.sortedWith(compareBy<String>(
            { if (it == ALTRI) 2 else if (it in ORDER) 0 else 1 },
            { ORDER.indexOf(it) },
            { it.lowercase() }
        ))

    private fun qualityRank(q: String) = when (q) { "4K" -> 5; "FHD" -> 4; "HD" -> 3; "" -> 2; else -> 1 }

    // Confronto naturale senza allocazioni (niente Regex o liste temporanee su 100.000+ canali)
    private fun compareNatural(a: String, b: String): Int {
        var ia = 0
        var ib = 0
        val na = a.length
        val nb = b.length
        while (ia < na && ib < nb) {
            val ca = a[ia]
            val cb = b[ib]
            if (ca in '0'..'9' && cb in '0'..'9') {
                var za = ia
                while (za < na && a[za] == '0') za++
                var ea = za
                while (ea < na && a[ea] in '0'..'9') ea++

                var zb = ib
                while (zb < nb && b[zb] == '0') zb++
                var eb = zb
                while (eb < nb && b[eb] in '0'..'9') eb++

                val lenA = ea - za
                val lenB = eb - zb
                if (lenA != lenB) return lenA - lenB
                for (k in 0 until lenA) {
                    val d = a[za + k] - b[zb + k]
                    if (d != 0) return d
                }
                ia = ea
                ib = eb
            } else {
                val la = ca.lowercaseChar()
                val lb = cb.lowercaseChar()
                if (la != lb) return la.compareTo(lb)
                ia++
                ib++
            }
        }
        return (na - ia) - (nb - ib)
    }

    /** Ordine "naturale": RAI 1, RAI 2, ... RAI 10 (e a parità di nome, qualità migliore prima). */
    val channelOrder = Comparator<Channel> { a, b ->
        val c = compareNatural(a.name, b.name)
        if (c != 0) c else qualityRank(b.quality) - qualityRank(a.quality)
    }

    /** Ordina in modo naturale senza allocazioni intermedie (veloce anche oltre 100.000 canali). */
    fun sortChannels(list: List<Channel>): List<Channel> = list.sortedWith(channelOrder)
}

/**
 * Loghi di riserva: se la playlist non ha tvg-logo, cerca il canale nell'elenco
 * (assets/logos_it.txt) dell'archivio pubblico github.com/tv-logo/tv-logos.
 */
object Logos {
    private const val BASE = "https://raw.githubusercontent.com/tv-logo/tv-logos/main/countries/italy/"

    @Volatile
    private var index: Map<String, String> = emptyMap()

    private val aliases = mapOf(
        "raiuno" to "rai1", "raidue" to "rai2", "raitre" to "rai3",
        "raiquattro" to "rai4", "raicinque" to "rai5", "20mediaset" to "20",
        "dazn1" to "zonadazn", "dazn" to "daznchannel",
        "skysport1" to "skysportuno", "skysportbasket" to "skysportnba",
        "skysportmix" to "skysport", "skysportlegend" to "skysport"
    )
    private val hdTag = Regex("""-(hd|hz)(?=-|$)""")

    private fun compact(s: String) = s.lowercase().filter { it.isLetterOrDigit() }

    fun init(ctx: Context) {
        if (index.isNotEmpty()) return
        val files = ctx.assets.open("logos_it.txt").bufferedReader().readLines()
            .map { it.trim() }.filter { it.endsWith(".png") }
        fun key(path: String): String {
            val base = path.substringAfterLast('/').removeSuffix(".png").removeSuffix("-it")
            return compact(hdTag.replace(base, ""))
        }
        val map = mutableMapOf<String, String>()
        // prima le versioni normali, poi quelle HD solo se mancano
        files.filter { !it.startsWith("hd/") }.forEach { map.putIfAbsent(key(it), it) }
        files.filter { it.startsWith("hd/") }.forEach { map.putIfAbsent(key(it), it) }
        index = map
    }

    fun repoUrl(cleanName: String): String? {
        val k = compact(cleanName)
        val lookup = aliases[k] ?: k
        val path = index[lookup]
            ?: (if (lookup.startsWith("skysport25")) index["skysport"] else null)
            ?: return null
        return BASE + path
    }
}
