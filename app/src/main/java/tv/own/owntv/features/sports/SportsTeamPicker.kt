package tv.own.owntv.features.sports

import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Text
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import org.koin.androidx.compose.koinViewModel
import tv.own.owntv.R
import tv.own.owntv.core.sports.FollowedTeam
import tv.own.owntv.core.sports.SportsCatalog
import tv.own.owntv.core.sports.SportsConfig
import tv.own.owntv.core.sports.model.League
import tv.own.owntv.features.settings.StageFieldRow
import tv.own.owntv.ui.components.OwnTVIcon
import tv.own.owntv.ui.components.OwnTVPopup
import tv.own.owntv.ui.components.trapAllFocusExit
import tv.own.owntv.ui.stage.StageButton
import tv.own.owntv.ui.stage.StageSurface
import tv.own.owntv.ui.stage.drawInnerRing
import tv.own.owntv.ui.theme.StageColors
import tv.own.owntv.ui.theme.StageRadii
import tv.own.owntv.ui.theme.mpx
import tv.own.owntv.ui.theme.stageAccent
import tv.own.owntv.ui.theme.stageRounded
import tv.own.owntv.ui.theme.stageText

/** Leagues the picker offers when they are not followed yet: the big US ones, then MLS and the Premier League. */
private val POPULAR_SLUGS = listOf("nfl", "nba", "mlb", "nhl", "college-football", "mens-college-basketball", "wnba", "usa.1", "eng.1")

/** The picker's league chips: the followed leagues in the user's order (none when every sport is followed), then the popular ones. */
internal fun pickerLeagues(c: SportsConfig): List<League> {
    val followed = if (c.allSports) emptyList() else c.leagues.mapNotNull { SportsCatalog.league(it) }
    val popular = POPULAR_SLUGS.mapNotNull { s -> SportsCatalog.leagues.firstOrNull { it.slug == s } }
    return (followed + popular).distinctBy { it.key }
}

/**
 * "Pick your teams" (tcTV): the easy way to follow teams, instead of Settings › Sports › My teams.
 * Opens by itself the first time Sports is opened with no team followed, and from the "+ Teams" chip
 * (or the My teams chip while nothing is followed). League chips on top, the chosen league's teams below
 * as crests: OK follows, OK again stops. Search finds a team in every league of the followed sports.
 * Following a team in a league not followed yet follows that league too, so its games load.
 */
@Composable
internal fun SportsTeamPicker(onDone: () -> Unit, vm: SportsSettingsViewModel = koinViewModel()) {
    val c by vm.config.collectAsStateWithLifecycle()
    val leagues = remember(c.leagues, c.allSports) { pickerLeagues(c) }
    var leagueKey by remember { mutableStateOf<String?>(null) }
    val shownKey = leagueKey ?: leagues.firstOrNull()?.key
    var query by remember { mutableStateOf("") }
    val searching = query.trim().length >= 2
    val teams by produceState<List<FollowedTeam>?>(null, shownKey, query) {
        value = null
        value = try {
            if (searching) vm.searchTeams(query) else shownKey?.let { vm.leagueTeams(it) }.orEmpty()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
    }
    val first = remember { FocusRequester() }
    // The dialog's window takes focus a moment after it opens and can move it to another chip: ask for the
    // first league a few times while the window settles (before anyone can have pressed a key).
    LaunchedEffect(Unit) {
        for (wait in listOf(60L, 150L, 250L, 400L)) {
            delay(wait)
            runCatching { first.requestFocus() }
        }
    }
    val searchTitle = stringResource(R.string.sports_search_teams)
    OwnTVPopup(onDismissRequest = onDone, stageLayout = true) {
        Box(Modifier.fillMaxSize().background(StageColors.Scrim), contentAlignment = Alignment.Center) {
            Column(
                Modifier.width(1640.mpx).height(940.mpx)
                    // Solid, not glass: the Sports board behind made the crests and names hard to read.
                    .background(StageColors.GlassOff, stageRounded(StageRadii.Sheet))
                    .padding(start = 48.mpx, end = 48.mpx, top = 40.mpx, bottom = 32.mpx)
                    .trapAllFocusExit().focusGroup(),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.tctv_teams_title), style = stageText(34, 800), color = StageColors.Text, maxLines = 1)
                        Spacer(Modifier.height(6.mpx))
                        Text(stringResource(R.string.tctv_teams_sub), style = stageText(20, 500), color = StageColors.Muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    Spacer(Modifier.width(24.mpx))
                    StageButton(text = stringResource(R.string.tctv_teams_done), onClick = onDone)
                }
                LazyRow(
                    Modifier.padding(top = 26.mpx).focusGroup(),
                    horizontalArrangement = Arrangement.spacedBy(12.mpx),
                ) {
                    itemsIndexed(leagues, key = { _, l -> l.key }) { i, l ->
                        val n = c.teams.count { it.league == l.key }
                        val label = if (n > 0) stringResource(R.string.tctv_teams_league_count, sportEmoji(l.sport), l.abbreviation, n)
                        else stringResource(R.string.tctv_teams_league, sportEmoji(l.sport), l.abbreviation)
                        SportsChip(label, on = !searching && l.key == shownKey, modifier = if (i == 0) Modifier.focusRequester(first) else Modifier) {
                            query = ""; leagueKey = l.key
                        }
                    }
                }
                Box(Modifier.padding(top = 14.mpx).width(760.mpx)) {
                    StageFieldRow(icon = OwnTVIcon.SEARCH, label = searchTitle, value = query, onValueChange = { query = it })
                }
                val list = teams
                when {
                    list == null -> PickerNote(stringResource(R.string.tctv_teams_loading))
                    list.isEmpty() -> PickerNote(stringResource(if (searching) R.string.tctv_teams_none else R.string.tctv_teams_failed))
                    else -> LazyVerticalGrid(
                        columns = GridCells.Fixed(6),
                        modifier = Modifier.padding(top = 18.mpx).fillMaxSize().focusRestorer(),
                        verticalArrangement = Arrangement.spacedBy(14.mpx),
                        horizontalArrangement = Arrangement.spacedBy(14.mpx),
                    ) {
                        items(list, key = { it.key }) { t ->
                            TeamTile(t, following = c.teams.any { it.same(t) }, league = if (searching) t.league?.let { SportsCatalog.league(it) }?.abbreviation else null) { vm.pickTeam(t) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PickerNote(text: String) {
    Text(text, style = stageText(22, 600), color = StageColors.Muted, modifier = Modifier.padding(top = 40.mpx, start = 6.mpx))
}

/** One team: crest, name, and a star plus the accent ring while followed. */
@Composable
private fun TeamTile(t: FollowedTeam, following: Boolean, league: String?, onClick: () -> Unit) {
    val a = stageAccent
    val r = StageRadii.Row
    StageSurface(
        onClick = onClick,
        radius = r,
        modifier = Modifier.fillMaxWidth().height(170.mpx),
        contentAlignment = Alignment.Center,
        idle = if (following) {
            Modifier.background(a.accent.copy(alpha = 0.22f), stageRounded(r))
                .drawBehind { drawInnerRing(a.accent.copy(alpha = 0.7f), 1.5f * 1.mpx.toPx(), r.toPx()) }
        } else Modifier.background(StageColors.ControlFill, stageRounded(r)),
    ) { focused ->
        val color = if (focused) a.onAccent else StageColors.Text
        Column(
            Modifier.padding(horizontal = 10.mpx, vertical = 12.mpx).fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.mpx),
        ) {
            Box {
                Crest(tv.own.owntv.core.sports.model.Team(id = t.id, name = t.name, abbreviation = t.abbreviation, logoUrl = t.logoUrl), 64)
                if (following) OwnTVIcon(OwnTVIcon.STAR, if (focused) a.onAccent else a.accent, Modifier.size(24.mpx).align(Alignment.TopEnd))
            }
            Text(t.name, style = stageText(17, 700), color = color, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
            // Search finds the same school in several leagues (Duke in NCAAF and NCAAM): say which.
            if (league != null) Text(league, style = stageText(14, 600), color = if (focused) a.onAccent else StageColors.Muted, maxLines = 1)
        }
    }
}
