package rehab.app.dev

import android.os.Bundle
import android.os.Process
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import rehab.app.RehabApp
import rehab.app.di.AppGraph
import rehab.domain.model.Decision
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
class DevCommandsTest {
    private lateinit var app: RehabApp
    private lateinit var graph: AppGraph
    private lateinit var commands: DevCommands

    @Before fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        graph = app.graph
        commands = DevCommands(app, graph)
    }

    /** Room refuse le fil principal (base de production, sans allowMainThreadQueries) : chaque test tourne à côté. */
    private fun bg(block: () -> Unit) {
        val error = java.util.concurrent.Executors.newSingleThreadExecutor().submit(java.util.concurrent.Callable { runCatching(block).exceptionOrNull() }).get()
        error?.let { throw it }
    }

    private fun run(c: String, vararg extras: Pair<String, Any>) = commands.run(c, Bundle().apply {
        extras.forEach { (k, v) ->
            when (v) {
                is String -> putString(k, v)
                is Int -> putInt(k, v)
                is Long -> putLong(k, v)
                is Boolean -> putBoolean(k, v)
            }
        }
    })

    @Test fun onlyAdbMayCall() = bg {
        assertTrue(DevProvider.isAdb(Process.SHELL_UID))
        assertTrue(DevProvider.isAdb(Process.ROOT_UID))
        assertFalse(DevProvider.isAdb(Process.myUid()))      // Rehab elle-même
        assertFalse(DevProvider.isAdb(10_234))                // toute autre app
        val provider = DevProvider().apply { attachInfo(app, null) }
        val refused = runCatching { provider.call("help", null, null) }.exceptionOrNull()
        assertTrue(refused is SecurityException)
    }

    @Test fun helpStateExportAndCaptureWorkWithoutSession() = bg {
        assertTrue(run("help").text.contains("content call --uri content://rehab.app.dev"))
        assertTrue(run("state").text.contains("Session : aucune"))
        assertTrue(run("capture").ok)
        val export = run("export")
        assertTrue(export.text, export.ok && export.text.contains("rehab.db") && export.text.contains("settings.json"))
    }

    @Test fun otherCommandsAreRefusedWithoutSessionAndUnknownOnesAlways() = bg {
        val r = run("suspend")
        assertFalse(r.ok)
        assertEquals("Refusé : Aucune session ouverte. Commande « suspend » réservée à une session ouverte", r.text)
        assertFalse(run("frobnicate").ok)
        assertFalse(run("open").ok)                                         // projet manquant
        assertFalse(graph.session.isActive())
    }

    @Test fun sessionSuspendsBlockingAndEverythingIsUndoneAtClose() = bg {
        assertTrue(run("open", "project" to "Verso").ok)
        assertEquals("Refusé : Session déjà ouverte par Verso", run("open", "project" to "Rehab").text)
        assertTrue(run("force", "condition" to "night").ok)
        val forced = graph.policy.evaluate(graph.clock.now()) as Decision.Block
        assertEquals(forced.unlockAt, (graph.policy.evaluate(graph.clock.now().plusSeconds(60)) as Decision.Block).unlockAt)
        assertTrue(run("suspend").ok)
        assertEquals(Decision.Allow, graph.policy.evaluate(graph.clock.now()))
        assertTrue(run("state").text.contains("ouverte · Verso"))
        assertTrue(run("state").text.contains("blocage suspendu"))

        val before = graph.clock.now()
        assertFalse(run("shift", "minutes" to -5L).ok)
        assertTrue(run("shift", "minutes" to 3L * 24 * 60).ok)
        assertTrue(Duration.between(before, graph.clock.now()) >= Duration.ofDays(3))
        assertTrue(run("fill", "minutes" to 10).ok)
        assertTrue(run("settings", "jokers" to 0).ok)
        assertEquals(0, graph.settingsRepo.get().jokersPerDay)
        assertTrue(graph.usageLog.countTest() > 0)

        assertTrue(run("close").ok)
        assertEquals(0, graph.usageLog.countTest() + graph.eventLog.countTest())
        assertEquals(2, graph.settingsRepo.get().jokersPerDay)
        assertTrue(Duration.between(before, graph.clock.now()) < Duration.ofMinutes(1))
        assertFalse(run("renew").ok)
    }

    @Test fun overlayNeedsTheAccessibilityService() = bg {
        run("open", "project" to "Rehab")
        val r = run("overlay", "variant" to "night")
        assertEquals("Refusé : service d'accessibilité inactif, l'écran de blocage ne peut pas s'afficher", r.text)
        assertFalse(run("overlay", "variant" to "autre").ok)
        run("close")
    }
}
