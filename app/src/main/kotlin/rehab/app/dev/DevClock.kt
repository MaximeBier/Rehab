package rehab.app.dev

import rehab.domain.time.Clock
import java.time.Instant
import java.time.ZoneId

/** Heure vue par l'app : l'heure réelle, décalée pendant une session de test. Jamais l'heure du téléphone. */
class DevClock(private val real: Clock, private val offsetMillis: () -> Long) : Clock {
    override fun now(): Instant = real.now().plusMillis(offsetMillis())
    override fun zone(): ZoneId = real.zone()
}
