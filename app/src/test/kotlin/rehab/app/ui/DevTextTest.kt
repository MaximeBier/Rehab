package rehab.app.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import rehab.app.dev.DevSession

class DevTextTest {
    private val s = DevSession.State("Verso", 0)

    @Test fun bannerFollowsTheSession() {
        assertEquals("Session de test · Verso", DevText.banner(s))
        assertEquals("Session de test · Verso · blocage suspendu", DevText.banner(s.copy(suspended = true)))
        assertEquals("Session de test · Verso · blocage suspendu · heure décalée", DevText.banner(s.copy(suspended = true, offsetMillis = 60_000)))
    }

    @Test fun notification() {
        assertEquals("Session de test · Verso", DevText.notificationTitle(s))
        assertEquals("Données de test, annulées à la fermeture", DevText.notificationText(s))
        assertEquals("Blocage suspendu tant que Claude Code travaille", DevText.notificationText(s.copy(suspended = true)))
    }
}
