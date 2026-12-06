package rehab.app.dev

import android.content.SharedPreferences
import rehab.domain.ports.DevOverrides
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Session de test du mode développeur : ouverte, renouvelée et fermée par les commandes adb ([DevCommands]),
 * fermée aussi par Maxime (bandeau, notification) ou à l'expiration.
 *
 * - L'état vit dans ses propres préférences, écrites par `commit()` : il survit à un redémarrage.
 * - La durée de vie suit l'heure réelle ([realNow]), jamais l'heure décalée de l'app.
 * - La fermeture n'efface que des lignes marquées `test` et remet les copies prises à l'ouverture. Elle est faite
 *   d'étapes idempotentes, derrière un marqueur « fermeture en cours » : interrompue, elle est retentée (au plus une
 *   fois par minute tant que l'état est lu, et au démarrage).
 * - Toute écriture pour le compte de la session passe par [withActive], sous le même verrou que la fermeture : une
 *   commande ne peut pas écrire après qu'une fermeture a remis les données.
 */
class DevSession(
    private val prefs: SharedPreferences,
    private val realNow: () -> Long = System::currentTimeMillis,
) {
    /** Ce que la fermeture remet en place. Branché par `AppGraph`, qui possède les données. */
    interface Data {
        fun deleteTestRows()
        fun countTestRows(): Int
        /** Réglages tels qu'enregistrés (JSON brut), `null` s'il n'y en a jamais eu. */
        fun settingsJson(): String?
        /**
         * Remet [json] (`null` : aucun réglage enregistré). Lève [IllegalArgumentException] si [json] ne se décode
         * pas (rien n'est alors touché), toute autre exception si l'écriture échoue.
         */
        fun restoreSettings(json: String?)
        fun onboardingDone(): Boolean
        fun restoreOnboarding(done: Boolean)
        /** Ferme l'intervalle d'usage en cours : l'usage d'avant la session reste réel. Faux si c'est impossible. */
        fun closeOpenUsage(): Boolean
        /** Écrit une erreur réelle (non marquée) au Journal. */
        fun logError(message: String)
    }

    enum class Closure { COMMAND, USER, EXPIRED }

    data class State(
        val project: String,
        val lastRenewMillis: Long,
        val suspended: Boolean = false,
        /** Fin d'une nuit forcée, en heure de l'app ; 0 : pas de nuit forcée. */
        val forcedNightUntilMillis: Long = 0,
        /** Fin d'un quota forcé, en heure de l'app ; 0 : pas de quota forcé. */
        val forcedQuotaUntilMillis: Long = 0,
        val forceJokersExhausted: Boolean = false,
        val forceNotRecord: Boolean = false,
        val offsetMillis: Long = 0,
    ) {
        val expiresAtMillis: Long get() = lastRenewMillis + LIFETIME.toMillis()
        fun overrides() = DevOverrides(
            sessionOpen = true,
            suspended = suspended,
            forcedNightUntil = forcedNightUntilMillis.takeIf { it != 0L }?.let(Instant::ofEpochMilli),
            forcedQuotaUntil = forcedQuotaUntilMillis.takeIf { it != 0L }?.let(Instant::ofEpochMilli),
            forceJokersExhausted = forceJokersExhausted,
            forceNotRecord = forceNotRecord,
        )
    }

    /** Résultat d'une opération sur la session, avec le message lu dans le terminal. */
    data class Outcome(val ok: Boolean, val message: String)

    lateinit var data: Data
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val closer = Executors.newSingleThreadExecutor { r -> Thread(r, "rehab-dev").apply { isDaemon = true } }
    private val expiryScheduled = AtomicBoolean(false)
    private val lastResumeAttempt = AtomicLong(0)

    /** Prévenu après chaque ouverture, modification ou fermeture (notification, alarme, écran de blocage). */
    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }
    private fun changed() = listeners.forEach { runCatching(it) }

    // ---- lecture ----

    /** Session ouverte et vivante, sinon `null`. Une session expirée ou en fermeture n'est plus active. */
    fun state(): State? {
        if (!prefs.getBoolean(K_OPEN, false)) return null
        if (prefs.getBoolean(K_CLOSING, false)) {
            // Fermeture interrompue : retentée en arrière-plan, au plus une fois par minute.
            val now = realNow()
            val last = lastResumeAttempt.get()
            if (now - last >= RESUME_RETRY.toMillis() && lastResumeAttempt.compareAndSet(last, now)) closer.execute { resumeNow() }
            return null
        }
        val s = read()
        if (realNow() >= s.expiresAtMillis) {
            if (expiryScheduled.compareAndSet(false, true)) closer.execute { closeIfExpired() }
            return null
        }
        return s
    }

    fun isActive(): Boolean = state() != null
    fun overrides(): DevOverrides = state()?.overrides() ?: DevOverrides.NONE
    fun offsetMillis(): Long = state()?.offsetMillis ?: 0
    fun lastClosure(): Closure? = prefs.getString(K_LAST_CLOSURE, null)?.let { n -> Closure.entries.firstOrNull { it.name == n } }
    /** Une fermeture a commencé sans aboutir : elle sera retentée. */
    fun closingPending(): Boolean = prefs.getBoolean(K_OPEN, false) && prefs.getBoolean(K_CLOSING, false)

    /** Vrai si une session ouverte a dépassé sa durée de vie et attend sa fermeture. */
    fun isExpiredPending(): Boolean =
        prefs.getBoolean(K_OPEN, false) && !prefs.getBoolean(K_CLOSING, false) && realNow() >= read().expiresAtMillis

    private fun read() = State(
        project = prefs.getString(K_PROJECT, "") ?: "",
        lastRenewMillis = prefs.getLong(K_RENEW, 0),
        suspended = prefs.getBoolean(K_SUSPENDED, false),
        forcedNightUntilMillis = prefs.getLong(K_NIGHT_UNTIL, 0),
        forcedQuotaUntilMillis = prefs.getLong(K_QUOTA_UNTIL, 0),
        forceJokersExhausted = prefs.getBoolean(K_JOKERS, false),
        forceNotRecord = prefs.getBoolean(K_NOT_RECORD, false),
        offsetMillis = prefs.getLong(K_OFFSET, 0),
    )

    private fun write(s: State) = commit(
        prefs.edit()
            .putString(K_PROJECT, s.project).putLong(K_RENEW, s.lastRenewMillis)
            .putBoolean(K_SUSPENDED, s.suspended)
            .putLong(K_NIGHT_UNTIL, s.forcedNightUntilMillis).putLong(K_QUOTA_UNTIL, s.forcedQuotaUntilMillis)
            .putBoolean(K_JOKERS, s.forceJokersExhausted).putBoolean(K_NOT_RECORD, s.forceNotRecord)
            .putLong(K_OFFSET, s.offsetMillis),
    )

    private fun commit(editor: SharedPreferences.Editor) = check(editor.commit()) { "écriture de la session impossible" }

    // ---- écriture ----

    @Synchronized
    fun open(project: String): Outcome {
        resumeIfNeeded()
        if (closingPending()) return Outcome(false, "Fermeture précédente inachevée : elle sera retentée")
        state()?.let { return Outcome(false, "Session déjà ouverte par ${it.project}") }
        if (isExpiredPending()) closeNow(Closure.EXPIRED)
        val settings = data.settingsJson()
        commit(
            prefs.edit()
                .putBoolean(K_HAS_SETTINGS, settings != null).putString(K_SETTINGS, settings)
                .putBoolean(K_ONBOARDING, data.onboardingDone())
                .remove(K_LAST_CLOSURE),
        )
        write(State(project, realNow()))
        // Ouverte avant de fermer l'usage en cours : l'intervalle réel est fermé sans changer son marquage, et tout
        // intervalle ouvert ensuite est marqué.
        commit(prefs.edit().putBoolean(K_OPEN, true))
        expiryScheduled.set(false)
        if (!data.closeOpenUsage()) {
            closeNow(Closure.COMMAND)
            return Outcome(false, "Ouverture impossible : le moteur de Rehab ne répond pas")
        }
        changed()
        return Outcome(true, "Session ouverte · $project")
    }

    /**
     * Exécute [block] pour le compte de la session ouverte, sous le verrou de la fermeture, après l'avoir
     * renouvelée. `null` sans session active : rien n'est exécuté.
     */
    @Synchronized
    fun <T> withActive(block: (State) -> T): T? {
        val s = state() ?: return null
        val renewed = s.copy(lastRenewMillis = realNow())
        write(renewed)
        val result = block(renewed)
        changed()
        return result
    }

    /** Prolonge la session de [LIFETIME] (heure réelle). Refusé si Maxime l'a fermée. */
    fun renew(): Outcome =
        withActive { Outcome(true, "Session renouvelée · ${it.project}") } ?: Outcome(false, refusalWithoutSession())

    /** Modifie la session ouverte (suspension, conditions forcées, décalage) et la renouvelle. */
    fun update(change: (State) -> State): Outcome =
        withActive { s -> write(change(s)); Outcome(true, "ok") } ?: Outcome(false, refusalWithoutSession())

    fun refusalWithoutSession(): String = when {
        closingPending() -> "Fermeture de la session en cours"
        lastClosure() == Closure.USER -> "Session fermée par Maxime"
        else -> "Aucune session ouverte"
    }

    @Synchronized
    fun close(closure: Closure): Outcome {
        if (!prefs.getBoolean(K_OPEN, false)) return Outcome(false, refusalWithoutSession())
        val project = read().project
        val pending = prefs.getString(K_CLOSING_AS, null)?.let { n -> Closure.entries.firstOrNull { it.name == n } }
        return if (closeNow(pending ?: closure)) Outcome(true, "Session fermée · $project")
        else Outcome(false, "Fermeture interrompue : elle sera retentée")
    }

    @Synchronized
    fun closeIfExpired() {
        expiryScheduled.set(false)
        if (isExpiredPending()) closeNow(Closure.EXPIRED)
    }

    @Synchronized
    private fun resumeNow() = resumeIfNeeded()

    /**
     * Au démarrage du processus : reprend une fermeture interrompue, ferme une session expirée entre-temps, et
     * supprime des lignes de test restées orphelines alors qu'aucune session n'est ouverte.
     */
    @Synchronized
    fun recoverAtStartup() {
        resumeIfNeeded()
        if (isExpiredPending()) closeNow(Closure.EXPIRED)
        if (!prefs.getBoolean(K_OPEN, false)) {
            runCatching { if (data.countTestRows() > 0) data.deleteTestRows() }
                .onFailure { e -> runCatching { data.logError("Lignes de test orphelines non supprimées : ${e.message}") } }
        }
        changed()
    }

    private fun resumeIfNeeded() {
        if (closingPending()) {
            val closure = prefs.getString(K_CLOSING_AS, null)?.let { n -> Closure.entries.firstOrNull { it.name == n } }
            closeNow(closure ?: Closure.COMMAND)
        }
    }

    /** Étapes idempotentes ; vrai si tout est remis. Une étape qui échoue laisse le marqueur pour la reprise. */
    private fun closeNow(closure: Closure): Boolean {
        val result = runCatching {
            // 1. Plus aucun marquage ni condition de test : l'app redevient celle de Maxime.
            commit(prefs.edit().putBoolean(K_CLOSING, true).putString(K_CLOSING_AS, closure.name))
            changed()
            // 2. Lignes de la session.
            data.deleteTestRows()
            // 3. Réglages : une copie absente ou illisible ne touche à rien ; un échec d'écriture interrompt la fermeture.
            if (prefs.contains(K_HAS_SETTINGS)) {
                val had = prefs.getBoolean(K_HAS_SETTINGS, false)
                val json = prefs.getString(K_SETTINGS, null)
                if (had && json == null) {
                    data.logError("Réglages d'avant la session introuvables : réglages laissés tels quels")
                } else {
                    try {
                        data.restoreSettings(if (had) json else null)
                    } catch (_: IllegalArgumentException) {
                        data.logError("Réglages d'avant la session illisibles : réglages laissés tels quels")
                    }
                }
            }
            // 4. Premier lancement.
            if (prefs.contains(K_ONBOARDING)) data.restoreOnboarding(prefs.getBoolean(K_ONBOARDING, true))
            // Dernier passage : une ligne marquée juste avant l'étape 1.
            data.deleteTestRows()
            // 5. État effacé.
            commit(prefs.edit().clear().putString(K_LAST_CLOSURE, closure.name))
        }
        result.exceptionOrNull()?.let { e -> runCatching { data.logError("Fermeture de la session interrompue : ${e.message}") } }
        changed()
        return result.isSuccess
    }

    companion object {
        val LIFETIME: Duration = Duration.ofMinutes(15)
        private val RESUME_RETRY: Duration = Duration.ofMinutes(1)
        const val PREFS = "rehab_dev_session"
        private const val K_OPEN = "open"
        private const val K_CLOSING = "closing"
        private const val K_CLOSING_AS = "closing_as"
        private const val K_PROJECT = "project"
        private const val K_RENEW = "last_renew_real"
        private const val K_SUSPENDED = "suspended"
        private const val K_NIGHT_UNTIL = "forced_night_until"
        private const val K_QUOTA_UNTIL = "forced_quota_until"
        private const val K_JOKERS = "force_jokers_exhausted"
        private const val K_NOT_RECORD = "force_not_record"
        private const val K_OFFSET = "offset_millis"
        private const val K_HAS_SETTINGS = "backup_has_settings"
        private const val K_SETTINGS = "backup_settings"
        private const val K_ONBOARDING = "backup_onboarding_done"
        private const val K_LAST_CLOSURE = "last_closure"
    }
}
