package it.pez8

/** Cerca una partita nei nomi delle playlist, senza indovinare il palinsesto di un'emittente. */
internal object LaLigaChannels {
    private val regionPrefix = Regex("""^\s*\p{So}*\s*(?:[|\[]?\s*[a-z]{2,3}\s*[|\]:-]+\s*)*""")
    private val separators = Regex("""[^a-z0-9]+""")
    private val otherTeams = Regex("""\b(femenino|femenina|femeni|women|femminile|u1[789]|u2[013]|juvenil)\b""")
    private val clubWords = Regex("""\b(fc|cf|rcd|rc|ca|ud|cd|club|fhd|uhd|hd|sd|4k)\b""")
    private val spaces = Regex("""\s+""")
    private val variants = listOf(
        "Atlético Madrid" to listOf("atletico madrid atletico m", "atletico de madrid", "atletico madrid", "atletico m"),
        "Real Betis" to listOf("betis siviglia betis s", "real betis balompie", "betis siviglia", "betis"),
        "Athletic Bilbao" to listOf("athletic bilbao athletic b", "athletic bilbao", "athletic b", "athletic"),
        "Real Sociedad" to listOf("real sociedad real s", "real sociedad de futbol", "real s"),
        "Rayo Vallecano" to listOf("rayo vallecano rayo v", "rayo vallecano de madrid", "rayo v"),
        "Racing Santander" to listOf("racing santander racing s", "real racing de santander", "racing s"),
        "Deportivo La Coruña" to listOf("deportivo la coruna deportivo l", "deportivo l"),
        "Barcellona" to listOf("barcelona"),
        "Siviglia" to listOf("sevilla"),
        "Celta Vigo" to listOf("celta de vigo")
    )
    private val labels = variants.flatMap { (label, aliases) ->
        (aliases + FixtureParsers.fold(label)).map { it to label }
    }.toMap()
    private val aliasPattern = Regex("""\b(?:${labels.keys.sortedByDescending { it.length }.joinToString("|") { Regex.escape(it) }})\b""")

    private fun plain(name: String): String = separators.replace(regionPrefix.replace(FixtureParsers.fold(name), ""), " ").trim()

    fun displayName(name: String): String = labels[plain(name)] ?: name

    private fun normalized(plainName: String): String {
        val noClubWords = spaces.replace(clubWords.replace(plainName, " "), " ").trim()
        return aliasPattern.replace(noClubWords) { FixtureParsers.fold(labels.getValue(it.value)) }
    }

    class Index(playlist: List<Channel>) {
        private val eventLabels = Regex("""\b(dazn|la ?liga)\b""")
        private val names = playlist.mapNotNull { channel ->
            if (channel.url.isBlank()) return@mapNotNull null
            val name = plain(channel.name)
            if (otherTeams.containsMatchIn(name)) return@mapNotNull null
            val label = if (channel.category == Categorizer.DAZN_LALIGA) eventLabels.replace(name, " ") else name
            val team = normalized(label)
            val key = if (channel.category == Categorizer.DAZN_LALIGA && team == "deportivo") "deportivo la coruna" else team
            channel to " $key "
        }

        fun candidates(home: String, away: String): Pair<List<Channel>, List<Channel>> {
            val homeName = normalized(plain(home))
            val awayName = normalized(plain(away))
            if (homeName.isBlank() || awayName.isBlank() || homeName == awayName) return emptyList<Channel>() to emptyList()
            val homeKey = " $homeName "
            val awayKey = " $awayName "
            val match = ArrayList<Channel>()
            val team = ArrayList<Channel>()
            for ((channel, name) in names) {
                if (name == homeKey) team.add(channel)
                else if (homeKey in name && awayKey in name) match.add(channel)
            }
            return match to team
        }
    }
}
