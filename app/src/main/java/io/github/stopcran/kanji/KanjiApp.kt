package io.github.stopcran.kanji

import android.app.Application
import android.content.Context
import androidx.room.Room
import io.github.stopcran.kanji.data.AppDatabase
import io.github.stopcran.kanji.data.ContentSync
import io.github.stopcran.kanji.data.MIGRATION_1_2
import io.github.stopcran.kanji.data.MIGRATION_2_3
import io.github.stopcran.kanji.data.MIGRATION_3_4
import io.github.stopcran.kanji.data.MIGRATION_4_5
import io.github.stopcran.kanji.data.MIGRATION_5_6
import io.github.stopcran.kanji.data.MIGRATION_6_7
import io.github.stopcran.kanji.data.MIGRATION_7_8
import io.github.stopcran.kanji.data.MIGRATION_8_9
import io.github.stopcran.kanji.data.MIGRATION_9_10
import io.github.stopcran.kanji.data.MIGRATION_10_11
import io.github.stopcran.kanji.data.MIGRATION_11_12
import io.github.stopcran.kanji.data.MIGRATION_12_13
import io.github.stopcran.kanji.data.MIGRATION_13_14
import io.github.stopcran.kanji.data.MIGRATION_14_15
import io.github.stopcran.kanji.data.MIGRATION_15_16
import io.github.stopcran.kanji.data.MIGRATION_16_17
import io.github.stopcran.kanji.data.MIGRATION_17_18
import io.github.stopcran.kanji.data.MIGRATION_18_19
import io.github.stopcran.kanji.data.MIGRATION_19_20
import io.github.stopcran.kanji.data.MIGRATION_20_21
import io.github.stopcran.kanji.data.MIGRATION_21_25
import io.github.stopcran.kanji.data.MIGRATION_22_25
import io.github.stopcran.kanji.data.MIGRATION_23_26
import io.github.stopcran.kanji.data.MIGRATION_24_26
import io.github.stopcran.kanji.data.MIGRATION_25_26
import io.github.stopcran.kanji.data.rebuildGrammarReadiness
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import io.github.stopcran.kanji.data.ReminderWorker
import io.github.stopcran.kanji.data.Settings
import io.github.stopcran.kanji.data.SyncWorker
import io.github.stopcran.kanji.ui.ArtSet
import io.github.stopcran.kanji.ui.StudySessionRegistry
import io.github.stopcran.kanji.ui.StudyWriteCoordinator
import io.github.stopcran.kanji.data.AppLocale

/** What a ViewModel may use; passed in by a factory so ViewModels never reach for the Application. */
class Services(
    val db: AppDatabase,
    val settings: Settings,
    val context: Context,
    /** Scheduling telemetry (#165); tests may pass [io.github.stopcran.kanji.data.NoOpSchedulingEventWriter]. */
    val schedulingEvents: io.github.stopcran.kanji.data.SchedulingEventWriter = io.github.stopcran.kanji.data.RoomSchedulingEventWriter(db),
) {
    val studySessions = StudySessionRegistry()
    internal val kanjiWrites = StudyWriteCoordinator()
    internal val kanaWrites = StudyWriteCoordinator()
    val sessionStore: io.github.stopcran.kanji.data.StudySessionStore = io.github.stopcran.kanji.data.RoomStudySessionStore(db, schedulingEvents)
    /** #165 Phase B shadow evaluator; answers outside the approved source/branch/fingerprint are recorded unverified (`v`). */
    val shadows = io.github.stopcran.kanji.data.ShadowConceptEvaluator(db)
    val reviewStore: io.github.stopcran.kanji.data.ReviewStore = io.github.stopcran.kanji.data.RoomReviewStore(db, schedulingEvents, shadows)
    val counters: io.github.stopcran.kanji.data.CounterRepository = io.github.stopcran.kanji.data.RoomCounterRepository(db, settings, reviewStore)
    val documents: io.github.stopcran.kanji.data.DocumentRepository = io.github.stopcran.kanji.data.RoomDocumentRepository(db)
    val textReading: io.github.stopcran.kanji.data.TextReadingRepository = io.github.stopcran.kanji.data.RoomTextReadingRepository(db, settings)
    val readingQuizzes = io.github.stopcran.kanji.data.ReadingQuizStore(db, textReading, settings, schedulingEvents)
    val listening = io.github.stopcran.kanji.data.ListeningStudy(db, settings, events = schedulingEvents)
    val listeningTasks = io.github.stopcran.kanji.data.ListeningTaskStudy(db, settings, events = schedulingEvents)
    val listeningAssessments = io.github.stopcran.kanji.data.ListeningAssessmentStudy(db, settings, listeningTasks, events = schedulingEvents)
}

class KanjiApp : Application() {
    private var recoveryProcess = false

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        val name = if (android.os.Build.VERSION.SDK_INT >= 28) Application.getProcessName()
        else java.io.File("/proc/self/cmdline").readText().substringBefore('\u0000')
        recoveryProcess = name == "${base.packageName}:crash_recovery"
        if (!recoveryProcess) io.github.stopcran.kanji.data.installCrashHandler(this)
    }

    private val syncScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, error ->
        android.util.Log.e("ContentSync", "Sync owner stopped unexpectedly.", error)
    })
    private val maintenance = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, error ->
        android.util.Log.e("GrammarReadiness", "Readiness rebuild failed; retained milestones remain usable.", error)
    })
    val db: AppDatabase by lazy {
        Room.databaseBuilder(this, AppDatabase::class.java, "kanji.db")
            .openHelperFactory(io.github.stopcran.kanji.data.PreservingSQLiteOpenHelperFactory())
            .addMigrations(
                MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8,
                MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12, MIGRATION_12_13, MIGRATION_13_14, MIGRATION_14_15, MIGRATION_15_16,
                MIGRATION_16_17,
                MIGRATION_17_18,
                MIGRATION_18_19,
                MIGRATION_19_20,
                MIGRATION_20_21,
                MIGRATION_21_25,
                MIGRATION_22_25,
                MIGRATION_23_26,
                MIGRATION_24_26,
                MIGRATION_25_26,
                io.github.stopcran.kanji.data.MIGRATION_26_27,
                io.github.stopcran.kanji.data.MIGRATION_27_28,
                io.github.stopcran.kanji.data.MIGRATION_28_29,
                io.github.stopcran.kanji.data.MIGRATION_29_30,
                io.github.stopcran.kanji.data.MIGRATION_30_31,
                io.github.stopcran.kanji.data.MIGRATION_31_32,
                io.github.stopcran.kanji.data.MIGRATION_32_33,
            )
            .build()
    }
    val settings: Settings by lazy { Settings(this) }
    val contentSync: ContentSync by lazy {
        ContentSync(
            db, settings.sync, selectedSource = { settings.source.value },
            stagingRoot = java.io.File(noBackupFilesDir, "content-staging"),
        )
    }
    internal val syncCoordinator by lazy {
        io.github.stopcran.kanji.data.SyncCoordinator(syncScope, contentSync.activity, reportFailure = { error ->
            android.util.Log.e("ContentSync", "Sync request failed unexpectedly; queue remains available.", error)
        }) { request ->
            when (request.kind) {
                io.github.stopcran.kanji.data.SyncKind.Automatic -> contentSync.syncAutomatically(request.source, settings.syncIntervalHours.value)
                io.github.stopcran.kanji.data.SyncKind.Forced -> contentSync.sync(request.source, force = true)
                io.github.stopcran.kanji.data.SyncKind.Ordinary -> contentSync.sync(request.source)
            }
        }
    }
    private val navigationScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    internal val contentAdmission by lazy { io.github.stopcran.kanji.data.ContentAdmissionStore(db, settings, navigationScope) }
    internal val homeState by lazy {
        io.github.stopcran.kanji.ui.HomeStateProducer(
            io.github.stopcran.kanji.data.RoomHomeRepository(db, settings, contentAdmission), syncCoordinator.activity,
        ).shareInNavigation(navigationScope)
    }
    val services: Services by lazy { Services(db, settings, this) }

    override fun onCreate() {
        super.onCreate()
        if (recoveryProcess) return
        io.github.stopcran.kanji.data.checkDatabaseCompatibility(this)
        val recoveredLanguageSelection = runBlocking { contentSync.recoverCommittedCandidate(settings) }
        ArtSet.choose(settings)
        AppLocale.initialize(this, settings.appLanguage.value, force = recoveredLanguageSelection != null)
        recoveredLanguageSelection?.let { token ->
            runBlocking { contentSync.acknowledgeLanguageSelection(token) }
        }
        maintenance.launch {
            settings.source.collectLatest {
                try {
                    db.rebuildGrammarReadiness(it.id)
                } catch (error: IllegalArgumentException) {
                    android.util.Log.e("GrammarReadiness", "Rebuild failed; retry on sync or source selection.", error)
                } catch (error: android.database.sqlite.SQLiteException) {
                    android.util.Log.e("GrammarReadiness", "Rebuild failed; retry on sync or source selection.", error)
                }
            }
        }
        maintenance.launch {
            try {
                io.github.stopcran.kanji.data.SchedulingEventPruner(db).prune()
            } catch (error: android.database.sqlite.SQLiteException) {
                android.util.Log.w("SchedulingTelemetry", "Pruning failed; retried on the next start.", error)
            }
        }
        maintenance.launch {
            settings.syncIntervalHours.collect { SyncWorker.schedulePeriodic(this@KanjiApp, it) }
        }
        if (settings.reminderEnabled.value) ReminderWorker.schedule(this, settings.reminderHour.value, replace = false)
    }
}
