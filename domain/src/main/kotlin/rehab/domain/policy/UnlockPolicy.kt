package rehab.domain.policy

import rehab.domain.model.Event
import rehab.domain.model.Settings
import rehab.domain.ports.DevOverrides
import rehab.domain.ports.EventLog
import rehab.domain.ports.SettingsRepo
import java.time.Instant
import java.time.LocalDate

sealed interface PressOutcome {
    data class Joker(val remainingAfter: Int) : PressOutcome
    data class Relapse(val streakLost: Int) : PressOutcome
}

/** Déblocage en cours (joker ou relapse), avec son échéance. */
data class ActiveUnlock(val kind: Kind, val until: Instant) {
    enum class Kind { Joker, Relapse }
}

class UnlockPolicy(
    private val settings: SettingsRepo,
    private val schedule: Schedule,
    private val events: EventLog,
    private val streak: Streak,
    private val overrides: () -> DevOverrides = { DevOverrides.NONE },
) {
    fun activeUnlock(now: Instant): ActiveUnlock? {
        val s = settings.get()
        val horizon = now.minus(maxOf(s.jokerDuration, s.relapseDuration))
        return events.since(horizon)
            .mapNotNull {
                when (it) {
                    is Event.Joker -> ActiveUnlock(ActiveUnlock.Kind.Joker, it.unlockUntil)
                    is Event.Relapse -> ActiveUnlock(ActiveUnlock.Kind.Relapse, it.unlockUntil)
                    else -> null
                }
            }
            .filter { it.until > now }
            .maxByOrNull { it.until }
    }

    fun activeUnlockUntil(now: Instant): Instant? = activeUnlock(now)?.until

    fun jokersUsed(day: LocalDate): Int =
        events.since(schedule.dayStart(day)).filterIsInstance<Event.Joker>().count { schedule.dayOf(it.at) == day }

    fun preview(now: Instant): PressOutcome = outcome(now, settings.get())

    /** Un relapse est refusé tant qu'une session de test est ouverte : la série réelle n'est jamais en jeu. */
    class RelapseRefusedException : IllegalStateException("Relapse impossible pendant une session de test")

    /**
     * Le résultat de l'appui a changé entre l'affichage et la fin de l'appui (fin d'une session de test, lever, joker
     * pris ailleurs) : rien n'est écrit. Un appui affiché comme joker ne devient jamais un relapse.
     */
    class OutcomeChangedException : IllegalStateException("Le résultat de l'appui a changé depuis son affichage")

    /** [expected] : le résultat affiché à l'écran pendant l'appui ; `null` : aucun contrôle. */
    fun commit(now: Instant, expected: ActiveUnlock.Kind? = null): Event {
        val s = settings.get()
        val outcome = outcome(now, s)
        val kind = if (outcome is PressOutcome.Joker) ActiveUnlock.Kind.Joker else ActiveUnlock.Kind.Relapse
        if (expected != null && expected != kind) throw OutcomeChangedException()
        val event = when (outcome) {
            is PressOutcome.Joker -> Event.Joker(now, now.plus(s.jokerDuration))
            is PressOutcome.Relapse -> {
                if (overrides().sessionOpen) throw RelapseRefusedException()
                Event.Relapse(now, now.plus(s.relapseDuration))
            }
        }
        events.append(event)
        return event
    }

    private fun outcome(now: Instant, s: Settings): PressOutcome {
        val used = jokersUsed(schedule.dayOf(now))
        val o = overrides()
        val isNight = schedule.activeNight(now) != null || o.nightForcedAt(now)
        return if (!isNight && !o.forceJokersExhausted && used < s.jokersPerDay) PressOutcome.Joker(s.jokersPerDay - used - 1)
        else PressOutcome.Relapse(streak.current(now))
    }
}
