package tv.own.owntv.features.epg

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import org.koin.core.context.GlobalContext
import android.content.SharedPreferences
import tv.own.owntv.core.database.dao.EpgDao
import tv.own.owntv.core.database.dao.ProfileDao
import tv.own.owntv.core.database.dao.SourceDao
import tv.own.owntv.core.epg.EpgSourceStore
import tv.own.owntv.core.model.SourceType
import tv.own.owntv.core.sync.AutoRefresh
import tv.own.owntv.core.sync.ImportFinalizer
import tv.own.owntv.core.sync.SyncContentTypes
import tv.own.owntv.core.sync.work.CatalogSyncScheduler
import tv.own.owntv.core.sync.work.EpgSyncScheduler
import java.util.concurrent.TimeUnit

/**
 * tcTV: keeps the channel list and the TV Guide current without anyone opening tcTV.
 *
 * Upstream refreshes a playlist or EPG feed only when tcTV is opened and that source's auto refresh is
 * turned on (it is off by default). A box that sits on the home screen for days ends up with an empty
 * guide and with the channel names of the day the playlist was added. Dispatcharr now renames event
 * channels and hides empty event slots every 30 minutes, so the playlist has to follow.
 *
 * Every hour, with a network: an M3U playlist synced more than 3 hours ago and an EPG feed synced more
 * than 6 hours ago are re-synced. Only sources that were synced before are touched, and only playlists
 * that belong to a profile. Xtream and Stalker playlists are left to their own auto refresh (their
 * catalog syncs are heavy). The jobs carry [AutoRefresh.REASON], so the sync workers wait while
 * something is playing, and a source that is already syncing is left alone (KEEP). A source whose
 * last keeper sync did not succeed (e.g. a playlist still pointing at an old server) is tried again
 * only after a day.
 */
class EpgKeeperWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = runCatching {
        val koin = GlobalContext.get()
        val now = System.currentTimeMillis()
        val prefs = applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val sources: SourceDao = koin.get()
        val profiles: ProfileDao = koin.get()
        val catalog: CatalogSyncScheduler = koin.get()
        val finalizer: ImportFinalizer = koin.get()
        val owners = mutableMapOf<Long, MutableList<Long>>()
        profiles.getAllOnce().forEach { p -> sources.sourceIdsForProfile(p.id).forEach { owners.getOrPut(it) { mutableListOf() } += p.id } }
        sources.getAllOnce().filter { it.type == SourceType.M3U && it.id in owners }.forEach { src ->
            val last = src.lastSyncAt ?: 0L
            if (last > 0L && now - last >= PLAYLIST_STALE_MS && due(prefs, "p${src.id}", last, now)) {
                Log.i(TAG, "keeper: playlist ${src.id} (profiles ${owners[src.id]}) is ${(now - last) / 3_600_000} h old, re-syncing")
                val counts = finalizer.contentCounts(src.id)
                catalog.enqueueSync(
                    src.id,
                    reason = AutoRefresh.REASON,
                    contentTypes = SyncContentTypes.enabledOf(src),
                    baseItemCount = counts.channels + counts.movies + counts.series,
                    policy = ExistingWorkPolicy.KEEP,
                )
            }
        }
        val store: EpgSourceStore = koin.get()
        val scheduler: EpgSyncScheduler = koin.get()
        val dao: EpgDao = koin.get()
        store.getAll().forEach { src ->
            val last = src.lastSyncAt ?: 0L
            if (last > 0L && now - last >= STALE_MS && due(prefs, "e${src.id}", last, now)) {
                Log.i(TAG, "keeper: feed ${src.id} is ${(now - last) / 3_600_000} h old, re-syncing")
                scheduler.enqueueSync(src.id, reason = AutoRefresh.REASON, baseProgrammes = dao.countForSources(listOf(src.id)), policy = ExistingWorkPolicy.KEEP)
            }
        }
        Result.success()
    }.getOrElse { Log.w(TAG, "keeper failed", it); Result.retry() }

    /** False while the previous keeper try for [key] left lastSyncAt where it was, less than a day ago. */
    private fun due(prefs: SharedPreferences, key: String, last: Long, now: Long): Boolean {
        if (prefs.getLong("$key.for", -1L) == last && now - prefs.getLong("$key.at", 0L) < RETRY_FAILED_MS) return false
        prefs.edit().putLong("$key.at", now).putLong("$key.for", last).apply()
        return true
    }

    companion object {
        private const val TAG = "TCtvDiag"
        private const val WORK = "tctv-epg-keeper"
        const val STALE_MS = 6 * 3_600_000L
        const val PLAYLIST_STALE_MS = 3 * 3_600_000L
        private const val RETRY_FAILED_MS = 24 * 3_600_000L
        private const val PREFS = "tctv_keeper"

        /** Idempotent. UPDATE carries a changed period over to a box that already has the job. */
        fun schedule(c: Context) = runCatching {
            WorkManager.getInstance(c.applicationContext).enqueueUniquePeriodicWork(
                WORK, ExistingPeriodicWorkPolicy.UPDATE,
                PeriodicWorkRequestBuilder<EpgKeeperWorker>(1, TimeUnit.HOURS)
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                    .build(),
            )
        }
    }
}
