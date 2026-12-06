package rehab.app.dev

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class DevSessionTest {
    private var real = 1_000_000L
    private lateinit var session: DevSession
    private val data = FakeData()

    class FakeData : DevSession.Data {
        var testRows = 0
        var settings: String? = """{"a":1}"""
        var onboarding = true
        var closedUsage = 0
        var failDelete = 0
        var failRestore = false
        var failWrite = false
        var usageClosable = true
        val errors = mutableListOf<String>()
        override fun deleteTestRows() { if (failDelete > 0) { failDelete--; error("disque plein") }; testRows = 0 }
        override fun countTestRows() = testRows
        override fun settingsJson() = settings
        override fun restoreSettings(json: String?) {
            if (failRestore) throw IllegalArgumentException("illisible")
            if (failWrite) error("disque plein")
            settings = json
        }
        override fun onboardingDone() = onboarding
        override fun restoreOnboarding(done: Boolean) { onboarding = done }
        override fun closeOpenUsage(): Boolean { closedUsage++; return usageClosable }
        override fun logError(message: String) { errors += message }
    }

    @Before fun setUp() {
        val prefs = ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("t", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        session = DevSession(prefs) { real }.also { it.data = data }
    }

    @Test fun openMarksAndRefusesASecondSession() {
        assertTrue(session.open("Verso").ok)
        assertEquals(1, data.closedUsage)
        assertTrue(session.overrides().sessionOpen)
        assertEquals(DevSession.Outcome(false, "Session déjà ouverte par Verso"), session.open("Rehab"))
    }

    @Test fun expiresAfter15MinutesWithoutRenewal() {
        session.open("Verso")
        real += 14 * 60_000
        assertTrue(session.renew().ok)
        real += 14 * 60_000
        assertTrue(session.isActive())
        real += 60_000
        assertFalse(session.isActive())
        assertFalse(session.overrides().sessionOpen)
        session.closeIfExpired()
        assertEquals(DevSession.Closure.EXPIRED, session.lastClosure())
        assertEquals("Aucune session ouverte", session.renew().message)
    }

    @Test fun closeRestoresEverythingAndRemovesTestRows() {
        session.open("Rehab")
        data.testRows = 5; data.settings = """{"b":2}"""; data.onboarding = false
        session.update { it.copy(suspended = true, offsetMillis = 3 * 86_400_000L) }
        assertEquals(3 * 86_400_000L, session.offsetMillis())
        assertTrue(session.close(DevSession.Closure.COMMAND).ok)
        assertEquals(0, data.testRows)
        assertEquals("""{"a":1}""", data.settings)
        assertTrue(data.onboarding)
        assertEquals(0, session.offsetMillis())
        assertFalse(session.overrides().suspended)
    }

    @Test fun closedByMaximeRefusesTheNextRenewal() {
        session.open("Verso")
        session.close(DevSession.Closure.USER)
        assertEquals(DevSession.Outcome(false, "Session fermée par Maxime"), session.renew())
        assertTrue(session.open("Verso").ok)   // seule une nouvelle ouverture explicite efface le refus
    }

    @Test fun interruptedClosureResumesAtStartup() {
        session.open("Verso")
        data.testRows = 3; data.failDelete = 1
        assertFalse(session.close(DevSession.Closure.COMMAND).ok)
        assertFalse(session.isActive())                         // plus de marquage pendant la reprise
        assertEquals(3, data.testRows)
        assertTrue(data.errors.single().startsWith("Fermeture de la session interrompue"))
        session.recoverAtStartup()
        assertEquals(0, data.testRows)
        assertEquals(DevSession.Closure.COMMAND, session.lastClosure())
    }

    @Test fun unreadableSettingsBackupLeavesSettingsUntouched() {
        session.open("Verso")
        data.settings = """{"b":2}"""; data.failRestore = true
        assertTrue(session.close(DevSession.Closure.COMMAND).ok)
        assertEquals("""{"b":2}""", data.settings)
        assertEquals(listOf("Réglages d'avant la session illisibles : réglages laissés tels quels"), data.errors)
    }

    @Test fun noSettingsBeforeTheSessionRestoresDefaults() {
        data.settings = null
        session.open("Verso")
        data.settings = """{"b":2}"""
        session.close(DevSession.Closure.COMMAND)
        assertNull(data.settings)
    }

    @Test fun orphanTestRowsAreRemovedAtStartupWithoutSession() {
        data.testRows = 2
        session.recoverAtStartup()
        assertEquals(0, data.testRows)
    }

    @Test fun expiredWhileStoppedIsClosedAtStartup() {
        session.open("Verso")
        data.testRows = 4
        real += 16 * 60_000
        session.recoverAtStartup()
        assertEquals(0, data.testRows)
        assertEquals(DevSession.Closure.EXPIRED, session.lastClosure())
    }

    @Test fun settingsWriteFailureKeepsTheClosurePendingAndTheBackup() {
        session.open("Verso")
        data.settings = """{"b":2}"""; data.failWrite = true
        assertFalse(session.close(DevSession.Closure.COMMAND).ok)
        assertTrue(session.closingPending())
        assertEquals("Fermeture de la session en cours", session.renew().message)
        data.failWrite = false
        assertTrue(session.close(DevSession.Closure.COMMAND).ok)          // « close » relance la reprise
        assertEquals("""{"a":1}""", data.settings)
    }

    @Test fun interruptedClosureIsRetriedWhileTheProcessRuns() {
        session.open("Verso")
        data.testRows = 3; data.failDelete = 1
        session.close(DevSession.Closure.USER)
        real += 61_000
        assertNull(session.state())                                       // relance en arrière-plan
        Thread.sleep(300)
        assertEquals(0, data.testRows)
        assertEquals(DevSession.Closure.USER, session.lastClosure())
    }

    @Test fun openingFailsCleanlyWhenTheEngineDoesNotAnswer() {
        data.usageClosable = false
        assertFalse(session.open("Verso").ok)
        assertFalse(session.isActive())
        assertFalse(session.closingPending())
    }

    @Test fun commandsCannotWriteOnceTheSessionIsClosed() {
        session.open("Verso")
        session.close(DevSession.Closure.USER)
        var ran = false
        assertNull(session.withActive { ran = true })
        assertFalse(ran)
    }
}
