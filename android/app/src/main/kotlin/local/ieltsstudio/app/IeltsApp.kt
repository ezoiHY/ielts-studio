package local.ieltsstudio.app

import android.app.Application
import android.content.Context
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import local.ieltsstudio.core.Days
import local.ieltsstudio.core.Epoch
import local.ieltsstudio.core.store.StudyStore
import local.ieltsstudio.core.words.TextSource
import local.ieltsstudio.core.words.Words
import java.io.File
import java.io.IOException

class IeltsApp : Application() {
    lateinit var graph: AppGraph
        private set

    override fun onCreate() {
        super.onCreate()
        graph = AppGraph(this)
    }
}

/** App-wide services. The store and word bank open on first use, off the main thread. */
class AppGraph(private val app: Context) {
    val settings = Settings(app)
    val speaker = Speaker(app)

    @Volatile private var opened: StudyStore? = null
    private var wordsLoaded = false

    val store: StudyStore
        get() = opened ?: synchronized(this) { opened ?: open().also { opened = it } }

    private val databaseFile: File get() = app.getDatabasePath("study.db")

    /** Temporary files of a sync in progress. */
    val syncFolder: File get() = File(app.cacheDir, "sync")

    /** How the Mac's sync history names this phone: the name set in system settings, else the model. */
    val deviceName: String by lazy {
        val named = runCatching {
            android.provider.Settings.Global.getString(app.contentResolver, android.provider.Settings.Global.DEVICE_NAME)
        }.getOrNull()
        named?.takeIf { it.isNotBlank() } ?: if (Build.MODEL.startsWith(Build.MANUFACTURER, ignoreCase = true)) Build.MODEL
        else "${Build.MANUFACTURER.replaceFirstChar { it.uppercase() }} ${Build.MODEL}"
    }

    private fun open(): StudyStore {
        if (!wordsLoaded) {
            // The APK bundles the Mac app's WordBank folder as assets (see app/build.gradle.kts).
            Words.load(TextSource { name ->
                runCatching { app.assets.open("$name.tsv").bufferedReader().use { it.readText() } }.getOrDefault("")
            })
            wordsLoaded = true
        }
        val file = databaseFile
        file.parentFile?.mkdirs()
        return StudyStore.open(BundledSQLiteDriver(), file.path)
    }

    /**
     * Puts the merged copy from the Mac in place of the phone's records. The previous database
     * stays next to it as study-before-sync.db, and comes back if the new one does not open.
     */
    fun replaceDatabase(snapshot: File): Unit = synchronized(this) {
        val file = databaseFile
        val backup = File(file.parentFile, "study-before-sync.db")
        opened?.let { store ->
            // Fold the write-ahead log into the file, so the file alone is the whole database.
            runCatching { store.db.execute("PRAGMA wal_checkpoint(TRUNCATE)") }
            store.close()
        }
        opened = null
        backup.delete()
        if (file.exists() && !file.renameTo(backup)) {
            opened = open()
            throw IOException("无法替换手机上的数据库，记录没有改动。")
        }
        sidecars(file).forEach(File::delete)
        try {
            snapshot.copyTo(file, overwrite = true)
            opened = open()
        } catch (e: Exception) {
            file.delete()
            sidecars(file).forEach(File::delete)
            if (backup.exists()) backup.copyTo(file, overwrite = true)
            opened = open()
            throw e
        }
    }

    private fun sidecars(file: File) = listOf("-wal", "-shm", "-journal").map { File(file.path + it) }

    fun asset(name: String): String =
        runCatching { app.assets.open(name).bufferedReader().use { it.readText() } }.getOrDefault("")
}

/** Small preferences, mirroring the Mac app's @AppStorage keys. */
class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    /** Start of the exam day, in seconds since 1970. */
    var examDate: Epoch? by mutableStateOf(prefs.getLong(EXAM, 0L).takeIf { it > 0 }?.toDouble())
        private set

    var autoSpeak: Boolean by mutableStateOf(prefs.getBoolean(SPEAK, true))
        private set

    /** The last sync with the Mac, for the settings page. */
    var lastSync: LastSync? by mutableStateOf(
        prefs.getString(SYNC_MAC, null)?.let { LastSync(prefs.getLong(SYNC_AT, 0L).toDouble(), it, prefs.getString(SYNC_SUMMARY, "") ?: "") }
    )
        private set

    /** The Mac's address from the last sync, to fill in manual entry next time. */
    var syncAddress: String by mutableStateOf(prefs.getString(SYNC_ADDRESS, "") ?: "")
        private set

    fun updateExamDate(value: Epoch?) {
        examDate = value?.let { Days.startOfDay(it) }
        prefs.edit().putLong(EXAM, examDate?.toLong() ?: 0L).apply()
    }

    fun updateAutoSpeak(value: Boolean) {
        autoSpeak = value
        prefs.edit().putBoolean(SPEAK, value).apply()
    }

    fun recordSync(sync: LastSync, address: String) {
        lastSync = sync
        syncAddress = address
        prefs.edit().putLong(SYNC_AT, sync.at.toLong()).putString(SYNC_MAC, sync.mac)
            .putString(SYNC_SUMMARY, sync.summary).putString(SYNC_ADDRESS, address).apply()
    }

    data class LastSync(val at: Epoch, val mac: String, val summary: String)

    private companion object {
        const val EXAM = "examDate"
        const val SPEAK = "wordAutoSpeak"
        const val SYNC_AT = "lastSyncAt"
        const val SYNC_MAC = "lastSyncMac"
        const val SYNC_SUMMARY = "lastSyncSummary"
        const val SYNC_ADDRESS = "syncAddress"
    }
}
