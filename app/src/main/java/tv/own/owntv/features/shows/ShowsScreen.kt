package tv.own.owntv.features.shows

import android.widget.Toast
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import tv.own.owntv.R
import tv.own.owntv.features.shell.NuvioLauncher
import tv.own.owntv.ui.stage.StageFocus
import tv.own.owntv.ui.stage.stageFocusLook
import tv.own.owntv.ui.theme.StageColors
import tv.own.owntv.ui.theme.mpx
import tv.own.owntv.ui.theme.stageText
import java.util.concurrent.TimeUnit

/** One poster: an IMDb id and what Nuvio needs to open its page. */
data class ShowItem(val id: String, val type: String, val name: String, val poster: String?, val info: String)

private data class RowDef(@StringRes val title: Int, val type: String, val catalog: String)

private val Rows = listOf(
    RowDef(R.string.tctv_shows_popular_movies, "movie", "top"),
    RowDef(R.string.tctv_shows_popular_series, "series", "top"),
    RowDef(R.string.tctv_shows_top_movies, "movie", "imdbRating"),
    RowDef(R.string.tctv_shows_top_series, "series", "imdbRating"),
)

/** Titles opened from here, newest first, kept on the TV (a few KB of preferences). */
private object RecentStore {
    private const val MAX = 20
    private fun prefs(c: android.content.Context) = c.getSharedPreferences("tctv_shows", android.content.Context.MODE_PRIVATE)

    fun load(c: android.content.Context): List<ShowItem> = runCatching {
        val a = JSONArray(prefs(c).getString("recent", "[]"))
        (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            ShowItem(o.getString("id"), o.getString("type"), o.optString("name"), o.optString("poster").takeIf { it.isNotBlank() }, o.optString("info"))
        }
    }.getOrDefault(emptyList())

    fun add(c: android.content.Context, item: ShowItem) {
        val list = listOf(item) + load(c).filter { it.id != item.id }
        val a = JSONArray()
        list.take(MAX).forEach {
            a.put(JSONObject().put("id", it.id).put("type", it.type).put("name", it.name).put("poster", it.poster ?: "").put("info", it.info))
        }
        prefs(c).edit().putString("recent", a.toString()).commit()
    }
}

/** Cinemeta (the public Stremio catalog): small JSON lists of titles with IMDb ids. Rows are cached in memory. */
private object ShowsCatalog {
    private const val ITEMS_PER_ROW = 24
    private val http = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .build()
    private val cache = HashMap<String, List<ShowItem>>()

    /** Titles matching [query], movies then series, from the same public catalog. Null when it cannot be reached. */
    suspend fun search(query: String): List<ShowItem>? {
        val q = java.net.URLEncoder.encode(query.trim(), "UTF-8").replace("+", "%20")
        val movies = fetch("movie", "top/search=$q")
        val series = fetch("series", "top/search=$q")
        if (movies == null && series == null) return null
        return (movies.orEmpty().take(12) + series.orEmpty().take(12))
    }

    private suspend fun fetch(type: String, path: String): List<ShowItem>? = withContext(Dispatchers.IO) {
        runCatching {
            val request = Request.Builder().url("https://v3-cinemeta.strem.io/catalog/$type/$path.json").build()
            http.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) error("http ${resp.code}")
                val metas = JSONObject(resp.body.string()).getJSONArray("metas")
                buildList {
                    for (i in 0 until minOf(metas.length(), ITEMS_PER_ROW)) {
                        val m = metas.getJSONObject(i)
                        val id = m.optString("imdb_id").ifBlank { m.optString("id") }
                        if (id.isBlank()) continue
                        add(ShowItem(id, type, m.optString("name"), m.optString("poster").takeIf { it.isNotBlank() }, m.optString("releaseInfo")))
                    }
                }
            }
        }.getOrNull()
    }

    suspend fun load(def: RowDef): List<ShowItem>? {
        val key = "${def.type}/${def.catalog}"
        cache[key]?.let { return it }
        return withContext(Dispatchers.IO) {
            runCatching {
                val request = Request.Builder().url("https://v3-cinemeta.strem.io/catalog/$key.json").build()
                http.newCall(request).execute().use { resp ->
                    if (!resp.isSuccessful) error("http ${resp.code}")
                    val metas = JSONObject(resp.body.string()).getJSONArray("metas")
                    buildList {
                        for (i in 0 until minOf(metas.length(), ITEMS_PER_ROW)) {
                            val m = metas.getJSONObject(i)
                            val id = m.optString("imdb_id").ifBlank { m.optString("id") }
                            if (id.isBlank()) continue
                            add(ShowItem(id, def.type, m.optString("name"), m.optString("poster").takeIf { it.isNotBlank() }, m.optString("releaseInfo")))
                        }
                    }
                }
            }.getOrNull()?.also { cache[key] = it }
        }
    }
}

/**
 * TCtv's Movies & Shows page: poster rows from the public catalog; OK on a poster opens that title in
 * NuvioTV, which finds the streams. Nothing is played or stored here.
 */
@Composable
fun ShowsScreen(
    onChildFocused: () -> Unit,
    contentStart: Dp,
    restoreFocus: Boolean = false,
    onRestored: () -> Unit = {},
    onEntryHook: (((() -> Boolean)?) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val rows = remember { mutableStateOf<List<Pair<RowDef, List<ShowItem>?>>>(Rows.map { it to null }) }
    var failed by remember { mutableStateOf(false) }
    val recent = remember { mutableStateOf(RecentStore.load(context)) }
    val firstFocus = remember { FocusRequester() }
    val searchFocus = remember { FocusRequester() }
    val resultFocus = remember { FocusRequester() }
    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<ShowItem>?>(null) }
    LaunchedEffect(query) {
        if (query.trim().length < 2) { results = null; return@LaunchedEffect }
        kotlinx.coroutines.delay(450)
        results = ShowsCatalog.search(query) ?: emptyList()
    }

    LaunchedEffect(Unit) {
        Rows.forEachIndexed { i, def ->
            val items = ShowsCatalog.load(def)
            if (items == null) failed = true
            rows.value = rows.value.toMutableList().also { it[i] = def to (items ?: emptyList()) }
        }
    }
    val firstRowIndex = rows.value.indexOfFirst { !it.second.isNullOrEmpty() }
    val hasRecent = recent.value.isNotEmpty()
    val canFocus = hasRecent || firstRowIndex >= 0
    DisposableEffect(onEntryHook, canFocus) {
        onEntryHook?.invoke { canFocus && runCatching { firstFocus.requestFocus(); true }.getOrDefault(false) }
        onDispose { onEntryHook?.invoke(null) }
    }
    LaunchedEffect(restoreFocus, canFocus) {
        if (restoreFocus && canFocus) {
            runCatching { firstFocus.requestFocus() }
            onRestored()
        }
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(top = 110.mpx, bottom = 60.mpx),
        verticalArrangement = Arrangement.spacedBy(26.mpx),
    ) {
        item {
            Column(Modifier.padding(start = contentStart)) {
                Text(stringResource(R.string.tctv_shows_title), style = stageText(38, 800), color = StageColors.Text)
                Text(stringResource(R.string.tctv_shows_hint), style = stageText(18, 400), color = StageColors.Muted, modifier = Modifier.padding(top = 6.mpx))
                if (failed) {
                    Text(stringResource(R.string.tctv_shows_error), style = stageText(18, 600), color = StageColors.Muted, modifier = Modifier.padding(top = 10.mpx))
                }
            }
        }
        item(key = "search") {
            tv.own.owntv.features.search.SearchFieldRow(
                query = query,
                onQueryChange = { query = it },
                fieldFocus = searchFocus,
                focusDown = if (!results.isNullOrEmpty()) resultFocus else firstFocus,
                modifier = Modifier.fillMaxWidth().padding(start = contentStart, end = 60.mpx),
            )
        }
        if (results != null) {
            item(key = "results") {
                Column {
                    if (results.isNullOrEmpty()) {
                        Text(stringResource(R.string.tctv_shows_no_results), style = stageText(18, 600), color = StageColors.Muted, modifier = Modifier.padding(start = contentStart))
                    } else {
                        Text(
                            stringResource(R.string.tctv_shows_results), style = stageText(24, 700), color = StageColors.Text,
                            modifier = Modifier.padding(start = contentStart, bottom = 12.mpx),
                        )
                        LazyRow(
                            contentPadding = androidx.compose.foundation.layout.PaddingValues(start = contentStart, end = 60.mpx),
                            horizontalArrangement = Arrangement.spacedBy(18.mpx),
                        ) {
                            items(results.orEmpty(), key = { it.type + it.id }) { item ->
                                PosterCard(
                                    item = item,
                                    modifier = if (item === results.orEmpty().first()) Modifier.focusRequester(resultFocus) else Modifier,
                                    onFocused = onChildFocused,
                                    onOpen = {
                                        RecentStore.add(context, item); recent.value = RecentStore.load(context)
                                        if (!NuvioLauncher.openTitle(context, item.type, item.id)) {
                                            Toast.makeText(context, context.getString(R.string.tctv_nuvio_missing), Toast.LENGTH_LONG).show()
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
        if (hasRecent) {
            item(key = "recent") {
                Column {
                    Text(
                        stringResource(R.string.tctv_shows_continue), style = stageText(24, 700), color = StageColors.Text,
                        modifier = Modifier.padding(start = contentStart, bottom = 12.mpx),
                    )
                    LazyRow(
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(start = contentStart, end = 60.mpx),
                        horizontalArrangement = Arrangement.spacedBy(18.mpx),
                    ) {
                        items(recent.value, key = { it.id }) { item ->
                            PosterCard(
                                item = item,
                                modifier = if (item === recent.value.first()) Modifier.focusRequester(firstFocus) else Modifier,
                                onFocused = onChildFocused,
                                onOpen = {
                                    RecentStore.add(context, item); recent.value = RecentStore.load(context)
                                    if (!NuvioLauncher.openTitle(context, item.type, item.id)) {
                                        Toast.makeText(context, context.getString(R.string.tctv_nuvio_missing), Toast.LENGTH_LONG).show()
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
        rows.value.forEachIndexed { rowIndex, (def, items) ->
            if (items != null && items.isEmpty()) return@forEachIndexed
            item(key = "${def.type}/${def.catalog}") {
                Column {
                    Text(
                        stringResource(def.title), style = stageText(24, 700), color = StageColors.Text,
                        modifier = Modifier.padding(start = contentStart, bottom = 12.mpx),
                    )
                    if (items == null) {
                        Text(stringResource(R.string.tctv_shows_loading), style = stageText(18, 400), color = StageColors.Muted, modifier = Modifier.padding(start = contentStart))
                    } else {
                        LazyRow(
                            contentPadding = androidx.compose.foundation.layout.PaddingValues(start = contentStart, end = 60.mpx),
                            horizontalArrangement = Arrangement.spacedBy(18.mpx),
                        ) {
                            items(items, key = { it.id }) { item ->
                                val isFirst = !hasRecent && rowIndex == firstRowIndex && item === items.first()
                                PosterCard(
                                    item = item,
                                    modifier = if (isFirst) Modifier.focusRequester(firstFocus) else Modifier,
                                    onFocused = onChildFocused,
                                    onOpen = {
                                        RecentStore.add(context, item); recent.value = RecentStore.load(context)
                                        if (!NuvioLauncher.openTitle(context, item.type, item.id)) {
                                            Toast.makeText(context, context.getString(R.string.tctv_nuvio_missing), Toast.LENGTH_LONG).show()
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PosterCard(item: ShowItem, modifier: Modifier, onFocused: () -> Unit, onOpen: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val shape = tv.own.owntv.ui.theme.stageRounded(10.mpx)
    Column(modifier.width(150.mpx)) {
        Box(
            Modifier
                .size(width = 150.mpx, height = 225.mpx)
                .then(if (focused) Modifier.stageFocusLook(StageFocus.POSTER, 10.mpx) else Modifier)
                .clip(shape)
                .background(Color(0x22FFFFFF))
                .onFocusChanged { focused = it.isFocused; if (it.isFocused) onFocused() }
                .clickable(onClick = onOpen),
        ) {
            if (item.poster != null) {
                AsyncImage(model = item.poster, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            }
        }
        Text(
            item.name, style = stageText(16, 600), color = StageColors.Text, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth().padding(top = 8.mpx),
        )
        Text(item.info, style = stageText(14, 400), color = StageColors.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
