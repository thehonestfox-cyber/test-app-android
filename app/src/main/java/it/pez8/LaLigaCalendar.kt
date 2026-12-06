package it.pez8

import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import org.json.JSONObject

/** Calendario OpenFootball: data e orario locale della Spagna peninsulare, se pubblicato. */
internal object LaLigaCalendar {
    const val LEAGUE = "ES"
    const val TITLE = "LaLiga"
    val zone: ZoneId = ZoneId.of("Europe/Madrid")
    private val roundNumber = Regex("""\d+$""")

    fun url(today: LocalDate): String {
        val year = if (today.monthValue >= 7) today.year else today.year - 1
        val season = "$year-${((year + 1) % 100).toString().padStart(2, '0')}"
        return "https://raw.githubusercontent.com/openfootball/football.json/master/$season/es.1.json"
    }

    fun parse(json: JSONObject): List<Fixture> {
        val matches = json.optJSONArray("matches") ?: return emptyList()
        return (0 until matches.length()).mapNotNull { i ->
            val match = matches.optJSONObject(i) ?: return@mapNotNull null
            val home = match.optString("team1").trim()
            val away = match.optString("team2").trim()
            if (home.isEmpty() || away.isEmpty() || home == away) return@mapNotNull null
            val day = runCatching { LocalDate.parse(match.optString("date")) }.getOrNull() ?: return@mapNotNull null
            val time = runCatching { LocalTime.parse(match.optString("time")) }.getOrNull()
            val start = day.atTime(time ?: LocalTime.MIDNIGHT).atZone(zone).toInstant().toEpochMilli()
            val round = roundNumber.find(match.optString("round"))?.value?.toIntOrNull() ?: 0
            Fixture(LEAGUE, round, home, away, start, kickoffKnown = time != null)
        }.distinctBy { Triple(it.round, it.home, it.away) }.sortedBy { it.start }
    }
}
