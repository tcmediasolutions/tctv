package tv.own.owntv.features.adbsync

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.koin.core.context.GlobalContext
import tv.own.owntv.core.backup.BackupManager
import tv.own.owntv.core.database.dao.ProfileDao
import java.io.File

/**
 * Copy everything (sources, favorites, settings, profiles) from one TV to another over adb, with nobody
 * touching either remote. Only the shell user (adb) can send these: the receiver requires DUMP.
 *
 *   adb -s LIVING shell am broadcast -n tv.own.owntv/.features.adbsync.AdbSyncReceiver -a tv.own.owntv.SYNC_EXPORT --es password PASS
 *   adb -s LIVING pull /sdcard/Android/data/tv.own.owntv/files/sync/owntv-sync.own
 *   adb -s BED push owntv-sync.own /sdcard/Android/data/tv.own.owntv/files/sync/owntv-sync.own
 *   adb -s BED shell am broadcast -n tv.own.owntv/.features.adbsync.AdbSyncReceiver -a tv.own.owntv.SYNC_IMPORT --es password PASS
 *
 * Each run writes its result to files/sync/status.txt (OK or ERROR ...).
 */
class AdbSyncReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        val dir = File(context.getExternalFilesDir(null), SYNC_DIR).apply { mkdirs() }
        val status = File(dir, STATUS_FILE)
        val password = intent.getStringExtra(EXTRA_PASSWORD)?.takeIf { it.isNotBlank() }
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            val result = runCatching {
                val koin = GlobalContext.get()
                val backup = koin.get<BackupManager>()
                val sections = BackupManager.Section.entries.toSet()
                when (intent.action) {
                    ACTION_EXPORT -> {
                        val ids = koin.get<ProfileDao>().getAllOnce().map { it.id }.toSet()
                        val path = backup.export(dir, sections, password, ids).getOrThrow()
                        val out = File(dir, SYNC_FILE)
                        File(path).copyTo(out, overwrite = true)
                        if (File(path) != out) File(path).delete()
                        out.path
                    }
                    ACTION_IMPORT -> {
                        val file = File(dir, SYNC_FILE)
                        val clashes = backup.sectionsIn(file, password).getOrThrow().clashes
                        val choices = clashes.associate { it.fileProfileId to BackupManager.ProfileRestoreChoice.Replace }
                        backup.import(file, sections, password, deviceSettings = false, profileChoices = choices).getOrThrow()
                        file.path
                    }
                    ACTION_MODE -> {
                        val mode = intent.getStringExtra(EXTRA_MODE) ?: tv.own.owntv.features.watchtogether.WatchTogether.MODE_OFF
                        intent.getStringExtra(tv.own.owntv.features.watchtogether.WatchTogether.KEY_PEERS)?.let { context.getSharedPreferences(tv.own.owntv.features.watchtogether.WatchTogether.PREFS_NAME, 0).edit().putString(tv.own.owntv.features.watchtogether.WatchTogether.KEY_PEERS, it).apply() }
                        kotlinx.coroutines.withContext(Dispatchers.Main) {
                            tv.own.owntv.features.watchtogether.WatchTogether.setMode(context, CoroutineScope(SupervisorJob() + Dispatchers.Default), mode)
                        }
                        mode
                    }
                    else -> error(intent.action.orEmpty())
                }
            }
            status.writeText(result.fold({ "OK $it" }, { "ERROR ${it.javaClass.simpleName}: ${it.message}" }))
            result.exceptionOrNull()?.let { Log.w(TAG, it) }
            pending.finish()
        }
    }

    companion object {
        const val ACTION_EXPORT = "tv.own.owntv.SYNC_EXPORT"
        const val ACTION_IMPORT = "tv.own.owntv.SYNC_IMPORT"
        const val ACTION_MODE = "tv.own.owntv.SYNC_MODE"
        const val EXTRA_MODE = "mode"
        const val EXTRA_PASSWORD = "password"
        const val SYNC_DIR = "sync"
        const val SYNC_FILE = "owntv-sync.own"
        const val STATUS_FILE = "status.txt"
        private const val TAG = "AdbSync"
    }
}
