package rehab.rules.catalog

import rehab.rules.DefaultCatalog
import rehab.rules.Fixtures
import rehab.rules.MessagesMemory
import rehab.rules.MessagesMemory.Change
import rehab.rules.ScreenDetector
import rehab.rules.SnapshotBuilder
import java.time.Duration
import java.time.Instant
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Mémoire des messages sur de vrais parcours (captures v07 et v08, anonymisées) : un numéro renvoie au critère
 * d'acceptation de la fiche.
 */
class MessagesMemoryCapturesTest {
    private val catalog = DefaultCatalog.create()
    private val detector = ScreenDetector(catalog)
    private lateinit var memory: MessagesMemory
    private val t0 = Instant.parse("2026-12-01T12:00:00Z")

    @BeforeTest fun setUp() { memory = MessagesMemory(catalog) }

    private fun see(name: String, at: Instant = t0, pkg: String = InstagramRules.PACKAGE): MessagesMemory.Result =
        memory.apply(pkg, detector.detect(Fixtures.load("$name.json", pkg)), at)

    private fun assertDm(r: MessagesMemory.Result, name: String) {
        assertNull(r.detection.target, name)
        assertEquals("instagram.dm", r.detection.screenId, name)
    }

    private fun assertCounted(r: MessagesMemory.Result, name: String) =
        assertEquals(InstagramRules.APP, r.detection.target, name)

    @Test fun `la liste ou une conversation ouvre la memoire`() {
        assertEquals(Change.OPENED, see("v08_ig_dm_list").change)
        assertTrue(memory.active)
        assertNull(see("v08_ig_dm_thread").change)
    }

    /** Critères 1 à 3, et les détails de la conversation (en-tête) : couverts par la mémoire. */
    @Test fun `ecrans ouverts depuis une conversation restent des messages`() {
        see("v08_ig_dm_thread")
        for (name in listOf("v08_ig_dm_emoji_keyboard", "v08_ig_dm_photo", "v08_ig_dm_photo_group", "v08_ig_dm_video", "v08_ig_dm_details")) {
            val r = see(name)
            assertDm(r, name)
            assertNull(r.change, name)
        }
    }

    @Test fun `un ecran illisible pendant la memoire est un message`() {
        see("v08_ig_dm_thread")
        val unreadable = detector.detect(SnapshotBuilder.unreadable(InstagramRules.PACKAGE, "457.0.0.55.73", 0))
        assertEquals(InstagramRules.APP, unreadable.target)
        assertDm(memory.apply(InstagramRules.PACKAGE, unreadable, t0), "illisible")
    }

    /** Critères 4 et 5 : Reel, post et profil ouverts depuis une conversation comptent, et la mémoire prend fin. */
    @Test fun `reel post et profil mettent fin a la memoire`() {
        for (name in listOf("v08_ig_dm_reel", "v08_ig_dm_post", "v08_ig_dm_profile", "v07_ig_dm_reel", "v07_ig_dm_reel_swipe", "v07_ig_dm_profile")) {
            see("v08_ig_dm_thread")
            val r = see(name)
            assertCounted(r, name)
            assertEquals(Change.ENDED_BY_SCREEN, r.change, name)
            assertFalse(memory.active, name)
            // Après la fin, un écran ouvert depuis la conversation compte de nouveau tant qu'on n'y est pas revenu.
            assertCounted(see("v08_ig_dm_emoji_keyboard"), name)
        }
    }

    /** Critère 6 : depuis la liste, un autre onglet (Accueil, Reels, Explorer) met fin à la mémoire à la première analyse. */
    @Test fun `un autre onglet met fin a la memoire`() {
        for (name in listOf("v07_ig_home", "v07_ig_reel", "v07_ig_explore")) {
            see("v08_ig_dm_list")
            val r = see(name)
            assertCounted(r, name)
            assertEquals(Change.ENDED_BY_SCREEN, r.change, name)
        }
    }

    /** Critère 7 : 5 min sans écran de messages reconnu. */
    @Test fun `cinq minutes sans messages mettent fin a la memoire`() {
        see("v08_ig_dm_thread")
        assertDm(see("v08_ig_dm_emoji_keyboard", t0.plus(Duration.ofMinutes(5)).minusMillis(1)), "4:59")
        val r = see("v08_ig_dm_emoji_keyboard", t0.plus(Duration.ofMinutes(5)))
        assertCounted(r, "5:00")
        assertEquals(Change.EXPIRED, r.change)
    }

    @Test fun `revoir la conversation relance les cinq minutes`() {
        see("v08_ig_dm_thread")
        see("v08_ig_dm_thread", t0.plus(Duration.ofMinutes(4)))
        assertDm(see("v08_ig_dm_details", t0.plus(Duration.ofMinutes(8))), "8 min")
    }

    @Test fun `un ecran tenu par la memoire ne la prolonge pas`() {
        see("v08_ig_dm_thread")
        see("v08_ig_dm_details", t0.plus(Duration.ofMinutes(4)))
        assertCounted(see("v08_ig_dm_details", t0.plus(Duration.ofMinutes(5))), "5 min")
    }

    @Test fun `une heure qui recule met fin a la memoire`() {
        see("v08_ig_dm_thread")
        assertEquals(Change.EXPIRED, see("v08_ig_dm_details", t0.minusSeconds(1)).change)
    }

    /** Critère 8 : sortie d'Instagram (le service efface la mémoire), puis retour sur un écran ouvert depuis la conversation. */
    @Test fun `effacee a la sortie d Instagram`() {
        see("v08_ig_dm_thread")
        assertEquals(Change.CLEARED, memory.clear())
        assertNull(memory.clear())
        assertCounted(see("v08_ig_dm_emoji_keyboard"), "après sortie")
    }

    @Test fun `X au premier plan efface la memoire d Instagram, X reste sans memoire`() {
        see("v08_ig_dm_thread")
        val x = see("v07_x_home", pkg = TwitterRules.PACKAGE)
        assertEquals(TwitterRules.APP, x.detection.target)
        assertEquals(Change.CLEARED, x.change)
        see("v07_x_dm_thread", pkg = TwitterRules.PACKAGE)
        assertFalse(memory.active)
        assertEquals(TwitterRules.APP, see("v07_x_home", pkg = TwitterRules.PACKAGE).detection.target)
        assertCounted(see("v08_ig_dm_emoji_keyboard"), "Instagram après X")
    }

    @Test fun `sans conversation vue, rien ne change`() {
        for (name in CapturesV08Test.COUNTED) {
            val r = see(name)
            assertCounted(r, name)
            assertNull(r.change, name)
        }
    }

    /** Aucun écran de messages ne porte un signal de fin : sinon la mémoire s'arrêterait sur la conversation elle-même. */
    @Test fun `les ecrans de messages ne portent aucun signal de fin`() {
        for (name in CapturesV08Test.MESSAGES + listOf("v08_ig_dm_emoji_keyboard", "v08_ig_dm_details", "v07_ig_dm_list", "v07_ig_dm_thread")) {
            assertFalse(detector.detect(Fixtures.load("$name.json", InstagramRules.PACKAGE)).leavesMessages, name)
        }
    }
}
