package rehab.app.dev

import android.content.SharedPreferences
import rehab.domain.ports.DevOverrides
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Session de test du mode développeur : ouverte, renouvelée et fermée par les commandes adb ([DevCommands]),
 * fermée aussi par Maxime (bandeau, notification) ou à l'expiration.
 *
 * - L'état vit dans ses propres préférences, écrites par `commit()` : il survit à un redémarrage.
 * - La durée de vie suit l'heure réelle ([realNow]), jamais l'heure décalée de l'app.
 * - La fermeture n'efface que des lignes marquées `test` et remet les copies prises à l'ouverture. Elle est faite
 *   d'étapes idempotentes, derrière un marqueur « fermeture en cours » : interrompue, elle reprend au démarrage.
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
        /** Remet [json] (`null` : aucun réglage enregistré). Lève si [json] ne se décode pas : rien n'est alors touché. */
        fun restoreSettings(json: String?)
        fun onboardingDone(): Boolean
        fun restoreOnboarding(done: Boolean)
        /** Ferme l'intervalle d'usage en cours avant la session : l'usage d'avant reste réel. */
        fun closeOpenUsage()
        /** Écrit une erreur réelle (non marquée) au Journal. */
        fun logError(message: String)
    }

    enum class Closure { COMMAND, USER, EXPIRED }

    data class State(
        val project: String,
        val lastRenewMillis: Long,
        val suspended: Boolean = false,
        val forceNight: Boolean = false,
        val forceQuota: Boolean = false,
        val forceJokersExhausted: Boolean = false,
        val forceNotRecord: Boolean = false,
        val offsetMillis: Long = 0,
    ) {
        val expiresAtMillis: Long get() = lastRenewMillis + LIFETIME.toMillis()
        fun overrides() = DevOverrides(true, suspended, forceNight, forceQuota, forceJokersExhausted, forceNotRecord)
    }

    /** Résultat d'une opération sur la session, avec le message lu dans le terminal. */
    data class Outcome(val ok: Boolean, val message: String)

    lateinit var data: Data
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val closer = Executors.newSingleThreadExecutor { r -> Thread(r, "rehab-dev").apply { isDaemon = true } }
    private val expiryScheduled = AtomicBoolean(false)

    /** Prévenu après chaque ouverture, modification ou fermeture (notification, alarme d'expiration). */
    fun addListener(l: () -> Unit) { listeners += l }
    private fun changed() = listeners.forEach { runCatching(it) }

    // ---- lecture ----

    /** Session ouverte et vivante, sinon `null`. Une session expirée n'est plus active : sa fermeture est lancée. */
    fun state(): State? {
        if (!prefs.getBoolean(K_OPEN, false) || prefs.getBoolean(K_CLOSING, false)) return null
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

    /** Vrai si une session ouverte a dépassé sa durée de vie et attend sa fermeture. */
    fun isExpiredPending(): Boolean =
        prefs.getBoolean(K_OPEN, false) && !prefs.getBoolean(K_CLOSING, false) && realNow() >= read().expiresAtMillis

    private fun read() = State(
        project = prefs.getString(K_PROJECT, "") ?: "",
        lastRenewMillis = prefs.getLong(K_RENEW, 0),
        suspended = prefs.getBoolean(K_SUSPENDED, false),
        forceNight = prefs.getBoolean(K_NIGHT, false),
        forceQuota = prefs.getBoolean(K_QUOTA, false),
        forceJokersExhausted = prefs.getBoolean(K_JOKERS, false),
        forceNotRecord = prefs.getBoolean(K_NOT_RECORD, false),
        offsetMillis = prefs.getLong(K_OFFSET, 0),
    )

    private fun write(s: State) = commit(
        prefs.edit()
            .putString(K_PROJECT, s.project).putLong(K_RENEW, s.lastRenewMillis)
            .putBoolean(K_SUSPENDED, s.suspended).putBoolean(K_NIGHT, s.forceNight).putBoolean(K_QUOTA, s.forceQuota)
            .putBoolean(K_JOKERS, s.forceJokersExhausted).putBoolean(K_NOT_RECORD, s.forceNotRecord)
            .putLong(K_OFFSET, s.offsetMillis),
    )

    private fun commit(editor: SharedPreferences.Editor) = check(editor.commit()) { "écriture de la session impossible" }

    // ---- écriture ----

    @Synchronized
    fun open(project: String): Outcome {
        resumeIfNeeded()
        state()?.let { return Outcome(false, "Session déjà ouverte par ${it.project}") }
        if (isExpiredPending()) closeNow(Closure.EXPIRED)
        // Avant tout marquage : l'usage en cours appartient à Maxime.
        data.closeOpenUsage()
        val settings = data.settingsJson()
        commit(
            prefs.edit()
                .putBoolean(K_HAS_SETTINGS, settings != null).putString(K_SETTINGS, settings)
                .putBoolean(K_ONBOARDING, data.onboardingDone())
                .remove(K_LAST_CLOSURE),
        )
        write(State(project, realNow()))
        commit(prefs.edit().putBoolean(K_OPEN, true))
        expiryScheduled.set(false)
        changed()
        return Outcome(true, "Session ouverte · $project")
    }

    /** Prolonge la session de [LIFETIME] (heure réelle). Refusé si Maxime l'a fermée. */
    @Synchronized
    fun renew(): Outcome {
        val s = state() ?: return Outcome(false, refusalWithoutSession())
        write(s.copy(lastRenewMillis = realNow()))
        changed()
        return Outcome(true, "Session renouvelée · ${s.project}")
    }

    /** Modifie la session ouverte (suspension, conditions forcées, décalage) et la renouvelle. */
    @Synchronized
    fun update(change: (State) -> State): Outcome {
        val s = state() ?: return Outcome(false, refusalWithoutSession())
        write(change(s).copy(lastRenewMillis = realNow()))
        changed()
        return Outcome(true, "ok")
    }

    fun refusalWithoutSession(): String =
        if (lastClosure() == Closure.USER) "Session fermée par Maxime" else "Aucune session ouverte"

    @Synchronized
    fun close(closure: Closure): Outcome {
        resumeIfNeeded()
        if (!prefs.getBoolean(K_OPEN, false)) return Outcome(false, refusalWithoutSession())
        val project = read().project
        return if (closeNow(closure)) Outcome(true, "Session fermée · $project")
        else Outcome(false, "Fermeture interrompue : elle reprendra au prochain démarrage")
    }

    @Synchronized
    fun closeIfExpired() {
        expiryScheduled.set(false)
        if (isExpiredPending()) closeNow(Closure.EXPIRED)
    }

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
        if (prefs.getBoolean(K_OPEN, false) && prefs.getBoolean(K_CLOSING, false)) {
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
            // 3. Réglages : une copie absente ou illisible ne touche à rien.
            if (prefs.contains(K_HAS_SETTINGS)) {
                val had = prefs.getBoolean(K_HAS_SETTINGS, false)
                val json = prefs.getString(K_SETTINGS, null)
                if (had && json == null) {
                    data.logError("Réglages d'avant la session introuvables : réglages laissés tels quels")
                } else {
                    runCatching { data.restoreSettings(if (had) json else null) }
                        .onFailure { data.logError("Réglages d'avant la session illisibles : réglages laissés tels quels") }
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
        const val PREFS = "rehab_dev_session"
        private const val K_OPEN = "open"
        private const val K_CLOSING = "closing"
        private const val K_CLOSING_AS = "closing_as"
        private const val K_PROJECT = "project"
        private const val K_RENEW = "last_renew_real"
        private const val K_SUSPENDED = "suspended"
        private const val K_NIGHT = "force_night"
        private const val K_QUOTA = "force_quota"
        private const val K_JOKERS = "force_jokers_exhausted"
        private const val K_NOT_RECORD = "force_not_record"
        private const val K_OFFSET = "offset_millis"
        private const val K_HAS_SETTINGS = "backup_has_settings"
        private const val K_SETTINGS = "backup_settings"
        private const val K_ONBOARDING = "backup_onboarding_done"
        private const val K_LAST_CLOSURE = "last_closure"
    }
}
