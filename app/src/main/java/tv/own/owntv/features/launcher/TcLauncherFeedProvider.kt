package tv.own.owntv.features.launcher

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.koin.core.context.GlobalContext
import tv.own.owntv.core.launcher.LauncherContinuationKind
import tv.own.owntv.core.launcher.LauncherIntegrationRepository
import tv.own.owntv.core.settings.SettingsRepository
import android.content.Intent
import kotlinx.coroutines.flow.first
import tv.own.owntv.core.database.dao.ChannelDao
import tv.own.owntv.core.database.dao.HistoryDao
import tv.own.owntv.core.launcher.LauncherDeepLink
import tv.own.owntv.core.model.MediaType
import tv.own.owntv.core.sports.Demand
import tv.own.owntv.core.customize.CustomizationStore
import tv.own.owntv.core.live.LiveEpgReader
import tv.own.owntv.core.sports.FollowedTeam
import tv.own.owntv.core.sports.MatchNotifications
import tv.own.owntv.core.sports.SportsRepository
import tv.own.owntv.core.sports.model.Match
import tv.own.owntv.core.sports.model.MatchState

/**
 * Feed for TC Launcher (the tcLauncher home screen): content://tv.own.owntv.tclauncher/feed returns one row,
 * "Continue in TCtv" — last channels, movies and episodes with progress, each opening straight into
 * playback through TCtv's own owntv://play deep links. Read-only; built from the same planner that
 * fills Android TV's Watch Next.
 */
/** Wire keys of TC Launcher's feed JSON (technical, never shown — enum names keep them out of the i18n inventory). */
private enum class K { json, rows, id, title, subtitle, badge, image, progress, action, type, uri, `package`, tiles, tctv, tctvfav, scores, games, accent, description, info, next, nowStart, nowStop, guide, start, stop, search, q, logo, mine, league }

class TcLauncherFeedProvider : ContentProvider() {
    override fun onCreate() = true

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
        // Watch history and favourites are private: only TC Launcher (and this app) may read them.
        if (callingPackage !in LAUNCHERS && callingPackage != context?.packageName) return MatrixCursor(arrayOf(K.json.name))
        // content://…/games is asked for only while the launcher's games ticker is open; the regular feed stays light.
        val json = when (uri.lastPathSegment) {
            K.games.name -> runCatching { buildGames(uri.getBooleanQueryParameter(K.mine.name, false), uri.getQueryParameter(K.league.name)?.takeIf { it.isNotBlank() }).toString() }.getOrNull()
            K.search.name -> runCatching { buildSearch(uri.getQueryParameter(K.q.name).orEmpty()).toString() }.getOrNull()
            else -> cachedFeed()
        } ?: JSONObject().put(K.rows.name, JSONArray()).toString()
        return MatrixCursor(arrayOf(K.json.name)).apply { addRow(arrayOf(json)) }
    }

    // The launcher asks every minute and on every return home; rebuilding meant ~160 queries each time. One build at a
    // time, reused for 45 s; if a rebuild fails, the last good one is served.
    private fun cachedFeed(): String? = synchronized(feedLock) {
        val now = System.currentTimeMillis()
        feedJson?.takeIf { now - feedAt < FEED_TTL_MS }?.let { return it }
        runCatching { buildFeed().toString() }.getOrNull()?.also { feedJson = it; feedAt = now } ?: feedJson
    }

    private companion object {
        const val FEED_TTL_MS = 45_000L
        val LAUNCHERS = setOf("app.tclauncher")
        val feedLock = Any()
        // Scores for the launcher: while it keeps asking, one collector holds a sports demand so the engine keeps the
        // board live. It lapses HOLD_MS after the last ask, and the engine goes back to sleep.
        const val HOLD_MS = 100_000L
        val holdScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default)
        @Volatile var holdUntil = 0L
        var holdJob: kotlinx.coroutines.Job? = null
        fun holdLive(repo: SportsRepository) {
            holdUntil = System.currentTimeMillis() + HOLD_MS
            synchronized(feedLock) {
                if (holdJob?.isActive == true) return
                holdJob = holdScope.launch {
                    val c = launch { repo.observe(Demand.HomeRow).collect { } }
                    while (System.currentTimeMillis() < holdUntil) kotlinx.coroutines.delay(5_000)
                    c.cancel()
                }
            }
        }
        @Volatile var feedJson: String? = null
        @Volatile var feedAt = 0L
    }

    /** mine = only the user's followed teams (the launcher's strip); otherwise every league's games (the ticker). */
    private fun buildGames(mine: Boolean = false, league: String? = null): JSONObject = runBlocking {
        val koin = GlobalContext.get(); val pid = koin.get<SettingsRepository>().activeProfileIdNow()
        val rows = JSONArray()
        scores(koin, pid, all = !mine, wait = true, league = league)?.let { rows.put(JSONObject().put(K.id.name, K.games.name).put(K.tiles.name, it)) }
        JSONObject().put(K.rows.name, rows)
    }

    /** The launcher's search: live channels whose name contains [q], each straight into playback. */
    private fun buildSearch(q: String): JSONObject = runBlocking {
        val koin = GlobalContext.get(); val settings = koin.get<SettingsRepository>()
        val pid = settings.activeProfileIdNow(); val tiles = JSONArray()
        if (pid >= 0 && q.isNotBlank()) runCatching {
            val ids = tv.own.owntv.core.repository.activeSourceIds(settings, koin.get<tv.own.owntv.core.database.dao.SourceDao>(), pid, MediaType.LIVE)
            koin.get<ChannelDao>().channelsForGuide(ids, tv.own.owntv.core.database.entity.nameKeyOf(q.trim()), 30).forEach { ch ->
                tiles.put(JSONObject().put(K.id.name, K.tctv.name + ch.id).put(K.title.name, ch.name).put(K.badge.name, MediaType.LIVE.name)
                    .apply { ch.logoUrl?.let { put(K.image.name, it) } }
                    .put(K.action.name, JSONObject().put(K.type.name, K.uri.name).put(K.uri.name, LauncherDeepLink.Live(ch.sourceId, ch.remoteId, ch.name, ch.id).toUri().toString()).put(K.`package`.name, context!!.packageName)))
            }
        }
        JSONObject().put(K.rows.name, JSONArray().put(JSONObject().put(K.id.name, K.search.name).put(K.tiles.name, tiles)))
    }

    private fun buildFeed(): JSONObject = runBlocking {
        val koin = GlobalContext.get()
        val settings = koin.get<SettingsRepository>()
        val launcher = koin.get<LauncherIntegrationRepository>()
        val pid = settings.activeProfileIdNow()
        val items = if (pid < 0) emptyList() else withTimeoutOrNull(4_000) { launcher.buildSnapshot(pid).continuationItems }.orEmpty()
        val tiles = JSONArray(); val favTiles = JSONArray()
        // Live TV first: the channels last watched (TCtv's watch history), each straight back into playback.
        if (pid >= 0) runCatching {
            val history = koin.get<HistoryDao>(); val channels = koin.get<ChannelDao>()
            // Now/next from TCtv's own guide (cached ~5 min in the reader) — the launcher's mini guide.
            val epg = runCatching { koin.get<LiveEpgReader>() }.getOrNull()
            val cust = runCatching { koin.get<CustomizationStore>().observe(pid, MediaType.LIVE).first() }.getOrNull()
            val shift = runCatching { settings.epgOffsetMinutes.first() }.getOrDefault(0)
            // Two lists for the launcher's Live TV guide: recently watched, and the Favorites playlist.
            val guideDeadline = System.currentTimeMillis() + 2_500 // whole mini guide; channels past it come without now/next
            val recent = history.getForProfileType(pid, MediaType.LIVE).sortedByDescending { it.watchedAt }.take(16).map { it.itemId }
            val favs = runCatching { koin.get<tv.own.owntv.core.database.dao.FavoriteDao>().observeFavoriteIds(pid, MediaType.LIVE).first().take(24) }.getOrDefault(emptyList())
            for ((arr, ids) in listOf(tiles to recent, favTiles to favs)) ids.forEach { itemId ->
                val ch = channels.getById(itemId) ?: return@forEach
                val nn = if (epg != null && cust != null && System.currentTimeMillis() < guideDeadline) withTimeoutOrNull(400) { epg.nowNext(ch, cust, shift, storedOnly = true) } else null
                arr.put(JSONObject().put(K.id.name, K.tctv.name + itemId).put(K.title.name, ch.name).put(K.badge.name, MediaType.LIVE.name)
                    .apply { nn?.now?.let { n -> put(K.subtitle.name, n.title); n.description?.let { d -> put(K.description.name, d) }; put(K.nowStart.name, n.startMs); put(K.nowStop.name, n.stopMs)
                        if (n.stopMs > n.startMs) put(K.progress.name, ((System.currentTimeMillis() - n.startMs).toDouble() / (n.stopMs - n.startMs)).coerceIn(0.0, 1.0)) } }
                    .apply { nn?.next?.let { n -> put(K.next.name, n.title); put(K.info.name, n.startMs) } }
                    // The launcher's guide grid: now + what follows, about the next 4 hours.
                    .apply { nn?.let { g -> val list = JSONArray(); val end = System.currentTimeMillis() + 4 * 60 * 60_000L
                        (listOfNotNull(g.now, g.next) + g.upcoming).distinctBy { it.startMs }.filter { it.stopMs > System.currentTimeMillis() && it.startMs < end }.sortedBy { it.startMs }.take(10)
                            .forEach { e -> list.put(JSONObject().put(K.title.name, e.title).put(K.start.name, e.startMs).put(K.stop.name, e.stopMs).apply { e.description?.let { put(K.description.name, it) } }) }
                        if (list.length() > 0) put(K.guide.name, list) } }
                    .apply { ch.logoUrl?.let { put(K.image.name, it) } }
                    .put(K.action.name, JSONObject().put(K.type.name, K.uri.name).put(K.uri.name, LauncherDeepLink.Live(ch.sourceId, ch.remoteId, ch.name, ch.id).toUri().toString()).put(K.`package`.name, context!!.packageName)))
            }
        }
        items.filter { it.kind != LauncherContinuationKind.LIVE }.sortedByDescending { it.lastEngagementAt }.take(15).forEach { it ->
            tiles.put(JSONObject()
                .put(K.id.name, it.stableKey)
                .put(K.title.name, it.containerTitle ?: it.title)
                .apply { (if (it.containerTitle != null) it.title else it.subtitle)?.let { s -> put(K.subtitle.name, s) } }
                .put(K.badge.name, it.kind.name)
                .apply { it.posterUrl?.let { p -> put(K.image.name, p) } }
                .apply { if (it.durationMs > 0 && it.kind != LauncherContinuationKind.LIVE) put(K.progress.name, it.positionMs.toDouble() / it.durationMs) }
                .put(K.action.name, JSONObject().put(K.type.name, K.uri.name).put(K.uri.name, it.playbackUri.toString()).put(K.`package`.name, context!!.packageName)))
        }
        // The row's title is TC Launcher's to name (it knows the "tctv" row); no user-facing text here.
        val rows = JSONArray().put(JSONObject().put(K.id.name, K.tctv.name).put(K.tiles.name, tiles))
        if (favTiles.length() > 0) rows.put(JSONObject().put(K.id.name, K.tctvfav.name).put(K.tiles.name, favTiles))
        scores(koin, pid)?.let { if (it.length() > 0) rows.put(JSONObject().put(K.id.name, K.scores.name).put(K.tiles.name, it)) }
        JSONObject().put(K.rows.name, rows)
    }

    /** Your followed teams only (Settings → Sports): live, today's upcoming and recent finals; each opens that match's page. */
    /** league = one league's key (tcLauncher's "Games in the scores row" set to a league): every game of it, followed teams or not. */
    private suspend fun scores(koin: org.koin.core.Koin, pid: Long, all: Boolean = false, wait: Boolean = false, league: String? = null): JSONArray? = runCatching {
        if (pid < 0) return null
        val cfg = koin.get<SettingsRepository>().sportsConfig(pid).first()
        val keys = cfg.teams.map { it.key }.toSet()
        if (keys.isEmpty() && !all) return JSONArray()
        // The board starts empty in a fresh process (cache not loaded yet): wait for real matches, briefly.
        val repo = koin.get<SportsRepository>()
        if (wait) holdLive(repo)   // keeps the board refreshing while the launcher shows scores
        val live = if (wait) repo.board.value.takeIf { it.matches.isNotEmpty() } ?: withTimeoutOrNull(2_000) { repo.board.first { it.matches.isNotEmpty() } } else null
        val board = live ?: withTimeoutOrNull(1_000) { repo.cachedBoard() } ?: return JSONArray()
        // The first answer after a quiet spell can still be the stored board, hours old: a game it calls "live" that
        // started over 5 h ago is really over, so those are always left out.
        val now = System.currentTimeMillis(); val day = 24 * 60 * 60_000L
        val byKey = cfg.teams.filter { it.onLauncher }.groupBy { it.key }   // ids repeat across leagues of a sport, so the league has to match too
        fun mine(m: Match): Boolean { val lk = tv.own.owntv.core.sports.model.League.keyOf(m.sport, m.leagueSlug)
            return m.competitors.any { c -> byKey[FollowedTeam(m.sport, c.team.id, c.team.name).key]?.any { it.league == lk || (it.league == null && it.name.equals(c.team.name, ignoreCase = true)) } == true } }
        val out = JSONArray()
        board.matches.filter { (league == null || tv.own.owntv.core.sports.model.League.keyOf(it.sport, it.leagueSlug) == league) && (all || mine(it)) && when (it.state) { MatchState.IN -> now - it.startMs < 5 * 60 * 60_000L; MatchState.PRE -> it.startMs - now < (if (all) day / 8 else day); MatchState.POST -> now - it.startMs < day; else -> false } }
            .sortedWith(compareBy({ it.state != MatchState.IN }, { it.state == MatchState.POST }, { it.startMs })).filter { !all || it.state != MatchState.POST }.take(if (all) 40 else 10).forEach { m ->
                val a = m.away; val h = m.home
                // Always "away … home" so the away logo (left) and home logo (right) sit next to their own team.
                val an = a?.team?.abbreviation?.ifEmpty { a.team.shortName }; val hn = h?.team?.abbreviation?.ifEmpty { h.team.shortName }
                val line = if (m.state == MatchState.PRE) (if (an != null && hn != null) buildString { append(an); append(' '); append('@'); append(' '); append(hn) } else m.title) else buildString {
                    append(a?.team?.abbreviation?.ifEmpty { a.team.shortName }); append(' '); append(a?.score?.text); append(' '); append(Typography.ndash); append(' ')
                    append(h?.score?.text); append(' '); append(h?.team?.abbreviation?.ifEmpty { h.team.shortName }) }
                val open = Intent(Intent.ACTION_MAIN).setPackage(context!!.packageName).putExtra(MatchNotifications.EXTRA_MATCH_KEY, m.key)
                out.put(JSONObject().put(K.id.name, m.key).put(K.title.name, line).put(K.subtitle.name, (if (m.state == MatchState.PRE) android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(m.startMs)) else null)   // start time in the TV's own time zone
                    ?: m.statusText?.ifBlank { null } ?: (if (m.state == MatchState.IN) m.clock?.display?.ifEmpty { null } else null))   // status text first: start time before a game, Final after; a 0:00 / 12:00 clock means nothing then
                    // image = away (left of the line), logo = home (right), each only its own team's: ESPN has no logo for some
                    // small schools, and borrowing the other team's put it beside the wrong name. The launcher draws initials instead.
                    .put(K.badge.name, m.state.name).apply { a?.team?.logoUrl?.let { put(K.image.name, it) }; h?.team?.logoUrl?.let { put(K.logo.name, it) } }
                    .put(K.action.name, JSONObject().put(K.type.name, K.uri.name).put(K.uri.name, open.toUri(Intent.URI_INTENT_SCHEME))))
            }
        out
    }.getOrNull()


    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
}
