package it.mio.iptv

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.LruCache
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import coil.load
import coil.transform.CircleCropTransformation
import com.google.android.material.R as MR
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.Normalizer
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/**
 * Post-match center in stile Google ("Formazioni" + "Statistiche") per eventi calcistici conclusi.
 * Fonte primaria: FotMob public data API (Serie A, Serie B, Serie C, coppe europee e campionati esteri).
 * Fallback automatico: ESPN public soccer API.
 */
object MatchCenter {

    private val net = Executors.newCachedThreadPool()
    private val main = Handler(Looper.getMainLooper())
    private val cache = LruCache<String, MatchData>(24)
    private val ROME = ZoneId.of("Europe/Rome")
    private val DATE_FMT = DateTimeFormatter.ofPattern("yyyyMMdd")

    private const val UA =
        "Mozilla/5.0 (Linux; Android 15; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

    data class MatchData(
        val league: String,
        val round: String,
        val statusText: String,
        val homeName: String,
        val awayName: String,
        val homeScore: String,
        val awayScore: String,
        val homeLogoUrl: String,
        val awayLogoUrl: String,
        val homeEvents: List<String>,
        val awayEvents: List<String>,
        val homeTeam: TeamLineup?,
        val awayTeam: TeamLineup?,
        val stats: List<StatRow>
    )

    data class TeamLineup(
        val name: String,
        val logoUrl: String,
        val formation: String,
        val coach: String,
        val starters: List<PlayerNode>,
        val subs: List<PlayerNode>
    )

    data class PlayerNode(
        val id: String,
        val name: String,
        val shortName: String,
        val shirt: String,
        val posGroup: Int, // 0=Portiere, 1=Difensore, 2=Centrocampista, 3=Attaccante
        val x: Float,      // 0..1
        val y: Float,      // 0..1
        val rating: Double?,
        val isMvp: Boolean,
        val isCaptain: Boolean,
        val goals: Int,
        val ownGoals: Int,
        val assists: Int,
        val yellowCards: Int,
        val redCards: Int,
        val subOutMin: String?,
        val subInMin: String?
    ) {
        val photoUrl: String
            get() = if (id.isNotEmpty()) {
                "https://images.fotmob.com/image_resources/playerimages/$id.png"
            } else ""
    }

    data class StatRow(
        val label: String,
        val homeVal: String,
        val awayVal: String,
        val highlight: Int // -1 = home, 1 = away, 0 = equal/none
    )

    fun isSoccerCandidate(ch: Channel): Boolean {
        val cat = ch.category.lowercase()
        val nonSoccer = listOf("f1", "formula", "motogp", "moto2", "moto3", "tennis", "basket", "nba", "rugby", "volley", "ciclismo", "golf", "boxe", "ufc")
        if (nonSoccer.any { cat.contains(it) }) return false
        return SportsDb.teams(ch.name) != null
    }

    fun loadAsync(ch: Channel, onResult: (MatchData?) -> Unit) {
        val teams = SportsDb.teams(ch.name)
        if (teams == null) {
            onResult(null)
            return
        }
        val key = "${teams.first}|${teams.second}|${ch.start}"
        cache.get(key)?.let {
            onResult(it)
            return
        }
        net.execute {
            val data = try {
                fetchFromFotMob(teams.first, teams.second, ch.start)
                    ?: fetchFromEspn(teams.first, teams.second, ch.start)
            } catch (_: Throwable) {
                null
            }
            if (data != null) cache.put(key, data)
            main.post { onResult(data) }
        }
    }

    // ------------------------------------------------------------------ HTTP & Matching

    private fun httpGet(url: String): String? {
        return try {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 9000
                readTimeout = 9000
                setRequestProperty("User-Agent", UA)
                setRequestProperty("Accept", "application/json, text/plain, */*")
            }
            try {
                if (conn.responseCode in 200..299) {
                    conn.inputStream.bufferedReader().use { it.readText() }
                } else null
            } finally {
                conn.disconnect()
            }
        } catch (_: Throwable) {
            null
        }
    }

    private val accentRe = Regex("""\p{M}+""")
    private val nonAlnumRe = Regex("""[^a-z0-9\s]+""")
    private val stopWords = setOf("fc", "ac", "as", "ss", "ssc", "us", "afc", "cf", "sc", "bc", "ud", "cfc", "calcio", "football", "club", "1907", "1908", "1913")

    private fun norm(s: String): String {
        val n = Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD).replace(accentRe, "")
        val clean = nonAlnumRe.replace(n, " ").trim()
        return clean.split(Regex("\\s+")).filter { it.isNotEmpty() && it !in stopWords }.joinToString(" ")
    }

    private fun expandAlias(s: String): String = when (norm(s)) {
        "inter" -> "inter milan"
        "juve" -> "juventus"
        "milan" -> "ac milan"
        "roma" -> "as roma"
        "lazio" -> "ss lazio"
        "napoli" -> "napoli"
        "verona" -> "hellas verona"
        "psg" -> "paris saint germain"
        "man utd", "man united" -> "manchester united"
        "man city" -> "manchester city"
        "spurs" -> "tottenham"
        "barca" -> "barcelona"
        "real" -> "real madrid"
        "atletico" -> "atletico madrid"
        "bayern" -> "bayern munchen"
        else -> norm(s)
    }

    private fun teamMatchScore(query: String, candidate: String): Int {
        val q = expandAlias(query)
        val c = expandAlias(candidate)
        if (q.isEmpty() || c.isEmpty()) return 0
        if (q == c) return 100
        if (c.contains(q) || q.contains(c)) return 80
        val qt = q.split(" ").toSet()
        val ct = c.split(" ").toSet()
        val overlap = qt.intersect(ct).size
        return if (overlap > 0) overlap * 40 else 0
    }

    // ------------------------------------------------------------------ FotMob

    private fun fetchFromFotMob(homeQuery: String, awayQuery: String, startMs: Long): MatchData? {
        val dates = if (startMs > 0L) {
            val base = Instant.ofEpochMilli(startMs).atZone(ROME).toLocalDate()
            listOf(base.format(DATE_FMT), base.minusDays(1).format(DATE_FMT), base.plusDays(1).format(DATE_FMT))
        } else {
            val today = Instant.now().atZone(ROME).toLocalDate()
            listOf(today.format(DATE_FMT), today.minusDays(1).format(DATE_FMT))
        }

        var matchId: String? = null
        for (d in dates) {
            val raw = httpGet("https://www.fotmob.com/api/data/matches?date=$d&timezone=Europe/Rome&ccode3=ITA") ?: continue
            val root = JSONObject(raw)
            val leagues = root.optJSONArray("leagues") ?: continue
            var bestScore = 0
            for (i in 0 until leagues.length()) {
                val lg = leagues.optJSONObject(i) ?: continue
                val matches = lg.optJSONArray("matches") ?: continue
                for (j in 0 until matches.length()) {
                    val m = matches.optJSONObject(j) ?: continue
                    val hName = m.optJSONObject("home")?.optString("name").orEmpty()
                    val hShort = m.optJSONObject("home")?.optString("shortName").orEmpty()
                    val aName = m.optJSONObject("away")?.optString("name").orEmpty()
                    val aShort = m.optJSONObject("away")?.optString("shortName").orEmpty()
                    val hs = maxOf(teamMatchScore(homeQuery, hName), teamMatchScore(homeQuery, hShort))
                    val as_ = maxOf(teamMatchScore(awayQuery, aName), teamMatchScore(awayQuery, aShort))
                    if (hs >= 40 && as_ >= 40 && hs + as_ > bestScore) {
                        bestScore = hs + as_
                        matchId = m.optString("id").takeIf { it.isNotEmpty() }
                    }
                }
            }
            if (matchId != null) break
        }

        if (matchId == null) {
            matchId = searchFotMobMatchViaTeam(homeQuery, awayQuery)
        }
        val id = matchId ?: return null
        val detailsRaw = httpGet("https://www.fotmob.com/api/data/matchDetails?matchId=$id") ?: return null
        return parseFotMobDetails(JSONObject(detailsRaw))
    }

    private fun searchFotMobMatchViaTeam(homeQuery: String, awayQuery: String): String? {
        val encoded = URLEncoder.encode(homeQuery, "UTF-8")
        val sugRaw = httpGet("https://www.fotmob.com/api/data/search/suggest?term=$encoded") ?: return null
        val arr = JSONArray(sugRaw)
        var teamId: String? = null
        for (i in 0 until arr.length()) {
            val group = arr.optJSONObject(i) ?: continue
            val suggestions = group.optJSONArray("suggestions") ?: continue
            for (j in 0 until suggestions.length()) {
                val s = suggestions.optJSONObject(j) ?: continue
                if (s.optString("type") == "team") {
                    teamId = s.optString("id").takeIf { it.isNotEmpty() }
                    break
                }
            }
            if (teamId != null) break
        }
        val tid = teamId ?: return null
        val teamRaw = httpGet("https://www.fotmob.com/api/data/teams?id=$tid&tab=overview&type=team&timeZone=UTC") ?: return null
        val fixtures = JSONObject(teamRaw).optJSONObject("fixtures")?.optJSONObject("allFixtures")?.optJSONArray("fixtures")
            ?: return null
        for (i in fixtures.length() - 1 downTo 0) {
            val f = fixtures.optJSONObject(i) ?: continue
            val opp = f.optJSONObject("opponent")?.optString("name").orEmpty()
            if (teamMatchScore(awayQuery, opp) >= 40) {
                return f.optString("id").takeIf { it.isNotEmpty() }
            }
        }
        return null
    }

    private fun parseFotMobDetails(root: JSONObject): MatchData? {
        val general = root.optJSONObject("general") ?: return null
        val header = root.optJSONObject("header") ?: return null
        val teams = header.optJSONArray("teams") ?: return null
        if (teams.length() < 2) return null

        val hObj = teams.getJSONObject(0)
        val aObj = teams.getJSONObject(1)
        val homeId = hObj.optString("id")
        val awayId = aObj.optString("id")
        val homeName = hObj.optString("name")
        val awayName = aObj.optString("name")
        val homeScore = hObj.opt("score")?.toString() ?: "-"
        val awayScore = aObj.opt("score")?.toString() ?: "-"
        val homeLogo = hObj.optString("imageUrl").ifEmpty {
            if (homeId.isNotEmpty()) "https://images.fotmob.com/image_resources/logo/teamlogo/${homeId}_small.png" else ""
        }
        val awayLogo = aObj.optString("imageUrl").ifEmpty {
            if (awayId.isNotEmpty()) "https://images.fotmob.com/image_resources/logo/teamlogo/${awayId}_small.png" else ""
        }

        val league = general.optString("leagueName")
        val roundRaw = general.optString("leagueRoundName")
        val round = if (roundRaw.isNotEmpty() && roundRaw.all { it.isDigit() }) "Giornata $roundRaw" else roundRaw
        val statusObj = header.optJSONObject("status")
        val statusText = when {
            statusObj?.optBoolean("finished") == true -> "Terminata"
            statusObj?.optBoolean("started") == true -> statusObj.optJSONObject("liveTime")?.optString("short") ?: "In corso"
            else -> "Conclusa"
        }

        val eventsObj = header.optJSONObject("events")
        val homeEvents = parseHeaderEvents(eventsObj?.optJSONObject("homeTeamGoals"), eventsObj?.optJSONObject("homeTeamRedCards"))
        val awayEvents = parseHeaderEvents(eventsObj?.optJSONObject("awayTeamGoals"), eventsObj?.optJSONObject("awayTeamRedCards"))

        val content = root.optJSONObject("content")
        val lineupObj = content?.optJSONObject("lineup")
        val homeTeam = lineupObj?.optJSONObject("homeTeam")?.let { parseFotMobLineup(it, homeLogo) }
        val awayTeam = lineupObj?.optJSONObject("awayTeam")?.let { parseFotMobLineup(it, awayLogo) }
        val stats = parseFotMobStats(content?.optJSONObject("stats"))

        return MatchData(
            league = league,
            round = round,
            statusText = statusText,
            homeName = homeName,
            awayName = awayName,
            homeScore = homeScore,
            awayScore = awayScore,
            homeLogoUrl = homeLogo,
            awayLogoUrl = awayLogo,
            homeEvents = homeEvents,
            awayEvents = awayEvents,
            homeTeam = homeTeam,
            awayTeam = awayTeam,
            stats = stats
        )
    }

    private fun parseHeaderEvents(goalsMap: JSONObject?, redsMap: JSONObject?): List<String> {
        val list = ArrayList<Pair<Int, String>>()
        goalsMap?.keys()?.forEach { playerKey ->
            val arr = goalsMap.optJSONArray(playerKey) ?: return@forEach
            val times = ArrayList<String>()
            var lastName = playerKey
            for (i in 0 until arr.length()) {
                val g = arr.optJSONObject(i) ?: continue
                if (g.optBoolean("isPenaltyShootoutEvent")) continue
                lastName = g.optString("lastName").ifEmpty { g.optString("nameStr").ifEmpty { playerKey } }
                val t = g.optString("timeStr").ifEmpty { g.optInt("time").toString() }
                val suffix = when {
                    g.optBoolean("ownGoal") -> " (aut.)"
                    g.optString("goalDescriptionKey") == "penalty" -> " (rig.)"
                    else -> ""
                }
                times.add("${t}'$suffix")
            }
            if (times.isNotEmpty()) {
                val firstTime = arr.optJSONObject(0)?.optInt("time", 99) ?: 99
                list.add(firstTime to "⚽ $lastName ${times.joinToString(", ")}")
            }
        }
        redsMap?.keys()?.forEach { playerKey ->
            val arr = redsMap.optJSONArray(playerKey) ?: return@forEach
            for (i in 0 until arr.length()) {
                val r = arr.optJSONObject(i) ?: continue
                val lastName = r.optString("lastName").ifEmpty { r.optString("nameStr").ifEmpty { playerKey } }
                val t = r.optString("timeStr").ifEmpty { r.optInt("time").toString() }
                list.add(r.optInt("time", 99) to "🟥 $lastName ${t}'")
            }
        }
        return list.sortedBy { it.first }.map { it.second }
    }

    private fun parseFotMobLineup(obj: JSONObject, logoUrl: String): TeamLineup {
        val coachName = obj.optJSONObject("coach")?.optString("name").orEmpty()
        val startersArr = obj.optJSONArray("starters") ?: JSONArray()
        val subsArr = obj.optJSONArray("subs") ?: JSONArray()
        val starters = ArrayList<PlayerNode>(startersArr.length())
        for (i in 0 until startersArr.length()) {
            startersArr.optJSONObject(i)?.let { parseFotMobPlayer(it) }?.let { starters.add(it) }
        }
        val subs = ArrayList<PlayerNode>(subsArr.length())
        for (i in 0 until subsArr.length()) {
            subsArr.optJSONObject(i)?.let { parseFotMobPlayer(it) }?.let { subs.add(it) }
        }
        return TeamLineup(
            name = obj.optString("name"),
            logoUrl = logoUrl,
            formation = obj.optString("formation"),
            coach = coachName,
            starters = starters,
            subs = subs
        )
    }

    private fun parseFotMobPlayer(p: JSONObject): PlayerNode {
        val fullName = p.optString("name")
        val lastName = p.optString("lastName").ifEmpty {
            fullName.substringAfterLast(' ').ifEmpty { fullName }
        }
        val vLayout = p.optJSONObject("verticalLayout")
        val x = vLayout?.optDouble("x", 0.5)?.toFloat() ?: 0.5f
        val y = vLayout?.optDouble("y", 0.5)?.toFloat() ?: 0.5f

        val perf = p.optJSONObject("performance")
        val rating = if (perf != null && perf.has("rating") && !perf.isNull("rating")) {
            perf.optDouble("rating").takeIf { !it.isNaN() && it > 0.0 }
        } else null
        val isMvp = perf?.optBoolean("playerOfTheMatch") == true

        var goals = 0
        var ownGoals = 0
        var assists = 0
        var yellows = 0
        var reds = 0
        val evArr = perf?.optJSONArray("events")
        if (evArr != null) {
            for (i in 0 until evArr.length()) {
                when (evArr.optJSONObject(i)?.optString("type")) {
                    "goal" -> goals++
                    "ownGoal" -> ownGoals++
                    "assist" -> assists++
                    "yellowCard" -> yellows++
                    "redCard", "yellowRedCard" -> reds++
                }
            }
        }

        var subOutMin: String? = null
        var subInMin: String? = null
        val subArr = perf?.optJSONArray("substitutionEvents")
        if (subArr != null) {
            for (i in 0 until subArr.length()) {
                val s = subArr.optJSONObject(i) ?: continue
                val t = s.optInt("time", 0)
                val tStr = if (t > 0) "${t}'" else null
                when (s.optString("type")) {
                    "subOut" -> subOutMin = tStr
                    "subIn" -> subInMin = tStr
                }
            }
        }

        return PlayerNode(
            id = p.optString("id"),
            name = fullName,
            shortName = lastName,
            shirt = p.optString("shirtNumber"),
            posGroup = p.optInt("usualPlayingPositionId", 2),
            x = x,
            y = y,
            rating = rating,
            isMvp = isMvp,
            isCaptain = p.optBoolean("isCaptain"),
            goals = goals,
            ownGoals = ownGoals,
            assists = assists,
            yellowCards = yellows,
            redCards = reds,
            subOutMin = subOutMin,
            subInMin = subInMin
        )
    }

    private fun parseFotMobStats(statsObj: JSONObject?): List<StatRow> {
        val allGroups = statsObj?.optJSONObject("Periods")?.optJSONObject("All")?.optJSONArray("stats")
            ?: return emptyList()
        val byKey = HashMap<String, JSONObject>()
        for (i in 0 until allGroups.length()) {
            val grp = allGroups.optJSONObject(i) ?: continue
            val items = grp.optJSONArray("stats") ?: continue
            for (j in 0 until items.length()) {
                val item = items.optJSONObject(j) ?: continue
                val key = item.optString("key")
                if (key.isNotEmpty() && !byKey.containsKey(key)) {
                    byKey[key] = item
                }
            }
        }

        val orderedKeys = listOf(
            "total_shots" to "Tiri totali",
            "ShotsOnTarget" to "Tiri in porta",
            "BallPossesion" to "Possesso palla",
            "passes" to "Passaggi",
            "accurate_passes" to "Precisione nei passaggi",
            "fouls" to "Falli",
            "yellow_cards" to "Cartellini gialli",
            "red_cards" to "Cartellini rossi",
            "Offsides" to "Fuorigioco",
            "corners" to "Calci d'angolo",
            "expected_goals" to "Expected goals (xG)"
        )

        val rows = ArrayList<StatRow>()
        for ((key, label) in orderedKeys) {
            val item = byKey[key] ?: continue
            val vals = item.optJSONArray("stats") ?: continue
            if (vals.length() < 2) continue

            var hStr = vals.opt(0)?.toString()?.takeIf { it != "null" } ?: continue
            var aStr = vals.opt(1)?.toString()?.takeIf { it != "null" } ?: continue

            if (key == "BallPossesion") {
                if (!hStr.endsWith("%")) hStr = "$hStr%"
                if (!aStr.endsWith("%")) aStr = "$aStr%"
            } else if (key == "accurate_passes") {
                val raw = item.optJSONArray("rawStats")
                if (raw != null && raw.length() >= 2) {
                    val hRaw = raw.optJSONObject(0)
                    val aRaw = raw.optJSONObject(1)
                    val hTot = hRaw?.optInt("total", 0) ?: 0
                    val aTot = aRaw?.optInt("total", 0) ?: 0
                    if (hTot > 0 && aTot > 0) {
                        val hPct = ((hRaw?.optInt("value", 0) ?: 0) * 100.0 / hTot).roundToInt()
                        val aPct = ((aRaw?.optInt("value", 0) ?: 0) * 100.0 / aTot).roundToInt()
                        hStr = "$hPct%"
                        aStr = "$aPct%"
                    }
                }
            }

            val hl = when (item.optString("highlighted")) {
                "home" -> -1
                "away" -> 1
                else -> 0
            }
            rows.add(StatRow(label, hStr, aStr, hl))
        }
        return rows
    }

    // ------------------------------------------------------------------ ESPN Fallback

    private val espnLeagues = listOf(
        "ita.1", "ita.2", "ita.coppa_italia",
        "uefa.champions", "uefa.europa", "uefa.europa.conf",
        "eng.1", "esp.1", "ger.1", "fra.1"
    )

    private fun fetchFromEspn(homeQuery: String, awayQuery: String, startMs: Long): MatchData? {
        val dateStr = if (startMs > 0L) {
            Instant.ofEpochMilli(startMs).atZone(ROME).toLocalDate().format(DATE_FMT)
        } else {
            Instant.now().atZone(ROME).toLocalDate().format(DATE_FMT)
        }
        for (lg in espnLeagues) {
            val raw = httpGet("https://site.api.espn.com/apis/site/v2/sports/soccer/$lg/scoreboard?dates=$dateStr") ?: continue
            val events = JSONObject(raw).optJSONArray("events") ?: continue
            for (i in 0 until events.length()) {
                val ev = events.optJSONObject(i) ?: continue
                val comps = ev.optJSONArray("competitions")?.optJSONObject(0)?.optJSONArray("competitors") ?: continue
                if (comps.length() < 2) continue
                val c0 = comps.getJSONObject(0).optJSONObject("team")?.optString("displayName").orEmpty()
                val c1 = comps.getJSONObject(1).optJSONObject("team")?.optString("displayName").orEmpty()
                val matchDirect = teamMatchScore(homeQuery, c0) >= 40 && teamMatchScore(awayQuery, c1) >= 40
                val matchSwap = teamMatchScore(homeQuery, c1) >= 40 && teamMatchScore(awayQuery, c0) >= 40
                if (matchDirect || matchSwap) {
                    val eventId = ev.optString("id")
                    val sumRaw = httpGet("https://site.api.espn.com/apis/site/v2/sports/soccer/$lg/summary?event=$eventId")
                        ?: return null
                    return parseEspnSummary(JSONObject(sumRaw))
                }
            }
        }
        return null
    }

    private fun parseEspnSummary(root: JSONObject): MatchData? {
        val header = root.optJSONObject("header") ?: return null
        val comp = header.optJSONArray("competitions")?.optJSONObject(0) ?: return null
        val comps = comp.optJSONArray("competitors") ?: return null
        if (comps.length() < 2) return null
        val hComp = if (comps.getJSONObject(0).optString("homeAway") == "home") comps.getJSONObject(0) else comps.getJSONObject(1)
        val aComp = if (hComp === comps.getJSONObject(0)) comps.getJSONObject(1) else comps.getJSONObject(0)

        val hTeam = hComp.optJSONObject("team")
        val aTeam = aComp.optJSONObject("team")
        val league = header.optJSONObject("league")?.optString("name").orEmpty()

        val statsList = ArrayList<StatRow>()
        val boxTeams = root.optJSONObject("boxscore")?.optJSONArray("teams")
        if (boxTeams != null && boxTeams.length() >= 2) {
            val t0 = boxTeams.getJSONObject(0).optJSONArray("statistics")
            val t1 = boxTeams.getJSONObject(1).optJSONArray("statistics")
            val map = listOf(
                "totalShots" to "Tiri totali",
                "shotsOnTarget" to "Tiri in porta",
                "possessionPct" to "Possesso palla",
                "foulsCommitted" to "Falli",
                "yellowCards" to "Cartellini gialli",
                "redCards" to "Cartellini rossi",
                "offsides" to "Fuorigioco",
                "wonCorners" to "Calci d'angolo"
            )
            for ((k, lbl) in map) {
                val v0 = findEspnStat(t0, k)
                val v1 = findEspnStat(t1, k)
                if (v0 != null && v1 != null) {
                    val s0 = if (k == "possessionPct" && !v0.endsWith("%")) "$v0%" else v0
                    val s1 = if (k == "possessionPct" && !v1.endsWith("%")) "$v1%" else v1
                    statsList.add(StatRow(lbl, s0, s1, 0))
                }
            }
        }

        return MatchData(
            league = league,
            round = "",
            statusText = "Terminata",
            homeName = hTeam?.optString("displayName").orEmpty(),
            awayName = aTeam?.optString("displayName").orEmpty(),
            homeScore = hComp.optString("score", "-"),
            awayScore = aComp.optString("score", "-"),
            homeLogoUrl = hTeam?.optJSONArray("logos")?.optJSONObject(0)?.optString("href").orEmpty(),
            awayLogoUrl = aTeam?.optJSONArray("logos")?.optJSONObject(0)?.optString("href").orEmpty(),
            homeEvents = emptyList(),
            awayEvents = emptyList(),
            homeTeam = null,
            awayTeam = null,
            stats = statsList
        )
    }

    private fun findEspnStat(arr: JSONArray?, name: String): String? {
        if (arr == null) return null
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optString("name") == name) return o.optString("displayValue").takeIf { it.isNotEmpty() }
        }
        return null
    }

    // ------------------------------------------------------------------ Google-Style UI

    fun render(ctx: Context, container: LinearLayout, data: MatchData) {
        container.removeAllViews()
        val dp = { v: Int -> TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), ctx.resources.displayMetrics).toInt() }
        val cSurf = MaterialColors.getColor(ctx, MR.attr.colorSurfaceContainer, Color.DKGRAY)
        val cSurfHigh = MaterialColors.getColor(ctx, MR.attr.colorSurfaceContainerHigh, Color.GRAY)
        val cOnSurf = MaterialColors.getColor(ctx, MR.attr.colorOnSurface, Color.WHITE)
        val cOnVar = MaterialColors.getColor(ctx, MR.attr.colorOnSurfaceVariant, Color.LTGRAY)
        val cPrimary = MaterialColors.getColor(ctx, androidx.appcompat.R.attr.colorPrimary, Color.CYAN)
        val cOnPrimary = MaterialColors.getColor(ctx, MR.attr.colorOnPrimary, Color.BLACK)
        val cOutline = MaterialColors.getColor(ctx, MR.attr.colorOutlineVariant, Color.GRAY)

        // 1. Scorecard header
        val scoreCard = MaterialCardView(ctx).apply {
            radius = dp(20).toFloat()
            cardElevation = 0f
            strokeWidth = dp(1)
            strokeColor = cOutline
            setCardBackgroundColor(cSurf)
        }
        val scoreInner = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        val topMeta = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(makeTv(ctx, listOfNotNull(data.league.takeIf { it.isNotEmpty() }, data.round.takeIf { it.isNotEmpty() }).joinToString(" · "), 12f, cOnVar, true),
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(makeTv(ctx, data.statusText, 12f, cPrimary, true))
        }
        scoreInner.addView(topMeta)

        val scoreRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(12), 0, dp(4))
        }
        scoreRow.addView(buildTeamBadgeCol(ctx, data.homeName, data.homeLogoUrl, cOnSurf, dp), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        scoreRow.addView(makeTv(ctx, "${data.homeScore}  -  ${data.awayScore}", 26f, cOnSurf, true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(8), 0, dp(8), 0)
        })
        scoreRow.addView(buildTeamBadgeCol(ctx, data.awayName, data.awayLogoUrl, cOnSurf, dp), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        scoreInner.addView(scoreRow)

        if (data.homeEvents.isNotEmpty() || data.awayEvents.isNotEmpty()) {
            val evRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(8), 0, 0)
            }
            evRow.addView(makeTv(ctx, data.homeEvents.joinToString("\n"), 12f, cOnVar, false).apply {
                gravity = Gravity.START
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            evRow.addView(makeTv(ctx, data.awayEvents.joinToString("\n"), 12f, cOnVar, false).apply {
                gravity = Gravity.END
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            scoreInner.addView(evRow)
        }
        scoreCard.addView(scoreInner)
        container.addView(scoreCard, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(12)
        })

        // 2. Tabs: Formazioni | Statistiche
        val hasLineups = data.homeTeam != null && data.awayTeam != null &&
            (data.homeTeam.starters.isNotEmpty() || data.awayTeam.starters.isNotEmpty())
        val hasStats = data.stats.isNotEmpty()
        if (!hasLineups && !hasStats) return

        val tabHost = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(4), dp(4), dp(4), dp(4))
            background = GradientDrawable().apply {
                cornerRadius = dp(24).toFloat()
                setColor(cSurf)
            }
        }
        val contentHost = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
        }

        var activeTab = if (hasLineups) 0 else 1
        val tabLineup = makeTabBtn(ctx, "Formazioni", dp)
        val tabStats = makeTabBtn(ctx, "Statistiche", dp)

        fun syncTabs() {
            val selBg = GradientDrawable().apply {
                cornerRadius = dp(20).toFloat()
                setColor(cPrimary)
            }
            if (activeTab == 0) {
                tabLineup.background = selBg
                tabLineup.setTextColor(cOnPrimary)
                tabStats.background = null
                tabStats.setTextColor(cOnVar)
            } else {
                tabStats.background = selBg
                tabStats.setTextColor(cOnPrimary)
                tabLineup.background = null
                tabLineup.setTextColor(cOnVar)
            }
            contentHost.removeAllViews()
            if (activeTab == 0 && hasLineups) {
                renderLineupsTab(ctx, contentHost, data, dp, cSurf, cSurfHigh, cOnSurf, cOnVar, cOutline)
            } else if (hasStats) {
                renderStatsTab(ctx, contentHost, data, dp, cSurf, cSurfHigh, cOnSurf, cOnVar, cOutline)
            }
        }

        if (hasLineups) {
            tabHost.addView(tabLineup, LinearLayout.LayoutParams(0, dp(40), 1f))
            tabLineup.setOnClickListener { if (activeTab != 0) { activeTab = 0; syncTabs() } }
        }
        if (hasStats) {
            tabHost.addView(tabStats, LinearLayout.LayoutParams(0, dp(40), 1f))
            tabStats.setOnClickListener { if (activeTab != 1) { activeTab = 1; syncTabs() } }
        }

        container.addView(tabHost, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(12)
        })
        container.addView(contentHost, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        syncTabs()
    }

    private fun buildTeamBadgeCol(ctx: Context, name: String, logoUrl: String, textColor: Int, dp: (Int) -> Int): LinearLayout {
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            val iv = ImageView(ctx).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                if (logoUrl.isNotEmpty()) load(logoUrl) { allowRgb565(false); crossfade(true) }
            }
            addView(iv, LinearLayout.LayoutParams(dp(44), dp(44)).apply { bottomMargin = dp(6) })
            addView(makeTv(ctx, name, 13f, textColor, true).apply {
                gravity = Gravity.CENTER
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            })
        }
    }

    private fun makeTabBtn(ctx: Context, title: String, dp: (Int) -> Int): TextView {
        return TextView(ctx).apply {
            text = title
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
            setPadding(dp(12), dp(6), dp(12), dp(6))
        }
    }

    // ------------------------------------------------------------------ Formazioni Tab

    private fun renderLineupsTab(
        ctx: Context,
        host: LinearLayout,
        data: MatchData,
        dp: (Int) -> Int,
        cSurf: Int,
        cSurfHigh: Int,
        cOnSurf: Int,
        cOnVar: Int,
        cOutline: Int
    ) {
        val home = data.homeTeam ?: return
        val away = data.awayTeam ?: return

        // Pitch container card
        val pitchCard = MaterialCardView(ctx).apply {
            radius = dp(18).toFloat()
            cardElevation = 0f
            strokeWidth = 0
            setCardBackgroundColor(Color.parseColor("#2E6B40"))
        }
        val pitchCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
        }

        // Home bar
        pitchCol.addView(buildPitchTeamBar(ctx, home.name, home.logoUrl, home.formation, dp))

        // 2D Pitch with starters
        val pitchHeight = dp(620)
        val pitchFrame = FrameLayout(ctx)
        pitchFrame.addView(PitchLinesView(ctx), FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, pitchHeight))

        val playersOverlay = object : FrameLayout(ctx) {
            override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
                super.onLayout(changed, left, top, right, bottom)
                val w = right - left
                val h = bottom - top
                if (w <= 0 || h <= 0) return
                for (i in 0 until childCount) {
                    val child = getChildAt(i)
                    val tag = child.tag as? Pair<*, *> ?: continue
                    val nx = (tag.first as? Float) ?: 0.5f
                    val ny = (tag.second as? Float) ?: 0.5f
                    val cw = child.measuredWidth
                    val ch = child.measuredHeight
                    val cx = (nx * w).toInt().coerceIn(cw / 2 + dp(4), w - cw / 2 - dp(4))
                    val cy = (ny * h).toInt().coerceIn(ch / 2 + dp(4), h - ch / 2 - dp(4))
                    child.layout(cx - cw / 2, cy - ch / 2, cx + cw / 2, cy + ch / 2)
                }
            }
        }

        // Home starters in top half (y mapped to 0.06..0.44)
        home.starters.forEach { p ->
            val nx = p.x.coerceIn(0.08f, 0.92f)
            val ny = 0.06f + (p.y.coerceIn(0.05f, 0.95f) * 0.39f)
            val node = buildPlayerPitchNode(ctx, p, Color.parseColor("#1D3557"), dp)
            node.tag = nx to ny
            playersOverlay.addView(node, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }

        // Away starters mirrored in bottom half (y mapped to 0.94..0.56)
        away.starters.forEach { p ->
            val nx = (1f - p.x).coerceIn(0.08f, 0.92f)
            val ny = 0.94f - (p.y.coerceIn(0.05f, 0.95f) * 0.39f)
            val node = buildPlayerPitchNode(ctx, p, Color.parseColor("#3B2F4A"), dp)
            node.tag = nx to ny
            playersOverlay.addView(node, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }

        pitchFrame.addView(playersOverlay, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, pitchHeight))
        pitchCol.addView(pitchFrame, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, pitchHeight))

        // Away bar
        pitchCol.addView(buildPitchTeamBar(ctx, away.name, away.logoUrl, away.formation, dp))
        pitchCard.addView(pitchCol)
        host.addView(pitchCard, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(12)
        })

        // Panchina
        if (home.subs.isNotEmpty() || away.subs.isNotEmpty()) {
            val benchCard = makeSectionCard(ctx, "Panchina", dp, cSurf, cOnSurf, cOutline)
            val cols = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            cols.addView(buildBenchColumn(ctx, home.subs, dp, cOnSurf, cOnVar), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8) })
            cols.addView(buildBenchColumn(ctx, away.subs, dp, cOnSurf, cOnVar), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(8) })
            (benchCard.getChildAt(0) as LinearLayout).addView(cols)
            host.addView(benchCard, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(12)
            })
        }

        // Allenatori
        if (home.coach.isNotEmpty() || away.coach.isNotEmpty()) {
            val coachCard = makeSectionCard(ctx, "Allenatori", dp, cSurf, cOnSurf, cOutline)
            val cols = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            cols.addView(makeTv(ctx, home.coach.ifEmpty { "-" }, 14f, cOnSurf, false), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            cols.addView(makeTv(ctx, away.coach.ifEmpty { "-" }, 14f, cOnSurf, false).apply { gravity = Gravity.END }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            (coachCard.getChildAt(0) as LinearLayout).addView(cols)
            host.addView(coachCard, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(12)
            })
        }

        // Legenda
        val legendCard = makeSectionCard(ctx, "Legenda", dp, cSurfHigh, cOnSurf, cOutline)
        (legendCard.getChildAt(0) as LinearLayout).addView(
            makeTv(ctx, "⚽ Gol   🅰️ Assist   🟨 Ammonito   🟥 Espulso   ▲ Entrato   ▼ Uscito   ★ Migliore in campo", 12f, cOnVar, false)
        )
        host.addView(legendCard, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    private fun buildPitchTeamBar(ctx: Context, name: String, logoUrl: String, formation: String, dp: (Int) -> Int): LinearLayout {
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#245733"))
            setPadding(dp(12), dp(8), dp(12), dp(8))
            val iv = ImageView(ctx).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                if (logoUrl.isNotEmpty()) load(logoUrl) { allowRgb565(false) }
            }
            addView(iv, LinearLayout.LayoutParams(dp(22), dp(22)).apply { marginEnd = dp(8) })
            addView(makeTv(ctx, name, 13f, Color.WHITE, true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            if (formation.isNotEmpty()) {
                addView(makeTv(ctx, formation, 13f, Color.parseColor("#D8F3DC"), true))
            }
        }
    }

    private fun buildPlayerPitchNode(ctx: Context, p: PlayerNode, fallbackBg: Int, dp: (Int) -> Int): LinearLayout {
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL

            val avatarBox = FrameLayout(ctx)
            val circle = FrameLayout(ctx).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(fallbackBg)
                    setStroke(dp(1), Color.parseColor("#CCFFFFFF"))
                }
                addView(makeTv(ctx, p.shirt, 12f, Color.WHITE, true).apply { gravity = Gravity.CENTER },
                    FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                if (p.photoUrl.isNotEmpty()) {
                    val photo = ImageView(ctx).apply {
                        scaleType = ImageView.ScaleType.CENTER_CROP
                        load(p.photoUrl) {
                            allowRgb565(false)
                            transformations(CircleCropTransformation())
                        }
                    }
                    addView(photo, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                }
            }
            avatarBox.addView(circle, FrameLayout.LayoutParams(dp(38), dp(38), Gravity.CENTER))

            // Rating badge top-right
            p.rating?.let { r ->
                val rColor = when {
                    p.isMvp -> Color.parseColor("#1976D2")
                    r >= 7.0 -> Color.parseColor("#2E7D32")
                    r >= 6.0 -> Color.parseColor("#ED6C02")
                    else -> Color.parseColor("#C62828")
                }
                val rText = if (p.isMvp) "★ ${String.format(java.util.Locale.US, "%.1f", r)}" else String.format(java.util.Locale.US, "%.1f", r)
                val badge = TextView(ctx).apply {
                    text = rText
                    textSize = 9.5f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(Color.WHITE)
                    setPadding(dp(4), dp(1), dp(4), dp(1))
                    background = GradientDrawable().apply {
                        cornerRadius = dp(8).toFloat()
                        setColor(rColor)
                    }
                }
                avatarBox.addView(badge, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END))
            }

            // Event mini-row bottom
            val evTokens = buildString {
                if (p.goals > 0) append("⚽".repeat(p.goals))
                if (p.assists > 0) append("🅰️")
                if (p.yellowCards > 0) append("🟨")
                if (p.redCards > 0) append("🟥")
                if (p.subOutMin != null) append("▼")
            }
            if (evTokens.isNotEmpty()) {
                val evTv = TextView(ctx).apply {
                    text = evTokens
                    textSize = 9f
                    setPadding(dp(3), 0, dp(3), 0)
                    background = GradientDrawable().apply {
                        cornerRadius = dp(6).toFloat()
                        setColor(Color.parseColor("#CC000000"))
                    }
                }
                avatarBox.addView(evTv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.START))
            }

            addView(avatarBox, LinearLayout.LayoutParams(dp(56), dp(42)))
            val label = if (p.shirt.isNotEmpty()) "${p.shirt} ${p.shortName}" else p.shortName
            addView(makeTv(ctx, label, 10.5f, Color.WHITE, true).apply {
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setShadowLayer(2f, 0f, 1f, Color.BLACK)
            })
        }
    }

    private fun buildBenchColumn(ctx: Context, subs: List<PlayerNode>, dp: (Int) -> Int, cOnSurf: Int, cOnVar: Int): LinearLayout {
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            subs.forEach { p ->
                val row = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, dp(5), 0, dp(5))
                }
                val num = makeTv(ctx, p.shirt.ifEmpty { "-" }, 12f, cOnVar, true).apply {
                    minWidth = dp(24)
                }
                val col = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(makeTv(ctx, p.shortName, 13f, cOnSurf, true).apply {
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    })
                    val role = when (p.posGroup) {
                        0 -> "Portiere"
                        1 -> "Difensore"
                        2 -> "Centrocampista"
                        else -> "Attaccante"
                    }
                    val subTxt = if (p.subInMin != null) "$role · ▲ ${p.subInMin}" else role
                    addView(makeTv(ctx, subTxt, 11f, cOnVar, false))
                }
                row.addView(num)
                row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                p.rating?.let { r ->
                    row.addView(makeTv(ctx, String.format(java.util.Locale.US, "%.1f", r), 12f, cOnSurf, true))
                }
                addView(row)
            }
        }
    }

    // ------------------------------------------------------------------ Statistiche Tab

    private fun renderStatsTab(
        ctx: Context,
        host: LinearLayout,
        data: MatchData,
        dp: (Int) -> Int,
        cSurf: Int,
        cSurfHigh: Int,
        cOnSurf: Int,
        cOnVar: Int,
        cOutline: Int
    ) {
        val card = makeSectionCard(ctx, "Statistiche della partita", dp, cSurf, cOnSurf, cOutline)
        val inner = card.getChildAt(0) as LinearLayout

        // Team crests header
        val crestsRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, dp(10))
        }
        val hLogo = ImageView(ctx).apply {
            if (data.homeLogoUrl.isNotEmpty()) load(data.homeLogoUrl) { allowRgb565(false) }
        }
        val aLogo = ImageView(ctx).apply {
            if (data.awayLogoUrl.isNotEmpty()) load(data.awayLogoUrl) { allowRgb565(false) }
        }
        crestsRow.addView(hLogo, LinearLayout.LayoutParams(dp(26), dp(26)))
        crestsRow.addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f))
        crestsRow.addView(aLogo, LinearLayout.LayoutParams(dp(26), dp(26)))
        inner.addView(crestsRow)

        data.stats.forEach { row ->
            val line = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(8), 0, dp(8))
            }
            val hTv = makeTv(ctx, row.homeVal, 14f, cOnSurf, row.highlight == -1).apply {
                gravity = Gravity.CENTER
                minWidth = dp(44)
                setPadding(dp(8), dp(4), dp(8), dp(4))
                if (row.highlight == -1) {
                    background = GradientDrawable().apply {
                        cornerRadius = dp(12).toFloat()
                        setColor(cSurfHigh)
                    }
                }
            }
            val lblTv = makeTv(ctx, row.label, 13f, cOnVar, false).apply {
                gravity = Gravity.CENTER
            }
            val aTv = makeTv(ctx, row.awayVal, 14f, cOnSurf, row.highlight == 1).apply {
                gravity = Gravity.CENTER
                minWidth = dp(44)
                setPadding(dp(8), dp(4), dp(8), dp(4))
                if (row.highlight == 1) {
                    background = GradientDrawable().apply {
                        cornerRadius = dp(12).toFloat()
                        setColor(cSurfHigh)
                    }
                }
            }
            line.addView(hTv)
            line.addView(lblTv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            line.addView(aTv)
            inner.addView(line)
        }

        host.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    private fun makeSectionCard(
        ctx: Context,
        title: String,
        dp: (Int) -> Int,
        bgColor: Int,
        titleColor: Int,
        outlineColor: Int
    ): MaterialCardView {
        return MaterialCardView(ctx).apply {
            radius = dp(16).toFloat()
            cardElevation = 0f
            strokeWidth = dp(1)
            strokeColor = outlineColor
            setCardBackgroundColor(bgColor)
            val inner = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(14), dp(16), dp(14))
                addView(makeTv(ctx, title, 15f, titleColor, true).apply {
                    setPadding(0, 0, 0, dp(8))
                })
            }
            addView(inner)
        }
    }

    private fun makeTv(ctx: Context, text: String, sp: Float, color: Int, bold: Boolean): TextView {
        return TextView(ctx).apply {
            this.text = text
            textSize = sp
            setTextColor(color)
            if (bold) typeface = Typeface.DEFAULT_BOLD
        }
    }

    // ------------------------------------------------------------------ 2D Pitch Markings

    private class PitchLinesView(ctx: Context) : View(ctx) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#88FFFFFF")
            style = Paint.Style.STROKE
            strokeWidth = 3f
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val pad = 16f
            val left = pad
            val right = w - pad
            val top = pad
            val bottom = h - pad
            val pw = right - left
            val ph = bottom - top

            // Touchlines & halfway line
            canvas.drawRect(left, top, right, bottom, paint)
            canvas.drawLine(left, h / 2f, right, h / 2f, paint)

            // Center circle & spot
            val cr = pw * 0.14f
            canvas.drawCircle(w / 2f, h / 2f, cr, paint)
            canvas.drawCircle(w / 2f, h / 2f, 5f, paint)

            // Top penalty & 6-yard box
            val boxW = pw * 0.56f
            val boxH = ph * 0.15f
            canvas.drawRect(w / 2f - boxW / 2f, top, w / 2f + boxW / 2f, top + boxH, paint)
            val sixW = pw * 0.28f
            val sixH = ph * 0.055f
            canvas.drawRect(w / 2f - sixW / 2f, top, w / 2f + sixW / 2f, top + sixH, paint)
            canvas.drawArc(RectF(w / 2f - cr, top + boxH - cr * 0.6f, w / 2f + cr, top + boxH + cr * 0.6f), 20f, 140f, false, paint)

            // Bottom penalty & 6-yard box
            canvas.drawRect(w / 2f - boxW / 2f, bottom - boxH, w / 2f + boxW / 2f, bottom, paint)
            canvas.drawRect(w / 2f - sixW / 2f, bottom - sixH, w / 2f + sixW / 2f, bottom, paint)
            canvas.drawArc(RectF(w / 2f - cr, bottom - boxH - cr * 0.6f, w / 2f + cr, bottom - boxH + cr * 0.6f), 200f, 140f, false, paint)
        }
    }
}
