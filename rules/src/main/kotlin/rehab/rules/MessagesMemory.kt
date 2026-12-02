package rehab.rules

import java.time.Duration
import java.time.Instant

/**
 * Mémoire des messages (v0.8.0) : une fois un écran de messages reconnu, les écrans suivants de la même app sont des
 * messages, même inconnus ou illisibles, jusqu'à un signal de fin ([MessagesMemoryRules.exitMatcher], via
 * [Detection.leavesMessages]), [MessagesMemoryRules.timeout] sans écran de messages, ou [clear] (plus aucune fenêtre
 * de l'app, écran éteint, service arrêté). Sur Instagram, les écrans ouverts depuis une conversation (clavier emojis,
 * détails, GIF, stickers…) sont trop nombreux pour être reconnus un par un.
 *
 * Seul un écran reconnu comme messages par les règles de l'app (`dmScreen` d'Instagram) ouvre ou prolonge la mémoire ;
 * un écran tenu par la mémoire ne la prolonge pas, ce qui borne une fuite à [MessagesMemoryRules.timeout]. Un signal
 * de fin l'emporte sur tout : un Reel empilé sur une conversation encore visible y met fin.
 *
 * L'heure est un paramètre. Non synchronisée : un seul fil l'utilise (le moteur du service).
 */
class MessagesMemory(private val catalog: RuleCatalog) {

    enum class Change { OPENED, ENDED_BY_SCREEN, EXPIRED, CLOCK_BACK, CLEARED }

    data class Result(val detection: Detection, val change: Change?)

    private var packageName: String? = null
    private var lastMessagesAt: Instant? = null

    val active: Boolean get() = lastMessagesAt != null

    fun apply(packageName: String, detection: Detection, now: Instant): Result {
        // Une autre app (X) au premier plan : la mémoire d'Instagram prend fin.
        val switched = if (active && packageName != this.packageName) clear() else null
        val rules = catalog.forPackage(packageName)?.messagesMemory ?: return Result(detection, switched)

        if (detection.leavesMessages) {
            if (!active) return Result(detection, switched)
            reset()
            return Result(detection, Change.ENDED_BY_SCREEN)
        }
        if (detection.target == null && detection.screenId == rules.dmScreenId) {
            val opened = !active
            this.packageName = packageName
            lastMessagesAt = now
            return Result(detection, if (opened) Change.OPENED else switched)
        }
        val since = lastMessagesAt ?: return Result(detection, switched)
        val elapsed = Duration.between(since, now)
        // Heure qui recule (changement manuel) : on compte, plutôt que de prolonger la mémoire.
        if (elapsed.isNegative) {
            reset()
            return Result(detection, Change.CLOCK_BACK)
        }
        if (elapsed >= rules.timeout) {
            reset()
            return Result(detection, Change.EXPIRED)
        }
        return Result(detection.copy(target = null, screenId = rules.dmScreenId, unknownScreen = false), null)
    }

    /** Efface la mémoire ; [Change.CLEARED] si elle était active, sinon `null`. */
    fun clear(): Change? {
        if (!active) return null
        reset()
        return Change.CLEARED
    }

    private fun reset() {
        packageName = null
        lastMessagesAt = null
    }
}
