package com.yt2txt.app

import android.app.Application
import com.yt2txt.app.asr.ModelAssetManager
import com.yt2txt.app.audio.AudioDecoder
import com.yt2txt.app.data.MediaSourceManager
import com.yt2txt.app.data.TranscriptRepository
import com.yt2txt.app.data.db.AppDatabase
import com.yt2txt.app.gemini.GeminiApiClient
import com.yt2txt.app.gemini.GeminiFreeTierCatalog
import com.yt2txt.app.gemini.GeminiSettingsStore
import com.yt2txt.app.network.AppUpdateManager
import com.yt2txt.app.network.UrlDownloadManager
import com.yt2txt.app.network.YtDlpAdapter
import com.yt2txt.app.worker.JobOrchestrator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async

class Yt2TxtApplication : Application() {

    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    lateinit var database: AppDatabase
        private set
    lateinit var mediaSourceManager: MediaSourceManager
        private set
    lateinit var repository: TranscriptRepository
        private set
    lateinit var modelAssetManager: ModelAssetManager
        private set
    lateinit var audioDecoder: AudioDecoder
        private set
    lateinit var ytDlpAdapter: YtDlpAdapter
        private set
    lateinit var urlDownloadManager: UrlDownloadManager
        private set
    lateinit var appUpdateManager: AppUpdateManager
        private set
    lateinit var geminiSettingsStore: GeminiSettingsStore
        private set
    lateinit var geminiApiClient: GeminiApiClient
        private set
    lateinit var geminiCatalog: GeminiFreeTierCatalog
        private set
    lateinit var jobOrchestrator: JobOrchestrator
        private set

    override fun onCreate() {
        super.onCreate()
        database = AppDatabase.getInstance(this)
        mediaSourceManager = MediaSourceManager(this)
        repository = TranscriptRepository(database, mediaSourceManager)
        modelAssetManager = ModelAssetManager(this)
        audioDecoder = AudioDecoder(this)
        ytDlpAdapter = YtDlpAdapter(this)
        urlDownloadManager = UrlDownloadManager(ytDlpAdapter = ytDlpAdapter)
        appUpdateManager = AppUpdateManager()
        geminiSettingsStore = GeminiSettingsStore(this)
        geminiApiClient = GeminiApiClient()

        val catalogJson = assets.open("gemini_free_tier_catalog.json").bufferedReader(Charsets.UTF_8).use { it.readText() }
        geminiCatalog = GeminiFreeTierCatalog.parse(catalogJson)

        val recovered = appScope.async(Dispatchers.IO) { repository.markInterruptedJobsOnStartup() }
        jobOrchestrator = JobOrchestrator(
            awaitStartup = { recovered.await() },
            context = this,
            appScope = appScope,
            repository = repository,
            mediaSourceManager = mediaSourceManager,
            modelAssetManager = modelAssetManager,
            audioDecoder = audioDecoder,
            urlDownloadManager = urlDownloadManager,
            geminiApiClient = geminiApiClient,
            geminiCatalog = geminiCatalog,
            geminiSettingsStore = geminiSettingsStore
        )
    }
}
