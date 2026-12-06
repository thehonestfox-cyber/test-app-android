package it.pez8

import java.text.Normalizer
import java.time.Instant
import java.time.ZoneId

/** Una partita di campionato; senza orario [start] è l'inizio della data in calendario. */
data class Fixture(
    val league: String, val round: Int, val home: String, val away: String, val start: Long,
    val kickoffKnown: Boolean = true
) {
    fun endEstimate(): Long = if (kickoffKnown) start + FixtureParsers.FINISH_MS
        else Instant.ofEpochMilli(start).atZone(LaLigaCalendar.zone).toLocalDate()
            .plusDays(1).atStartOfDay(LaLigaCalendar.zone).toInstant().toEpochMilli()
}

/** Una riga della guida Sky alla Serie C: "LIVORNO-GROSSETO" e i canali Sky dove si vede (es. "Sky Sport Arena", "Sky Sport 251"). */
data class SkyMatch(val teams: String, val channels: List<String>)

/**
 * Calendari italiani da eventi.json e LaLiga da OpenFootball (vedi [LiveFixtures]).
 * Qui restano la normalizzazione dei nomi e la scelta della giornata in corso.
 */
object FixtureParsers {
    val ROME: ZoneId = ZoneId.of("Europe/Rome")

    /** Dopo questo tempo dall'inizio una partita si considera finita. */
    const val FINISH_MS = 3 * 3_600_000L

    private val accentRe = Regex("""\p{M}+""")

    fun fold(s: String): String {
        var ascii = true
        for (i in 0 until s.length) {
            if (s[i].code >= 128) {
                ascii = false
                break
            }
        }
        val low = s.lowercase()
        return if (ascii) low else Normalizer.normalize(low, Normalizer.Form.NFD).replace(accentRe, "")
    }

    // ------------------------------------------------------------------ "giornata per giornata"

    /**
     * Da tutte le partite note sceglie quelle della giornata in corso: la prima giornata con almeno una partita
     * non ancora finita (le giornate con una sola partita, tipo i recuperi, non contano come "giornata").
     * Dentro la giornata restano anche le partite gia' finite (card grigie); si aggiungono i recuperi che cadono
     * nei suoi stessi giorni. Se la giornata non e' nota (round = 0) valgono i prossimi 7 giorni.
     */
    fun pickCurrent(all: List<Fixture>, now: Long): List<Fixture> {
        if (all.isEmpty()) return emptyList()
        val byRound = all.filter { it.round > 0 }.groupBy { it.round }
        if (byRound.isEmpty()) {
            return all.filter { it.endEstimate() > now - 12 * 3_600_000L && it.start < now + 7 * 86_400_000L }
                .sortedBy { it.start }
        }
        val candidates = byRound.filter { it.value.size >= 2 }.ifEmpty { byRound }
        val main = candidates.entries
            .filter { e -> e.value.any { it.endEstimate() > now } }
            .minByOrNull { e -> e.value.minOf { it.start } }
        if (main == null) {
            val last = candidates.entries.maxByOrNull { e -> e.value.maxOf { it.start } } ?: return emptyList()
            return if (last.value.maxOf { it.start } > now - 24 * 3_600_000L) last.value.sortedBy { it.start } else emptyList()
        }
        val lo = main.value.minOf { it.start }
        val hi = main.value.maxOf { it.start }
        val extra = all.filter { it.round != main.key && it.start in lo..hi }
        return (main.value + extra).sortedBy { it.start }
    }
}
