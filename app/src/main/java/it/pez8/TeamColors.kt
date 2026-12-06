package it.pez8

import java.text.Normalizer

/**
 * Colori sociali di Serie A, B, C e LaLiga. La tabella TheSportsDB è inclusa nell'APK;
 * per le squadre senza dati si conserva la palette locale precedente, quando disponibile.
 */
object TeamColors {
    private val accentRe = Regex("""\p{M}+""")
    private val nonAlnumRe = Regex("""[^a-z0-9]+""")
    private val stop = setOf("fc", "ac", "as", "ss", "ssc", "us", "afc", "cf", "sc", "bc", "ud", "cfc", "asd", "calcio", "football", "club", "1907", "1909", "1913", "1919", "1927", "1928", "1898", "1905", "1903", "1893")

    private const val BIANCO = 0xFFFFFF
    private const val NERO = 0x1A1A1A
    private const val ROSSO = 0xC8102E
    private const val GRANATA = 0x7B1E2B
    private const val AZZURRO = 0x12A0D7
    private const val CELESTE = 0x5BA4D8
    private const val BLU = 0x0B2A6B
    private const val GIALLO = 0xFFD100
    private const val VERDE = 0x00853E
    private const val VIOLA = 0x5B2C83

    private val sportsDb = SportsDbTeamColors.entries.mapKeys { norm(it.key) }
    private val oldAliases = mapOf(
        "internazionale" to "inter", "juve" to "juventus", "verona" to "hellas verona",
        "entella" to "virtus entella", "altamura" to "team altamura", "lr vicenza" to "vicenza",
        "atalanta under 23" to "atalanta u23", "inter under 23" to "inter u23",
        "juventus u23" to "juventus next gen", "juventus under 23" to "juventus next gen"
    )
    private val fallback: Map<String, Pair<Int, Int>> = mapOf(
        // ---- Serie A ----
        "atalanta" to (NERO to 0x1E71B8),
        "bologna" to (0x1A2F6B to ROSSO),
        "cagliari" to (ROSSO to BLU),
        "como" to (0x1B4F9C to BIANCO),
        "cremonese" to (ROSSO to 0x8C8C8C),
        "fiorentina" to (VIOLA to BIANCO),
        "genoa" to (ROSSO to BLU),
        "hellas verona" to (GIALLO to BLU),
        "verona" to (GIALLO to BLU),
        "inter" to (0x0B3C7D to NERO),
        "inter milan" to (0x0B3C7D to NERO),
        "internazionale" to (0x0B3C7D to NERO),
        "juventus" to (BIANCO to NERO),
        "lazio" to (CELESTE to BIANCO),
        "lecce" to (ROSSO to GIALLO),
        "milan" to (ROSSO to NERO),
        "napoli" to (AZZURRO to BIANCO),
        "parma" to (GIALLO to BLU),
        "pisa" to (NERO to 0x2E86C1),
        "roma" to (GRANATA to 0xF0BC42),
        "sassuolo" to (VERDE to NERO),
        "torino" to (GRANATA to BIANCO),
        "udinese" to (BIANCO to NERO),
        // ---- Serie B ----
        "avellino" to (VERDE to BIANCO),
        "bari" to (ROSSO to BIANCO),
        "carrarese" to (0xF2C400 to BLU),
        "catanzaro" to (ROSSO to GIALLO),
        "cesena" to (NERO to BIANCO),
        "empoli" to (AZZURRO to BIANCO),
        "virtus entella" to (CELESTE to BIANCO),
        "entella" to (CELESTE to BIANCO),
        "frosinone" to (GIALLO to AZZURRO),
        "juve stabia" to (GIALLO to BLU),
        "mantova" to (ROSSO to BIANCO),
        "modena" to (GIALLO to BLU),
        "monza" to (ROSSO to BIANCO),
        "padova" to (ROSSO to BIANCO),
        "palermo" to (0xF4A6B8 to NERO),
        "pescara" to (CELESTE to BIANCO),
        "reggiana" to (GRANATA to BIANCO),
        "sampdoria" to (0x1B5FAA to BIANCO),
        "spezia" to (NERO to BIANCO),
        "sudtirol" to (ROSSO to BIANCO),
        "venezia" to (NERO to VERDE),
        "lr vicenza" to (ROSSO to BIANCO),
        "vicenza" to (ROSSO to BIANCO),
        "cittadella" to (GRANATA to BIANCO),
        "bolzano" to (ROSSO to BIANCO),
        // ---- Serie C ----
        "albinoleffe" to (0x1B7FC4 to BIANCO),
        "arezzo" to (GRANATA to BIANCO),
        "ascoli" to (NERO to BIANCO),
        "benevento" to (ROSSO to GIALLO),
        "brescia" to (0x1B7FC4 to BIANCO),
        "catania" to (ROSSO to AZZURRO),
        "cosenza" to (ROSSO to BLU),
        "crotone" to (ROSSO to BLU),
        "foggia" to (ROSSO to NERO),
        "lecco" to (BLU to CELESTE),
        "livorno" to (GRANATA to BIANCO),
        "novara" to (AZZURRO to BIANCO),
        "perugia" to (ROSSO to BIANCO),
        "picerno" to (ROSSO to BLU),
        "pontedera" to (GRANATA to NERO),
        "potenza" to (ROSSO to BLU),
        "ravenna" to (ROSSO to GIALLO),
        "salernitana" to (GRANATA to BIANCO),
        "siracusa" to (AZZURRO to BIANCO),
        "ternana" to (ROSSO to VERDE),
        "torres" to (ROSSO to BLU),
        "trapani" to (GRANATA to BIANCO),
        "treviso" to (CELESTE to BIANCO),
        "triestina" to (GRANATA to BIANCO),
        "vis pesaro" to (ROSSO to BIANCO),
        "carpi" to (ROSSO to BIANCO),
        "forli" to (ROSSO to BIANCO),
        "rimini" to (ROSSO to BIANCO),
        "sorrento" to (ROSSO to NERO),
        "lucchese" to (ROSSO to NERO),
        "messina" to (ROSSO to GIALLO),
        "latina" to (NERO to AZZURRO),
        "gubbio" to (ROSSO to BLU),
        "campobasso" to (ROSSO to BLU),
        "casertana" to (ROSSO to BLU),
        "sambenedettese" to (ROSSO to BLU),
        "altamura" to (ROSSO to BIANCO),
        "casarano" to (ROSSO to GIALLO),
        "monopoli" to (VERDE to BIANCO),
        "grosseto" to (ROSSO to BIANCO),
        "barletta" to (ROSSO to BIANCO),
        "vado" to (ROSSO to BLU),
        "milan futuro" to (ROSSO to NERO),
        "atalanta u23" to (NERO to 0x1E71B8),
        "atalanta under 23" to (NERO to 0x1E71B8),
        "inter milan u23" to (0x0B3C7D to NERO),
        "inter u23" to (0x0B3C7D to NERO),
        "inter under 23" to (0x0B3C7D to NERO),
        "juventus next gen" to (BIANCO to NERO),
        "juventus u23" to (BIANCO to NERO),
        "juventus under 23" to (BIANCO to NERO)
    ).mapKeys { norm(it.key) }

    private val youthRe = Regex("""\b(u23|u21|under|next|gen|futuro|primavera)\b""")

    private fun norm(s: String): String {
        val n = Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD).replace(accentRe, "")
        return n.replace(nonAlnumRe, " ").trim().split(' ')
            .filter { it.isNotEmpty() && it !in stop }
            .joinToString(" ")
    }

    internal fun palette(team: String): List<Int>? {
        val name = norm(team)
        if (name.isEmpty()) return null
        val aliases = listOfNotNull(name, oldAliases[name], norm(LaLigaChannels.displayName(team))).distinct()
        for (key in aliases) sportsDb[key]?.let { return it }
        val canMatchPartially = !youthRe.containsMatchIn(name)
        if (canMatchPartially) findInName(name, sportsDb)?.let { return it }
        val (first, second) = (fallback[name] ?: if (canMatchPartially) findInName(name, fallback) else null)
            ?: return null
        return listOf(first, second).distinct()
    }

    private fun <T> findInName(name: String, entries: Map<String, T>): T? {
        val words = " $name "
        return entries.entries.filter { (key, _) -> " $key " in words }.maxByOrNull { it.key.length }?.value
    }

    private fun luminance(rgb: Int): Float =
        (0.2126f * (rgb shr 16 and 255) + 0.7152f * (rgb shr 8 and 255) + 0.0722f * (rgb and 255)) / 255f

    private fun argb(rgb: Int) = 0xFF000000.toInt() or rgb

    /** Usa il primo colore, oppure un altro colore della squadra se il primo è molto chiaro. */
    private fun backgroundRgb(colors: List<Int>): Int =
        colors.first().let { first ->
            if (luminance(first) <= 0.62f) first
            else colors.drop(1).firstOrNull { luminance(it) <= 0.62f } ?: colors.getOrElse(1) { first }
        }

    fun background(team: String): Int? = palette(team)?.let { argb(backgroundRgb(it)) }

    /** Un colore distinto, se disponibile, per separare due squadre con lo stesso sfondo. */
    fun alternative(team: String): Int? = palette(team)?.let { colors ->
        val background = backgroundRgb(colors)
        colors.firstOrNull { it != background }?.let(::argb)
    }
}
