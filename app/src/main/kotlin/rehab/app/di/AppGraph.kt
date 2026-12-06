package rehab.app.di

import android.content.Context
import rehab.app.data.PrefsSettingsRepo
import rehab.app.data.RoomEventLog
import rehab.app.data.RoomStreakRecordRepo
import rehab.app.data.RoomUsageLog
import rehab.app.data.StatsPrefs
import rehab.app.data.TestMarker
import rehab.app.dev.DevClock
import rehab.app.dev.DevNotifier
import rehab.app.dev.DevSession
import rehab.app.service.RehabAccessibilityService
import rehab.domain.model.Event
import rehab.app.data.db.RehabDatabase
import rehab.app.stats.AndroidUsageHistory
import rehab.app.stats.UsageHistory
import rehab.app.service.AndroidRulesNotifier
import rehab.app.service.CaptureCoordinator
import rehab.app.service.DetectionState
import rehab.app.service.PackageManagerVersions
import rehab.app.service.ServiceState
import rehab.app.service.VersionChecker
import rehab.app.time.SystemClock
import rehab.app.ui.Prerequisites
import rehab.domain.degraded.DegradedModeTracker
import rehab.domain.policy.PolicyEngine
import rehab.domain.policy.Schedule
import rehab.domain.policy.SettingsGuard
import rehab.domain.policy.SlidingQuota
import rehab.domain.policy.Streak
import rehab.domain.policy.UnlockPolicy
import rehab.domain.time.Clock
import rehab.domain.usage.UsageTracker
import rehab.rules.DefaultCatalog
import rehab.rules.MessagesMemory
import rehab.rules.ScreenDetector
import rehab.rules.SnapshotBuilder
import java.io.File

class AppGraph(context: Context) {
    // Mode développeur : la session de test décale l'heure de l'app et marque les lignes écrites pendant elle.
    val session = DevSession(context.getSharedPreferences(DevSession.PREFS, Context.MODE_PRIVATE))
    val clock: Clock = DevClock(SystemClock(), session::offsetMillis)
    private val marker = TestMarker { session.isActive() }
    val db = RehabDatabase.create(context)
    val usageLog = RoomUsageLog(db.usageIntervals(), marker)
    val eventLog = RoomEventLog(db.events(), marker = marker)
    /** Premier lancement terminé (`onboarding_done`), lu par `MainActivity`. */
    val uiPrefs = context.getSharedPreferences("rehab_ui", Context.MODE_PRIVATE)
    val streakRecord = RoomStreakRecordRepo(db.streakRecord(), clock)
    val settingsRepo = PrefsSettingsRepo(context.getSharedPreferences("rehab_settings", Context.MODE_PRIVATE))
    // Onglet Stats (v0.4.0) : saisie manuelle « avant Rehab » et lecture de l'historique Android.
    val statsPrefs = StatsPrefs(context.getSharedPreferences("rehab_stats", Context.MODE_PRIVATE))
    val usageHistory: UsageHistory = AndroidUsageHistory(context)

    val schedule = Schedule({ settingsRepo.get().nights }, clock::zone)
    val streak = Streak(schedule, eventLog, streakRecord, session::overrides)
    val unlock = UnlockPolicy(settingsRepo, schedule, eventLog, streak, session::overrides)
    val policy = PolicyEngine(settingsRepo, schedule, SlidingQuota(), unlock, usageLog, session::overrides)
    val settingsGuard = SettingsGuard(settingsRepo, schedule, policy)
    val usageTracker = UsageTracker(usageLog)
    val degraded = DegradedModeTracker()

    val catalog = DefaultCatalog.create()
    val detector = ScreenDetector(catalog)
    // Mémoire des messages (v0.8.0) : confinée au fil "rehab-engine", comme usageTracker.
    val messagesMemory = MessagesMemory(catalog)
    val snapshotBuilder = SnapshotBuilder()
    val capture = CaptureCoordinator(File(context.filesDir, "captures"), clock::zone)
    val detectionState = DetectionState()
    // Voir la doc de ServiceState : évite le bandeau "Rehab est inactif" affiché à tort au tout
    // début du processus, avant la première connexion (ou reconnexion) du service.
    val serviceState = ServiceState(Prerequisites(context).accessibilityEnabled())

    val notifier = AndroidRulesNotifier(context)
    val versionChecker = VersionChecker(PackageManagerVersions(context.packageManager), catalog, degraded, eventLog, notifier, clock)

    val devNotifier = DevNotifier(context)

    init {
        session.addListener { devNotifier.update(session.state()) }
        session.data = object : DevSession.Data {
            override fun deleteTestRows() { db.runInTransaction { usageLog.deleteTest(); eventLog.deleteTest() } }
            override fun countTestRows() = usageLog.countTest() + eventLog.countTest()
            override fun settingsJson() = settingsRepo.rawJson()
            override fun restoreSettings(json: String?) = settingsRepo.restoreRaw(json)
            override fun onboardingDone() = uiPrefs.getBoolean(ONBOARDING_DONE, false)
            override fun restoreOnboarding(done: Boolean) { check(uiPrefs.edit().putBoolean(ONBOARDING_DONE, done).commit()) }
            // `usageTracker` est confiné au fil "rehab-engine" : on y passe quand le service tourne.
            override fun closeOpenUsage(): Boolean =
                RehabAccessibilityService.instance?.runOnEngine { usageTracker.recover() } ?: run { usageTracker.recover(); true }
            override fun logError(message: String) = eventLog.appendUnmarked(Event.Error(clock.now(), message))
        }
    }

    companion object { const val ONBOARDING_DONE = "onboarding_done" }
}
