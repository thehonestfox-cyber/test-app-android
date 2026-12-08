package it.pez8

/** Abbina feed per partita e canali dichiarati dalla guida, senza indovinare un numerato Sky. */
internal object ItalianEventChannels {
    private val nonAlnum = Regex("[^a-z0-9]+")
    private val under = Regex("""\b(?:under|u)\s+(\d{2})\b|\bunder(\d{2})\b""")
    private val nextGen = Regex("""\bnext\s*gen(?:eration)?\b""")
    private val identity = Regex("""u\d{2}|nextgen|primavera|juniores|women|femminile|femminina|academy""")
    private val clubWords = setOf("fc", "ac", "as", "ss", "us", "ssd", "srl", "calcio", "football", "club")
    private val teamAliases = mapOf(
        "guidonia m" to "guidonia montecelio", "guidonia" to "guidonia montecelio",
        "ospitaletto f" to "ospitaletto franciacorta", "ospitaletto" to "ospitaletto franciacorta",
        "arzignano v" to "arzignano valchiampo", "arzignano" to "arzignano valchiampo",
        "atalante u23" to "atalanta u23", "juve nextgen" to "juventus nextgen",
        "juve" to "juventus", "internazionale" to "inter"
    )
    private val itTag = setOf("it", "ita", "italia", "italy")
    private val streamTags = setOf("fhd", "hd", "uhd", "sd", "4k", "hevc", "h265", "h264", "1080p", "720p", "2160p", "50fps", "60fps", "backup")
    private val numbered = Regex("(?:skysport|sky)(25[1-9])")
    private val calcio = Regex("sky(?:sport)?calcio(25[1-9]|[1-9])")
    private val skyNames = setOf("arena", "calcio", "max", "mix", "1", "uno")
    private val shifted = Regex("""\+\s*\d+\b""")
    private val versus = Regex("""\s*[-–—−]\s*|\s+v(?:s\.?)?\s+""", RegexOption.IGNORE_CASE)
    private val label = Regex("""^(?:(?:it|ita|italia|italy)\s*[|:/-]+\s*|(?:lega\s*pro|(?:uefa\s+)?(?:champions|europa(?:\s+conference)?|conference)\s+league|serie\s*[abc](?:\s+bkt)?|sky\s+sport(?:\s+\w+)?)\s*[:|]\s*)+""")
    private val nonLive = Regex("""\b(highlights?|sintesi|replica|replay|differita)\b""")

    private fun tokens(s: String) = nonAlnum.replace(s, " ").trim().split(' ').filter { it.isNotEmpty() }

    private fun team(s: String): String {
        val folded = nextGen.replace(under.replace(FixtureParsers.fold(s)) {
            "u" + it.groupValues[1].ifEmpty { it.groupValues[2] }
        }, "nextgen")
        val cleaned = tokens(folded).filterNot { it in clubWords || it in streamTags }.joinToString(" ")
        return teamAliases[cleaned] ?: cleaned
    }

    private fun pairs(title: String): Sequence<Pair<String, String>> {
        val folded = FixtureParsers.fold(title).trimStart { !it.isLetterOrDigit() }
        val clean = label.replace(folded, "")
        if (nonLive.containsMatchIn(clean)) return emptySequence()
        return versus.findAll(clean).mapNotNull { split ->
            val home = team(clean.substring(0, split.range.first))
            val away = team(clean.substring(split.range.last + 1))
            if (home.isBlank() || away.isBlank() || home == away) null else home to away
        }
    }

    private fun sameGuideTeam(a: String, b: String): Boolean {
        if (a == b) return true
        val ta = a.split(' ').toSet()
        val tb = b.split(' ').toSet()
        return ta.filter(identity::matches).toSet() == tb.filter(identity::matches).toSet() &&
            (ta.containsAll(tb) || tb.containsAll(ta)) && (ta intersect tb).any { it.length >= 4 && !identity.matches(it) }
    }

    fun guideNames(f: Fixture, guide: List<SkyMatch>): List<String> {
        val home = team(f.home)
        val away = team(f.away)
        if (home.isBlank() || away.isBlank()) return emptyList()
        val exact = home to away
        var partial: List<String>? = null
        for (entry in guide) {
            for (pair in pairs(entry.teams)) {
                if (pair == exact) return sortGuide(entry.channels)
                if (partial == null && sameGuideTeam(home, pair.first) && sameGuideTeam(away, pair.second)) partial = entry.channels
            }
        }
        return sortGuide(partial.orEmpty())
    }

    private fun sortGuide(channels: List<String>) = channels.distinct().sortedBy {
        if (skyKey(it)?.startsWith("sky sport 25") == true) 0 else 1
    }

    /** Solo sinonimi del canale esatto. Un +1, Sky Sports UK o un numero vicino non sono equivalenti. */
    fun skyKey(s: String): String? {
        val raw = FixtureParsers.fold(s)
        if (!raw.contains("sky") || shifted.containsMatchIn(raw)) return null
        val words = tokens(raw).dropWhile { it in itTag }.dropLastWhile { it in itTag }
            .filterNot { it in streamTags }.map { if (it == "uno") "1" else it }
        val compact = words.joinToString("")
        numbered.matchEntire(compact)?.let { return "sky sport ${it.groupValues[1]}" }
        calcio.matchEntire(compact)?.let {
            val n = it.groupValues[1]
            return "sky sport ${if (n.length == 1) "25$n" else n}"
        }
        if (compact == "skycalcio" || compact == "skysportcalcio") return "sky sport calcio"
        val suffix = compact.removePrefix("skysport")
        if (suffix != compact && suffix in skyNames) return "sky sport ${if (suffix == "uno") "1" else suffix}"
        return null
    }

    class Index(playlist: List<Channel>, private val priority: Comparator<Channel>) {
        private val fixtures = HashMap<Pair<String, String>, MutableList<Channel>>()
        private val homes = HashMap<String, MutableList<Channel>>()
        private val sky = HashMap<String, MutableList<Channel>>()

        init {
            for (ch in playlist) {
                if (ch.url.isBlank() || nonLive.containsMatchIn(FixtureParsers.fold(ch.rawName))) continue
                val home = team(ch.name)
                if (home.isNotBlank()) homes.getOrPut(home) { ArrayList() }.add(ch)
                val skyName = skyKey(ch.rawName.ifBlank { ch.name })
                if (skyName != null) sky.getOrPut(skyName) { ArrayList() }.add(ch)
                val keys = (pairs(ch.rawName) + (if (ch.name == ch.rawName) emptySequence() else pairs(ch.name))).distinct()
                for (key in keys) fixtures.getOrPut(key) { ArrayList() }.add(ch)
            }
        }

        /** Il calendario UEFA fornisce un titolo unico, anche senza spazi intorno al trattino. */
        fun cupCandidates(title: String, guide: List<String>, exactBroadcaster: (String) -> List<Channel>): List<Channel> {
            val teams = pairs(title).toList()
            val eventFeeds = teams.flatMap { fixtures[it].orEmpty() }.distinct().sortedWith(priority)
            val broadcasters = sortGuide(guide).flatMap { name ->
                when {
                    name.isBlank() || name.trim().equals("Sky", true) -> emptyList()
                    skyKey(name) != null -> fromGuide(listOf(name))
                    else -> exactBroadcaster(name).filter { it.url.isNotBlank() }
                }
            }
            // Con un trattino interno al nome del club, non scegliere una squadra ambigua.
            val homeFeed = teams.singleOrNull()?.let { homes[it.first].orEmpty().sortedWith(priority) }.orEmpty()
            return (eventFeeds + broadcasters + homeFeed).distinct()
        }

        fun event(f: Fixture): List<Channel> = fixtures[team(f.home) to team(f.away)].orEmpty().sortedWith(priority)
        fun home(f: Fixture): List<Channel> = homes[team(f.home)].orEmpty().sortedWith(priority)
        fun fromGuide(names: List<String>): List<Channel> = names.flatMap { name ->
            sky[skyKey(name)].orEmpty().sortedWith(priority)
        }
    }
}
