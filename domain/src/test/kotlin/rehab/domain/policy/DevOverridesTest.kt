package rehab.domain.policy

import rehab.domain.fakes.InMemoryEventLog
import rehab.domain.fakes.InMemorySettingsRepo
import rehab.domain.fakes.InMemoryStreakRecordRepo
import rehab.domain.fakes.InMemoryUsageLog
import rehab.domain.model.BlockReason
import rehab.domain.model.Decision
import rehab.domain.model.Event
import rehab.domain.model.NightWindow
import rehab.domain.ports.DevOverrides
import java.time.DayOfWeek
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Conditions de la session de test : suspension, conditions forcées, relapse refusé, record jamais écrit. */
class DevOverridesTest {
    private val zone = ZoneId.of("Europe/Paris")
    private fun at(d: Int, h: Int, min: Int = 0) = ZonedDateTime.of(2026, 9, d, h, min, 0, 0, zone).toInstant()
    private val nights = DayOfWeek.entries.associateWith { NightWindow(LocalTime.of(23, 0), LocalTime.of(7, 30)) }
    private val schedule = Schedule({ nights }, zone)
    private val events = InMemoryEventLog()
    private val settings = InMemorySettingsRepo()
    private val usage = InMemoryUsageLog()
    private val record = InMemoryStreakRecordRepo(at(10, 12))
    private var o = DevOverrides.NONE
    private val streak = Streak(schedule, events, record) { o }
    private val unlock = UnlockPolicy(settings, schedule, events, streak) { o }
    private val engine = PolicyEngine(settings, schedule, SlidingQuota(), unlock, usage) { o }

    @Test fun `sans condition de test rien ne change`() {
        assertEquals(Decision.Allow, engine.evaluate(at(21, 15)))
        assertIs<Decision.Block>(engine.evaluate(at(21, 23, 30)))
    }

    @Test fun `la suspension l emporte sur la nuit reelle et sur les conditions forcees`() {
        o = DevOverrides(sessionOpen = true, suspended = true, forcedNightUntil = at(22, 7), forcedQuotaUntil = at(22, 7))
        assertEquals(Decision.Allow, engine.evaluate(at(21, 23, 30)))
        assertEquals(Decision.Allow, engine.evaluate(at(21, 15)))
    }

    @Test fun `nuit forcee de jour bloque jusqu a sa fin fixee puis cesse`() {
        o = DevOverrides(sessionOpen = true, forcedNightUntil = at(21, 23))
        val d = engine.evaluate(at(21, 15))
        assertIs<Decision.Block>(d)
        assertEquals(BlockReason.Night, d.reason)
        assertEquals(at(21, 23), d.unlockAt)
        assertEquals(at(21, 23), (engine.evaluate(at(21, 16)) as Decision.Block).unlockAt)   // fin fixe, pas glissante
        o = DevOverrides(sessionOpen = true, forcedNightUntil = at(21, 16))
        assertEquals(Decision.Allow, engine.evaluate(at(21, 16, 1)))
    }

    @Test fun `quota force bloque jusqu a sa fin`() {
        o = DevOverrides(sessionOpen = true, forcedQuotaUntil = at(21, 15, 30))
        val d = engine.evaluate(at(21, 15))
        assertIs<Decision.Block>(d)
        assertEquals(BlockReason.Quota, d.reason)
        assertEquals(at(21, 15, 30), d.unlockAt)
    }

    @Test fun `un joker de test debloque meme sous condition forcee`() {
        o = DevOverrides(sessionOpen = true, forcedQuotaUntil = at(21, 15, 30))
        unlock.commit(at(21, 15))
        assertEquals(Decision.Allow, engine.evaluate(at(21, 15, 2)))
    }

    @Test fun `jokers epuises forces prevoient un relapse`() {
        o = DevOverrides(sessionOpen = true, forceJokersExhausted = true)
        assertIs<PressOutcome.Relapse>(unlock.preview(at(21, 15)))
    }

    @Test fun `la nuit forcee prevoit un relapse meme avec des jokers restants`() {
        o = DevOverrides(sessionOpen = true, forcedNightUntil = at(21, 23))
        assertIs<PressOutcome.Relapse>(unlock.preview(at(21, 15)))
    }

    @Test fun `un relapse est refuse pendant une session et n ecrit rien`() {
        o = DevOverrides(sessionOpen = true, forceJokersExhausted = true)
        assertFailsWith<UnlockPolicy.RelapseRefusedException> { unlock.commit(at(21, 15)) }
        assertTrue(events.all().none { it is Event.Relapse })
    }

    @Test fun `hors session un relapse reste possible`() {
        o = DevOverrides.NONE
        unlock.commit(at(21, 10)); unlock.commit(at(21, 12))
        assertIs<Event.Relapse>(unlock.commit(at(21, 15)))
    }

    @Test fun `le record n est jamais ecrit pendant une session meme avec l heure avancee`() {
        o = DevOverrides(sessionOpen = true)
        val s = streak.summary(at(21, 18))               // 12 jours, record persisté à 0
        assertEquals(12, s.best)
        assertEquals(0, record.bestDays())
        assertEquals(12, streak.recordAndGetBest(at(21, 18)))
        assertEquals(0, record.bestDays())
    }

    @Test fun `hors session le record est ecrit comme avant`() {
        streak.summary(at(21, 18))
        assertEquals(12, record.bestDays())
    }

    @Test fun `hors record force masque le record en cours`() {
        assertTrue(streak.summary(at(21, 18)).inRecord)
        o = DevOverrides(sessionOpen = true, forceNotRecord = true)
        assertFalse(streak.summary(at(21, 18)).inRecord)
    }

    @Test fun `un appui affiche comme joker ne devient jamais un relapse`() {
        unlock.commit(at(21, 10)); unlock.commit(at(21, 12))            // jokers épuisés depuis l'affichage
        assertFailsWith<UnlockPolicy.OutcomeChangedException> { unlock.commit(at(21, 15), ActiveUnlock.Kind.Joker) }
        assertTrue(events.all().none { it is Event.Relapse })
    }

    @Test fun `un appui affiche comme joker devient un joker`() {
        assertIs<Event.Joker>(unlock.commit(at(21, 15), ActiveUnlock.Kind.Joker))
    }
}
