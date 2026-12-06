package rehab.app.ui

import rehab.app.dev.DevSession
import rehab.app.service.RehabAccessibilityService
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import rehab.app.di.AppGraph
import rehab.app.service.AppStatus
import rehab.app.service.LastDetection
import rehab.app.stats.Granularity
import rehab.app.stats.StatsApps
import rehab.app.stats.StatsMath
import rehab.app.stats.UsageBucket
import rehab.domain.model.Settings
import rehab.domain.model.UsageInterval
import rehab.domain.policy.GuardResult
import rehab.domain.policy.StreakSummary
import java.io.File
import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

data class HomeUiState(
    val loaded: Boolean = false,
    val pill: Pill = Pill("…", PillTone.Muted),
    val alerts: List<HomeAlert> = emptyList(),
    val streak: StreakSummary = StreakSummary(0, 0, 0),
    val statusLine: String? = null,
    val jokersLeft: Int = 0,
    val jokersPerDay: Int = 0,
    val gauges: List<Gauge> = emptyList(),
    val night: NightLine = NightLine("Prochaine nuit", "—"),
    val serviceConnected: Boolean = false,
    val decisionSummary: String = "—",
    val nowMillis: Long = 0,
)

/** Une capture de structure sur disque (écran Debug), avec son nom et sa taille déjà prêts pour l'affichage. */
data class CaptureFile(val file: File, val name: String, val sizeBytes: Long)

enum class Tab(val label: String) { Accueil("Accueil"), Reglages("Réglages"), Journal("Journal"), Stats("Stats"), Debug("Debug") }

/**
 * Le pipeline de détection (`RehabAccessibilityService`) confine `graph.usageTracker`,
 * `graph.degraded` et `graph.versionChecker.checkAll()` à son thread "rehab-engine" : ce sont des
 * classes sans synchronisation, correctes uniquement parce qu'un seul thread les touche. Ce
 * ViewModel ne les appelle donc jamais directement. Il ne lit que des vues publiées en
 * `StateFlow` par ce thread — `serviceState.connected`, `detectionState.last`
 * (calculé sur le thread moteur), et `versionChecker.statuses` (dernier résultat
 * de `checkAll()`, également publié par le thread moteur) — `StateFlow.value` étant sûr à lire
 * depuis n'importe quel thread. Les accès base de données (streak, quota, settings) passent par
 * `Dispatchers.IO` car les adaptateurs Room sont bloquants et la base est ouverte sans
 * `allowMainThreadQueries`.
 *
 * Le rafraîchissement périodique n'est pas déclenché ici : une boucle `while(true)` dans
 * `init` tournerait tant que le `ViewModel` existe, y compris écran éteint ou app en arrière-plan
 * (une lecture Room par seconde en continu). C'est l'UI (voir `RehabApp` dans `MainActivity.kt`)
 * qui pilote l'appel à [refreshNow] sur un `repeatOnLifecycle(STARTED)`, donc uniquement quand
 * l'écran Accueil est visible.
 */
class RehabViewModel(private val graph: AppGraph) : ViewModel() {
    private val _home = MutableStateFlow(HomeUiState())
    val home: StateFlow<HomeUiState> = _home

    /** « Fermer » du bandeau : ferme la session de test comme la commande, au nom de Maxime. */
    fun closeTestSession() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { graph.session.close(DevSession.Closure.USER) }
            RehabAccessibilityService.instance?.reevaluate()
            refreshNow()
        }
    }

    fun refreshNow() { viewModelScope.launch { _home.value = withContext(Dispatchers.IO) { compute() } } }

    /** État initial de l'écran Réglages : réglages courants + verrous actifs, calculés hors thread principal. */
    data class SettingsScreenState(
        val settings: Settings,
        val zone: ZoneId,
        val locks: SettingsLocks,
    )

    /**
     * Verrous d'édition (nuit active, quota en cours), séparés des réglages pour pouvoir être
     * rafraîchis périodiquement pendant que l'écran Réglages est ouvert sans jamais toucher à la
     * saisie en cours de l'utilisateur (voir [loadLocks] et son usage dans `SettingsScreen`).
     */
    data class SettingsLocks(
        val now: Instant,
        val lockedNightRow: DayOfWeek?,
        val lockedNightEnd: Instant?,
        val quotaUnlockAt: Instant?,
        val lockedWindows: Set<Duration>,
    )

    suspend fun loadSettingsScreen(): SettingsScreenState = withContext(Dispatchers.IO) {
        SettingsScreenState(
            settings = graph.settingsRepo.get(),
            zone = graph.clock.zone(),
            locks = currentLocks(),
        )
    }

    /**
     * Recalcule uniquement les verrous, avec un `now` frais. À appeler périodiquement pendant que
     * l'écran Réglages est visible : contrairement à [loadSettingsScreen], ne touche jamais aux
     * réglages affichés, donc ne peut pas écraser une saisie en cours.
     */
    suspend fun loadLocks(): SettingsLocks = withContext(Dispatchers.IO) { currentLocks() }

    private fun currentLocks(): SettingsLocks {
        val now = graph.clock.now()
        val activeNight = graph.schedule.activeNight(now)
        val status = graph.policy.quotaStatus(now)
        return SettingsLocks(
            now = now,
            lockedNightRow = activeNight?.row?.dayOfWeek,
            lockedNightEnd = activeNight?.end,
            quotaUnlockAt = status.unlockAt,
            // Même règle que SettingsGuard.checkQuota : seules les fenêtres en dépassement sont figées.
            lockedWindows = status.perWindow.filter { it.exceeded }.map { it.window.duration }.toSet(),
        )
    }

    /** Valide puis, si accepté, persiste les réglages proposés. Le `current` implicite de `SettingsGuard` reste les réglages persistés. */
    suspend fun saveSettings(proposed: Settings): GuardResult = withContext(Dispatchers.IO) {
        val result = graph.settingsGuard.validate(proposed, graph.clock.now())
        if (result is GuardResult.Accepted) graph.settingsRepo.set(proposed)
        result
    }

    suspend fun loadJournal(): List<JournalDay> = withContext(Dispatchers.IO) {
        val now = graph.clock.now()
        val from = now.minus(Duration.ofDays(30))
        val testEvents = graph.eventLog.testKeys()
        val testUsage = graph.usageLog.testIds()
        val rows = JournalText.rows(
            graph.eventLog.since(from), graph.usageLog.intervalsSince(from),
            graph.settingsRepo.get().jokersPerDay, graph.schedule::dayOf, now, graph.clock.zone(),
            isTestEvent = { graph.eventLog.keyOf(it) in testEvents },
            isTestUsage = { it.id in testUsage },
        )
        JournalText.days(rows, graph.schedule::dayOf, graph.schedule.dayOf(now))
    }

    // ---- écran Stats (v0.4.0) ----

    data class StatsUiState(val hasPermission: Boolean, val apps: List<StatCard>, val total: StatCard)

    /** Valeur « avant Rehab » d'une app (écran Réglages) : saisie manuelle + moyenne Android sur les 28 jours précédant l'installation. */
    data class StatsBeforeRow(val manual: Duration?, val android: Duration?)

    private fun UsageInterval.toBucket(now: Instant): UsageBucket {
        val effectiveEnd = if (open) now else end
        return UsageBucket(start, effectiveEnd, Duration.between(start, effectiveEnd).coerceAtLeast(Duration.ZERO))
    }

    /**
     * Buckets Android de [pkg] sur [from]..[to], à la granularité [granularity], `null` sans permission.
     * Fix round 1 (revue v0.4.0) : les buckets bruts d'`UsageStatsManager` peuvent chevaucher ou
     * déborder la fenêtre — toujours passés par `StatsMath.prepare` (dédoublonnage + rognage).
     */
    private fun androidBuckets(pkg: String, from: Instant, to: Instant, granularity: Granularity, hasPermission: Boolean): List<UsageBucket>? =
        if (hasPermission) StatsMath.prepare(graph.usageHistory.query(pkg, from, to, granularity), from, to) else null

    /**
     * Moyenne Android sur les 28 jours précédant [installedAt]. La période commence au plus ancien bucket
     * retourné : Android ne garde que quelques semaines d'historique hebdomadaire, et
     * diviser par 28 jours dont une partie n'existe plus sous-estimerait la moyenne.
     */
    private fun androidBefore(pkg: String, installedAt: Instant, hasPermission: Boolean): Duration? {
        val buckets = androidBuckets(pkg, installedAt.minus(Duration.ofDays(28)), installedAt, Granularity.Weekly, hasPermission)
        val coveredFrom = buckets?.minOfOrNull { it.start } ?: return null
        return StatsMath.averagePerDay(buckets, coveredFrom, installedAt)
    }

    /**
     * Construit l'état de l'écran Stats : « avant » = 28 jours précédant
     * l'installation (historique Android, granularité hebdomadaire, ou saisie manuelle),
     * « maintenant » = 7 derniers jours, bornés à l'installation (historique Android, granularité
     * journalière, app entière), « dont … » = mesure Rehab sur exactement la même période : le total
     * et sa part suivie partagent un dénominateur. Toute la lecture (Room, `UsageStatsManager`) est
     * ici, hors thread principal.
     */
    suspend fun loadStats(): StatsUiState = withContext(Dispatchers.IO) {
        val now = graph.clock.now()
        val installedAt = graph.streakRecord.installedAt()
        val hasPermission = graph.usageHistory.hasPermission()
        val nowFrom = maxOf(now.minus(Duration.ofDays(7)), installedAt)
        val rehabIntervals = graph.usageLog.intervalsSince(nowFrom)

        data class Raw(val label: String, val rehabLabel: String, val before: Duration?, val beforeSource: String?, val now: Duration?, val rehab: Duration)

        val raws = StatsApps.all.map { app ->
            val manual = graph.statsPrefs.get(app.packageName)?.let { Duration.ofMinutes(it.toLong()) }
            val androidBefore = androidBefore(app.packageName, installedAt, hasPermission)
            val androidNow = androidBuckets(app.packageName, nowFrom, now, Granularity.Daily, hasPermission)
                ?.let { StatsMath.averagePerDay(it, nowFrom, now) }
            val before = StatsMath.effectiveBefore(manual, androidBefore)
            val beforeSource = if (manual != null) "saisi" else if (androidBefore != null) "Android" else null
            val rehabBuckets = StatsMath.prepare(rehabIntervals.filter { it.target in app.targets }.map { it.toBucket(now) }, nowFrom, now)
            val rehabAvg = StatsMath.averagePerDay(rehabBuckets, nowFrom, now) ?: Duration.ZERO
            Raw(app.label, app.rehabLabel, before, beforeSource, androidNow, rehabAvg)
        }

        val cards = raws.map { StatsText.card(it.label, it.rehabLabel, it.before, it.beforeSource, it.now, it.rehab, hasPermission) }
        fun sumOrNull(values: List<Duration?>): Duration? =
            if (values.all { it != null }) values.filterNotNull().fold(Duration.ZERO, Duration::plus) else null
        val totalBefore = sumOrNull(raws.map { it.before })
        val totalNow = sumOrNull(raws.map { it.now })
        val totalRehab = raws.fold(Duration.ZERO) { acc, r -> acc + r.rehab }
        val total = StatsText.card("Total", "Dont suivi par Rehab", totalBefore, null, totalNow, totalRehab, hasPermission)

        StatsUiState(hasPermission, cards, total)
    }

    /** État initial de la section « Avant Rehab » des Réglages (v0.4.0) : saisie manuelle + valeur Android par app. */
    suspend fun loadStatsBefore(): Map<String, StatsBeforeRow> = withContext(Dispatchers.IO) {
        val installedAt = graph.streakRecord.installedAt()
        val hasPermission = graph.usageHistory.hasPermission()
        StatsApps.all.associate { app ->
            val manual = graph.statsPrefs.get(app.packageName)?.let { Duration.ofMinutes(it.toLong()) }
            app.packageName to StatsBeforeRow(manual, androidBefore(app.packageName, installedAt, hasPermission))
        }
    }

    /** Aucun verrou : ce réglage ne desserre rien (ne desserre aucun verrou). `null` = revenir à la valeur Android. */
    suspend fun saveStatsBefore(packageName: String, minutesPerDay: Int?) = withContext(Dispatchers.IO) {
        graph.statsPrefs.set(packageName, minutesPerDay)
    }

    // ---- écran Debug ----

    /** Contrôle des fuites (v0.7.0) : aujourd'hui depuis minuit, temps Android vs temps compté par Rehab, par app. */
    suspend fun loadLeaks(): LeaksUiState = withContext(Dispatchers.IO) {
        val now = graph.clock.now()
        val zone = graph.clock.zone()
        val from = now.atZone(zone).toLocalDate().atStartOfDay(zone).toInstant()
        val hasPermission = graph.usageHistory.hasPermission()
        val intervals = graph.usageLog.intervalsSince(from)
        LeaksUiState(hasPermission, StatsApps.all.map { app ->
            val android = androidBuckets(app.packageName, from, now, Granularity.Daily, hasPermission)
                ?.let { StatsMath.total(StatsMath.prepare(it, from, now)) }
            val rehab = StatsMath.total(StatsMath.prepare(intervals.filter { it.target in app.targets }.map { it.toBucket(now) }, from, now))
            LeakRow(app.label, android, rehab)
        })
    }

    // `graph` reste privé : l'écran Debug ne reçoit que ce ViewModel et ces expositions dédiées,
    // jamais `graph` lui-même (voir le commentaire de tête sur le confinement au thread
    // "rehab-engine"). `detectionLast`/`capturePendingAt`/`captureLastFile` sont des StateFlow
    // publiés par ce thread ou par `CaptureCoordinator` (simple état en mémoire, pas Room) :
    // sûrs à lire depuis le thread principal via `.collectAsState()`.
    val detectionLast: StateFlow<LastDetection?> get() = graph.detectionState.last
    val capturePendingAt: StateFlow<Long?> get() = graph.capture.pendingAt
    val captureLastFile: StateFlow<File?> get() = graph.capture.lastFile

    fun zone(): ZoneId = graph.clock.zone()

    /** Demande une capture de structure dans [delayMillis] ms, sur l'horloge du graphe (jamais `System.currentTimeMillis()`). */
    fun requestCapture(delayMillis: Long) { graph.capture.request(delayMillis, graph.clock.now().toEpochMilli()) }

    /** Liste les captures enregistrées sur disque : I/O fichier, donc hors thread principal. */
    suspend fun captures(): List<CaptureFile> = withContext(Dispatchers.IO) {
        graph.capture.list().map { CaptureFile(it, it.name, it.length()) }
    }

    /**
     * Dernier résultat de `versionChecker.checkAll()` (écran d'onboarding). `checkAll()` lui-même
     * n'est appelé que par le thread "rehab-engine" (voir `onServiceConnected`) ; ce ViewModel se
     * contente de lire `.value`, publié à chaque connexion du service. Liste vide tant que le
     * service d'accessibilité n'a jamais tourné (avant le tout premier `onServiceConnected`) :
     * l'onboarding n'affiche alors aucune ligne Instagram/X, ce qui est attendu — ces lignes
     * n'apparaissent qu'après une première connexion du service.
     */
    val appStatuses: StateFlow<List<AppStatus>> get() = graph.versionChecker.statuses

    private fun compute(): HomeUiState {
        val now = graph.clock.now()
        val zone = graph.clock.zone()
        val settings = graph.settingsRepo.get()
        val decision = graph.policy.evaluate(now)
        val unlock = graph.unlock.activeUnlock(now)
        val serviceConnected = graph.serviceState.connected.value
        val quota = graph.policy.quotaStatus(now)
        val alerts = buildList {
            // Session de test (mode développeur) : en tête, du même composant que les alertes.
            graph.session.state()?.let { add(HomeAlert(DevText.banner(it), AlertAction.CloseTestSession)) }
            if (!serviceConnected) add(HomeText.serviceAlert())
            graph.versionChecker.statuses.value.forEach { s ->
                if (!s.installed) add(HomeText.notInstalledAlert(s.packageName))
                else if (!s.inRange) add(HomeText.outOfRangeAlert(s.packageName, s.version))
            }
        }
        return HomeUiState(
            loaded = true,
            pill = HomeText.pill(serviceConnected, decision, unlock, zone),
            alerts = alerts,
            streak = graph.streak.summary(now),
            statusLine = HomeText.statusLine(decision, unlock, now, zone),
            jokersLeft = (settings.jokersPerDay - graph.unlock.jokersUsed(graph.schedule.dayOf(now))).coerceAtLeast(0),
            jokersPerDay = settings.jokersPerDay,
            gauges = quota.perWindow.map(HomeText::gauge),
            night = HomeText.night(graph.schedule.nextNight(now), now, zone),
            serviceConnected = serviceConnected,
            decisionSummary = DebugText.decision(decision, unlock, quota.perWindow, zone),
            nowMillis = now.toEpochMilli(),
        )
    }
}
