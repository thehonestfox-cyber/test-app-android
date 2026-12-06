package it.pez8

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
    val end: Long = 0L,      // fine stimata dell'evento in millisecondi; 0 = usa durata predefinita (start + 3h)
    val evKey: String = "",  // chiave stabile della partita (eventi automatici): serve a ricordare modifiche e rimozioni dell'admin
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
    private val vodPathRe = Regex("""/(movie|series)/""", RegexOption.IGNORE_CASE)
    private val vodExtRe = Regex("""\.(mp4|mkv|avi|mov|wmv|flv|webm|m4v)$""", RegexOption.IGNORE_CASE)

    fun parse(text: String, sourceRank: Int = 1, includeForeign: Boolean = false): List<Channel> =
        parse(java.io.BufferedReader(java.io.StringReader(text)), sourceRank, includeForeign)

    /**
     * Scarta sempre VOD, canali per adulti e separatori. Per impostazione predefinita
     * mantiene il filtro italiano; la ricerca degli eventi può includere tutte le regioni.
     */
    fun parse(reader: java.io.BufferedReader, sourceRank: Int = 1, includeForeign: Boolean = false): List<Channel> {
        val explicitItOut = ArrayList<Channel>()
        val genericOut = ArrayList<Channel>()
        var sawForeign = false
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
                val curName = name
                val curGroup = group
                val curLogo = logo
                val curUa = ua
                val curRef = ref
                val curOrigin = origin
                ua = ""; ref = ""; origin = ""; name = ""; group = ""; logo = ""

                val cleanUrlPath = l.substringBefore('|').substringBefore('?')
                if (vodPathRe.containsMatchIn(cleanUrlPath) || vodExtRe.containsMatchIn(cleanUrlPath)) continue
                var u = XtreamHls.normalize(l)
                if (XtreamHls.isExplicitTs(u)) continue

                if (curName.isNotEmpty()) {
                    if (VegetaPlaylists.isAdultOrSeparator(curName, curGroup)) continue
                    val grpIt = !includeForeign && VegetaPlaylists.isItalianGroup(curGroup)
                    val grpFor = !includeForeign && !grpIt && VegetaPlaylists.isForeignText(curGroup)
                    if (grpFor) {
                        sawForeign = true
                        continue
                    }
                    val nameIt = !includeForeign && (grpIt || VegetaPlaylists.isItalianChannel(curName))
                    val nameFor = !includeForeign && !nameIt && VegetaPlaylists.isForeignText(curName)
                    if (nameFor) {
                        sawForeign = true
                        continue
                    }
                    if ((curUa.isNotEmpty() || curRef.isNotEmpty() || curOrigin.isNotEmpty()) && !u.contains('|')) {
                        val parts = mutableListOf<String>()
                        if (curUa.isNotEmpty()) parts += "User-Agent=" + java.net.URLEncoder.encode(curUa, "UTF-8")
                        if (curRef.isNotEmpty()) parts += "Referer=" + java.net.URLEncoder.encode(curRef, "UTF-8")
                        if (curOrigin.isNotEmpty()) parts += "Origin=" + java.net.URLEncoder.encode(curOrigin, "UTF-8")
                        u = u + "|" + parts.joinToString("&")
                    }
                    val cleanedName = VegetaPlaylists.cleanDisplayName(curName)
                    if (cleanedName.isEmpty()) continue
                    val ch = Categorizer.build(cleanedName, curGroup, curLogo, u, sourceRank)
                    if (nameIt) explicitItOut.add(ch) else genericOut.add(ch)
                } else {
                    if ((curUa.isNotEmpty() || curRef.isNotEmpty() || curOrigin.isNotEmpty()) && !u.contains('|')) {
                        val parts = mutableListOf<String>()
                        if (curUa.isNotEmpty()) parts += "User-Agent=" + java.net.URLEncoder.encode(curUa, "UTF-8")
                        if (curRef.isNotEmpty()) parts += "Referer=" + java.net.URLEncoder.encode(curRef, "UTF-8")
                        if (curOrigin.isNotEmpty()) parts += "Origin=" + java.net.URLEncoder.encode(curOrigin, "UTF-8")
                        u = u + "|" + parts.joinToString("&")
                    }
                    genericOut.add(Categorizer.build(u, curGroup, curLogo, u, sourceRank))
                }
            }
        }
        return if (sawForeign) explicitItOut else explicitItOut + genericOut
    }
}

/**
 * Pulisce i nomi e assegna la categoria in automatico.
 * Per aggiungere/cambiare categorie basta modificare la lista `rules` qui sotto:
 * vince la prima regola che corrisponde al nome del canale.
 */
object Categorizer {
    const val ALTRI = "Altro"
    const val DAZN_LALIGA = "DAZN - LaLiga"

    // Ordine fisso delle categorie italiane richieste dall'utente
    private val ORDER = listOf(
        "Canali TV",
        "DAZN",
        DAZN_LALIGA,
        "SKY",
        "Serie A",
        "Serie B",
        "Mediaset Infinity",
        "Prime Video",
        ALTRI
    )

    private val daznRe = Regex("""\b(DAZN|ZONA\s*DAZN)\b""")
    private val primeRe = Regex("""\b(PRIME\s*VIDEO|AMAZON\s*PRIME|AMAZON\s*SPORT|PRIME\s*SPORT|AMAZON\s*EVENT)\b""")
    private val infinityRe = Regex("""\b(MEDIASET\s*INFINITY|INFINITY\s*\+|INFINITY\s*PLUS|INFINITY\s*LIVE|INFINITY\s*SPORT|INFINITY\s*CHAMPIONS|MEDIASET\s*PLAY)\b""")
    private val serieAGroupRe = Regex("""\b(SERIE\s*A|LEGA\s*SERIE\s*A)\b""")
    private val serieBGroupRe = Regex("""\b(SERIE\s*B|SERIE\s*BKT|LEGA\s*B)\b""")
    private val serieANameRe = Regex(
        """\b(SERIE\s*A|ATALANTA|BOLOGNA|CAGLIARI|COMO|EMPOLI|FIORENTINA|FROSINONE|GENOA|HELLAS\s*VERONA|""" +
            """VERONA|INTER|INTERNAZIONALE|JUVENTUS|JUVE(?!\s*STABIA)|LAZIO|LECCE|MILAN|MONZA|NAPOLI|PARMA|""" +
            """ROMA|SALERNITANA|SASSUOLO|TORINO|UDINESE|VENEZIA)\b"""
    )
    private val serieBNameRe = Regex(
        """\b(SERIE\s*B|SERIE\s*BKT|AREZZO|ASCOLI|AVELLINO|BARI|BENEVENTO|BRESCIA|CARRARESE|CATANZARO|""" +
            """CESENA|CITTADELLA|COSENZA|CREMONESE|FERALPISALO|JUVE\s*STABIA|MANTOVA|MODENA|PADOVA|PALERMO|""" +
            """PERUGIA|PESCARA|PISA|REGGIANA|SAMPDORIA|SPEZIA|SUDTIROL|TERNANA|VICENZA|VIRTUS\s*ENTELLA|ENTELLA)\b"""
    )
    private val skyRe = Regex("""\b(SKY|PRIMAFILA|PRIMA\s*FILA|NOW\s*TV|NOW\s*SPORT)\b""")
    private val canaliTvRe = Regex(
        """^(RAI\b|RAI\s*\d|CANALE\s*5|ITALIA\s*1|ITALIA\s*2|RETE\s*4|LA\s*7D?|LA\s*7\s*CINEMA|LA\s*5|""" +
            """TV\s*8|NOVE|20\b|20\s*MEDIASET|IRIS|MEDIASET\s*(EXTRA|ITALIA|TGCOM|1|2)|CIELO|REAL\s*TIME|""" +
            """DMAX|GIALLO|TOP\s*CRIME|FOCUS|WARNER\s*TV|K2|FRISBEE|BOING|CARTOONITO|PARAMOUNT|""" +
            """TGCOM\s*24|CINE\s*34|SUPER\s*TENNIS|SPORTITALIA|SOLO\s*CALCIO|SI\s*SOLOCALCIO|""" +
            """TWENTY\s*SEVEN|27\s*TWENTYSEVEN|CANALE\s*DIECI|CANALE\s*OTTO|DEEJAY\s*TV|CANALE\s*ITALIA|""" +
            """RTL\s*102\.?5|RADIOFRECCIA|RADIO\s*ITALIA\s*TV|RDS\s*SOCIAL|KISS\s*KISS|FOOD\s*NETWORK|""" +
            """HGTV|MOTOR\s*TREND|TV\s*2000|SENATO\s*TV|CAMERA\s*DEI\s*DEPUTATI|SAN\s*MARINO\s*RTV|""" +
            """SUPERTENNIS|SUPER!|EQU\s*TV|ALMA\s*TV|DONNA\s*TV|BYOBLU|CUSANO|7\s*GOLD|TELELOMBARDIA|""" +
            """TOP\s*CALCIO\s*24|ANTENNA\s*3|VIDEOLINA|TELENORBA|TRM)\b"""
    )
    private val canaliTvGroupRe = Regex(
        """\b(NAZIONALI|GENERALI|DIGITALE\s*TERRESTRE|DTT|TIVUSAT|TIVU\s*SAT|CANALI\s*TV|FREE\s*TV|INTRATTENIMENTO\s*TV)\b"""
    )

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

    /**
     * Assegna sempre una delle 8 categorie pulite richieste:
     * Canali TV, DAZN, SKY, Serie A, Serie B, Mediaset Infinity, Prime Video, Altro
     */
    fun categorize(cleanName: String, group: String): String {
        val n = stripAccents(cleanName).uppercase()
        val g = stripAccents(group).uppercase()

        // 1) Piattaforme streaming dedicate (controllate prima per non finire sotto Canali TV o Serie A)
        if (primeRe.containsMatchIn(n) || primeRe.containsMatchIn(g)) return "Prime Video"
        if (infinityRe.containsMatchIn(n) || infinityRe.containsMatchIn(g)) return "Mediaset Infinity"

        // 2) Serie A / Serie B: se il gruppo è esplicito Serie A / Serie B (es. "DAZN SERIE A", "IT | SERIE B")
        //    oppure se il canale è una partita/squadra di Serie A o Serie B (senza essere un canale fisso Sky/Rai)
        val isFixedSkyChannel = skyRe.containsMatchIn(n) && !serieAGroupRe.containsMatchIn(g) && !serieBGroupRe.containsMatchIn(g)
        if (!isFixedSkyChannel) {
            if (serieBGroupRe.containsMatchIn(g) || (!daznRe.containsMatchIn(n) && serieBNameRe.containsMatchIn(n))) {
                return "Serie B"
            }
            if (serieAGroupRe.containsMatchIn(g) || (!daznRe.containsMatchIn(n) && serieANameRe.containsMatchIn(n))) {
                return "Serie A"
            }
        }

        // 3) DAZN (es. DAZN 1, DAZN 2, Zona DAZN, DAZN Eventi...)
        if (daznRe.containsMatchIn(n) || daznRe.containsMatchIn(g)) return "DAZN"

        // 4) SKY (Sky Sport, Sky Cinema, Sky Uno, Sky TG24, Sky Arte, Primafila...)
        if (skyRe.containsMatchIn(n) || skyRe.containsMatchIn(g)) return "SKY"

        // 5) Canali TV (Digitale Terrestre / Nazionali: Rai, Mediaset, La7, TV8, Nove, Sportitalia, ecc.)
        if (canaliTvRe.containsMatchIn(n) || canaliTvGroupRe.containsMatchIn(g)) return "Canali TV"

        // 6) Tutto il resto (Cinema tematici, Bambini, Documentari, Musica, Regionali, ecc.) -> Altro
        return ALTRI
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
