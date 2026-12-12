package tv.own.owntv.features.sports

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import tv.own.owntv.core.database.dao.SourceDao
import tv.own.owntv.core.nav.MainSection
import tv.own.owntv.core.repository.activeProfileSources
import tv.own.owntv.core.settings.SettingsRepository
import tv.own.owntv.core.sports.FollowedTeam
import tv.own.owntv.core.sports.RebuildState
import tv.own.owntv.core.sports.SportsActivityTracker
import tv.own.owntv.core.sports.SportsConfig
import tv.own.owntv.core.sports.SportsMemory
import tv.own.owntv.core.sports.SportsRepository
import tv.own.owntv.core.sports.SportsSource
import tv.own.owntv.core.sports.SportsSuggestion
import tv.own.owntv.core.sports.SportsTeamSearch
import java.util.Locale

/**
 * Settings → Sports. Every value is the active profile's `SportsConfig`, so it travels in
 * backups and local sync with no extra work; "Show Sports in the menu" is the Navigation setting's own
 * hidden set.
 */
class SportsSettingsViewModel(
    private val settings: SettingsRepository,
    private val source: SportsSource,
    private val repository: SportsRepository,
    private val calendar: tv.own.owntv.core.sports.SportsCalendar,
    activity: SportsActivityTracker,
    sourceDao: SourceDao,
) : ViewModel() {

    val config: StateFlow<SportsConfig> = settings.activeSportsConfig
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SportsConfig())

    val shownInMenu: StateFlow<Boolean> = settings.navMenuHidden.map { MainSection.SPORTS.name !in it }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)

    /** The profile's live playlists (id → name), for the Playlist filter. */
    val playlists: StateFlow<List<Pair<Long, String>>> = activeProfileSources(settings, sourceDao)
        .map { a -> a.sources.filter { it.syncLive }.map { it.id to it.name } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** When the sports data was last rebuilt, and whether a rebuild runs now (Refresh sports data now). */
    val rebuiltAt: StateFlow<Long?> = activity.rebuiltAt
    val rebuilding: StateFlow<Boolean> = activity.rebuild.map { it is RebuildState.Running }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    /** Refresh sports data now: the board built again, and the saved current and future calendar months marked out of date. */
    fun rebuild() {
        repository.rebuild()
        calendar.markStale()
    }

    /** The app's language, which ranks first until the user picks commentary languages. */
    val appLanguage: String get() = Locale.getDefault().language

    fun update(transform: (SportsConfig) -> SportsConfig) = viewModelScope.launch {
        settings.updateSportsConfig(settings.activeProfileIdNow(), transform)
    }

    fun setShownInMenu(on: Boolean) = viewModelScope.launch {
        val hidden = settings.navMenuHidden.first()
        settings.setNavMenuHidden(if (on) hidden - MainSection.SPORTS.name else hidden + MainSection.SPORTS.name)
    }

    fun toggleLeague(key: String) = update { c ->
        val now = c.leagues
        c.copy(leagues = if (key in now) now - key else now + key)
    }

    /** The Move overlay saved a new sport order (Settings → Sports and leagues). */
    fun setSportOrder(order: List<tv.own.owntv.core.sports.model.Sport>) = update { it.copy(sportOrder = order) }

    /**
     * The Move overlay saved a new order for one sport's chosen leagues: they go first, the other
     * chosen leagues follow as they were (only the order within a sport ranks anything).
     */
    fun setLeagueOrder(keys: List<String>) = update { c -> c.copy(leagues = keys + (c.leagues - keys.toSet())) }

    fun toggleTeam(team: FollowedTeam) = update { c ->
        if (c.teams.any { it.same(team) }) c.copy(teams = c.teams.filterNot { it.same(team) }) else c.copy(teams = c.teams + team)
    }

    /** My teams, Left / Right on a team: whether it shows in the launcher's scores and whether Goal alerts count it. */
    fun setTeamMode(team: FollowedTeam, onLauncher: Boolean, alerts: Boolean) = update { c ->
        c.copy(teams = c.teams.map { if (it.same(team)) it.copy(onLauncher = onLauncher, alerts = alerts) else it })
    }

    fun suggestions(c: SportsConfig): List<SportsSuggestion> = SportsMemory.suggestions(c, c.followedLeagues())

    // Checked core's SportsTeamSearch source directly (ahXN00/OwnTV_Core): it caches each league's
    // teams individually and retries only the ones that failed after 30s, rather than discarding the
    // whole index on one bad league -- strictly better than the hand-rolled all-or-nothing version this
    // replaced. Also searches every league of each followed sport, not just the followed leagues
    // themselves (e.g. following the NFL finds a college team too).
    private val teamSearch = SportsTeamSearch(source)

    suspend fun searchTeams(query: String): List<FollowedTeam> = teamSearch.search(config.value, query)

    // "Pick your teams" (SportsTeamPicker): each league's whole team list, fetched once per screen.
    private val leagueTeamLists = java.util.concurrent.ConcurrentHashMap<String, List<FollowedTeam>>()

    suspend fun leagueTeams(key: String): List<FollowedTeam> {
        leagueTeamLists[key]?.let { return it }
        val league = tv.own.owntv.core.sports.SportsCatalog.league(key) ?: return emptyList()
        val list = source.teams(league)
            .map { FollowedTeam(league.sport, it.id, it.name, it.abbreviation, league.key, logoUrl = it.logoUrl) }
            .distinctBy { it.key }
            .sortedBy { it.name.lowercase(Locale.ROOT) }
        if (list.isNotEmpty()) leagueTeamLists[key] = list
        return list
    }

    /** The picker's OK: follow or stop following. A team whose league is not followed yet brings the league with it, so its games load. */
    fun pickTeam(team: FollowedTeam) = update { c ->
        if (c.teams.any { it.same(team) }) {
            c.copy(teams = c.teams.filterNot { it.same(team) })
        } else {
            val key = team.league
            val withLeague = if (key != null && !c.allSports && key !in c.leagues) c.copy(leagues = c.leagues + key) else c
            withLeague.copy(teams = c.teams + team)
        }
    }

    // Follows saved before leagues were recorded match every league of their sport. Where the team search
    // finds exactly one team with that id and name, give the follow its league.
    init { viewModelScope.launch { runCatching {
        val pid = settings.activeProfileIdNow(); val c = settings.sportsConfig(pid).first()
        // The same lookup gives a follow saved before crests were recorded its crest. The follow's own choices are kept.
        val fixes = c.teams.filter { it.league == null || it.logoUrl == null }.mapNotNull { t ->
            teamSearch.search(c, t.name).filter { it.key == t.key && it.league != null && (t.league == null || it.league == t.league) && it.name.equals(t.name, ignoreCase = true) }.singleOrNull()
                ?.takeIf { it.league != t.league || it.logoUrl != t.logoUrl }?.let { t to t.copy(league = it.league, logoUrl = it.logoUrl ?: t.logoUrl) } }
        if (fixes.isNotEmpty()) settings.updateSportsConfig(pid) { cur -> cur.copy(teams = cur.teams.map { t -> fixes.firstOrNull { it.first == t }?.second ?: t }) }
    } } }
}
