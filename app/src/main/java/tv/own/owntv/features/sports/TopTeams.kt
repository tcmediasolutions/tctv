package tv.own.owntv.features.sports

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import tv.own.owntv.core.sports.SportsCatalog
import tv.own.owntv.core.sports.SportsConfig
import tv.own.owntv.core.sports.SportsSource
import tv.own.owntv.core.sports.model.League
import java.net.HttpURLConnection
import java.net.URL

/**
 * tcTV: "Top 25 count as My teams" and "Top 4 seeds count as My teams" (Settings › Sports, both off by default).
 * With one on, a game with a team in the AP Top 25 (college football and basketball) or among a conference's
 * top four playoff seeds (NFL, NBA) counts as one of My teams: it shows first and passes the My teams chip,
 * like a followed team. Only leagues the profile follows are looked up, every few hours. Nothing is saved to
 * the profile's teams, so turning an option off leaves My teams exactly as it was.
 */
object TopTeams {
    private const val PREFS = "tctv_sports_ui"
    private const val KEY_TOP25 = "top25"
    private const val KEY_SEEDS = "top_seeds"
    private const val REFRESH_MS = 6 * 60 * 60 * 1000L
    private const val RANKED = 25
    private const val SEEDS = 4
    private val COLLEGE = setOf("college-football", "mens-college-basketball", "womens-college-basketball")
    private val SEEDED = setOf("nfl", "nba")

    val top25 = MutableStateFlow(false)
    val seeds = MutableStateFlow(false)

    /** League key → the team ids that count, for the options that are on. */
    val ids = MutableStateFlow<Map<String, Set<String>>>(emptyMap())

    private var prefs: SharedPreferences? = null
    private val fetched = HashMap<String, Pair<Long, Set<String>>>()
    private val lock = Mutex()

    fun init(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs = p
        top25.value = p.getBoolean(KEY_TOP25, false)
        seeds.value = p.getBoolean(KEY_SEEDS, false)
    }

    fun setTop25(context: Context, on: Boolean) {
        init(context); top25.value = on; prefs?.edit()?.putBoolean(KEY_TOP25, on)?.apply(); publish()
    }

    fun setSeeds(context: Context, on: Boolean) {
        init(context); seeds.value = on; prefs?.edit()?.putBoolean(KEY_SEEDS, on)?.apply(); publish()
    }

    private fun wanted(slug: String) = (top25.value && slug in COLLEGE) || (seeds.value && slug in SEEDED)

    /** Looks up what the options that are on need, for the followed leagues; each league at most every few hours. */
    suspend fun refresh(source: SportsSource, config: SportsConfig) {
        val followed = config.followedLeagues()
        val leagues = SportsCatalog.leagues.filter { it.key in followed && wanted(it.slug) }
        lock.withLock {
            val now = System.currentTimeMillis()
            for (l in leagues) {
                if (fetched[l.key]?.let { now - it.first < REFRESH_MS } == true) continue
                val got = try {
                    if (l.slug in COLLEGE) apTop25(l) else topSeeds(source, l)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    emptySet()
                }
                if (got.isNotEmpty()) fetched[l.key] = now to got
            }
        }
        publish()
    }

    private fun publish() {
        ids.value = fetched.filterKeys { wanted(it.substringAfter('/')) }.mapValues { it.value.second }
    }

    /** The top four playoff seeds of each conference (core reads ESPN's playoffSeed as the rank for American leagues). */
    private suspend fun topSeeds(source: SportsSource, league: League): Set<String> =
        source.standings(league).groups.flatMap { g -> g.rows.filter { it.rank in 1..SEEDS } }.mapTo(HashSet()) { it.team.id }

    /** ESPN's AP Top 25 for a college league (the first poll when there is no AP one). */
    private suspend fun apTop25(league: League): Set<String> = withContext(Dispatchers.IO) {
        val c = URL("https://site.api.espn.com/apis/site/v2/sports/${league.sport.path}/${league.slug}/rankings").openConnection() as HttpURLConnection
        c.connectTimeout = 10_000
        c.readTimeout = 15_000
        try {
            val body = c.inputStream.bufferedReader().use { it.readText() }
            val list = JSONObject(body).optJSONArray("rankings") ?: return@withContext emptySet()
            val polls = (0 until list.length()).mapNotNull { list.optJSONObject(it) }
            val poll = polls.firstOrNull { it.optString("type") == "ap" } ?: polls.firstOrNull() ?: return@withContext emptySet()
            val ranks = poll.optJSONArray("ranks") ?: return@withContext emptySet()
            (0 until ranks.length()).mapNotNull { ranks.optJSONObject(it) }
                .filter { it.optInt("current", 0) in 1..RANKED }
                .mapNotNull { r -> r.optJSONObject("team")?.optString("id")?.takeIf { it.isNotEmpty() } }
                .toSet()
        } finally {
            c.disconnect()
        }
    }
}
