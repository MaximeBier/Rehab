package rehab.domain.ports

import rehab.domain.model.Event
import rehab.domain.model.Settings
import rehab.domain.model.TargetId
import rehab.domain.model.UsageInterval
import java.time.Instant

interface UsageLog {
    fun intervalsSince(from: Instant): List<UsageInterval>
    fun openInterval(): UsageInterval?
    fun open(target: TargetId, start: Instant): UsageInterval
    fun update(interval: UsageInterval)
    fun delete(id: Long)
    fun purgeBefore(instant: Instant)
}

interface EventLog {
    fun append(event: Event)
    fun all(): List<Event>
    /** Événements dont `at >= from`, triés par `at` croissant. */
    fun since(from: Instant): List<Event>
    /** Tous les relapses, triés par `at` croissant. Lu chaque seconde (série) : une implémentation persistante filtre à la source. */
    fun relapses(): List<Event.Relapse> = all().filterIsInstance<Event.Relapse>()
}

interface SettingsRepo {
    fun get(): Settings
    fun set(settings: Settings)
}

interface StreakRecordRepo {
    fun bestDays(): Int
    fun setBestDays(days: Int)
    fun installedAt(): Instant
}

/**
 * Conditions de développement, pilotées par une session de test (mode développeur). Le domaine ne connaît
 * ni la session ni adb : il lit seulement ces drapeaux, relus à chaque calcul.
 *
 * [sessionOpen] : une session de test est ouverte (aucun relapse, record jamais écrit).
 * [suspended] : plus aucun blocage, l'emporte sur tout. Les autres champs forcent une condition : une nuit ou un quota
 * forcés ont une fin fixée au moment du forçage ([forcedNightUntil], [forcedQuotaUntil]), et cessent à cette fin.
 */
data class DevOverrides(
    val sessionOpen: Boolean = false,
    val suspended: Boolean = false,
    val forcedNightUntil: java.time.Instant? = null,
    val forcedQuotaUntil: java.time.Instant? = null,
    val forceJokersExhausted: Boolean = false,
    val forceNotRecord: Boolean = false,
) {
    fun nightForcedAt(now: java.time.Instant): Boolean = forcedNightUntil?.let { now < it } ?: false
    fun quotaForcedAt(now: java.time.Instant): Boolean = forcedQuotaUntil?.let { now < it } ?: false

    companion object {
        val NONE = DevOverrides()
        /** Fin d'une nuit forcée, et d'un quota forcé, à partir de l'instant du calcul. */
        val FORCED_NIGHT_LENGTH: java.time.Duration = java.time.Duration.ofHours(8)
        val FORCED_QUOTA_LENGTH: java.time.Duration = java.time.Duration.ofMinutes(30)
    }
}
