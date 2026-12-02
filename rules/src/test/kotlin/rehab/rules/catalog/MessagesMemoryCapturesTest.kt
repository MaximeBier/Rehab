package rehab.rules.catalog

import rehab.rules.DefaultCatalog
import rehab.rules.Fixtures
import rehab.rules.MessagesMemory
import rehab.rules.MessagesMemory.Change
import rehab.rules.ScreenDetector
import rehab.rules.Snapshot
import rehab.rules.SnapshotBuilder
import java.time.Duration
import java.time.Instant
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Mémoire des messages sur de vrais parcours (captures v07 et v08, anonymisées). */
class MessagesMemoryCapturesTest {
    private val catalog = DefaultCatalog.create()
    private val detector = ScreenDetector(catalog)
    private lateinit var memory: MessagesMemory
    private val t0 = Instant.parse("2026-12-01T12:00:00Z")

    @BeforeTest fun setUp() { memory = MessagesMemory(catalog) }

    private fun load(name: String, pkg: String = InstagramRules.PACKAGE) = Fixtures.load("$name.json", pkg)

    private fun see(snapshot: Snapshot, at: Instant = t0): MessagesMemory.Result =
        memory.apply(snapshot.packageName, detector.detect(snapshot), at)

    private fun see(name: String, at: Instant = t0, pkg: String = InstagramRules.PACKAGE) = see(load(name, pkg), at)

    /**
     * La même capture sans la conversation restée derrière la visionneuse (`thread_view_root`, `message_list`) : l'état
     * où Instagram ne garde plus la conversation dans l'arbre, et où la photo ou la vidéo était comptée.
     */
    private fun withoutThread(name: String): Snapshot {
        val s = load(name)
        return s.copy(nodes = s.nodes.filterNot { n -> THREAD_IDS.any { n.id?.endsWith("/$it") == true } })
    }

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

    /** Détails de la conversation (en-tête) : comptés seuls, messages avec la mémoire. */
    @Test fun `ecrans ouverts depuis une conversation restent des messages`() {
        see("v08_ig_dm_thread")
        val r = see("v08_ig_dm_details")
        assertDm(r, "détails")
        assertNull(r.change)
    }

    /** Page des emojis : la conversation réduite est reconnue seule, sans mémoire et sans limite de durée (la nuit comprise). */
    @Test fun `la page des emojis est une conversation sans limite de duree`() {
        assertDm(see("v08_ig_dm_emoji_keyboard"), "seule")
        for (minutes in listOf(4L, 9L, 30L)) {
            val r = see("v08_ig_dm_emoji_keyboard", t0.plus(Duration.ofMinutes(minutes)))
            assertDm(r, "$minutes min")
            assertNull(r.change, "$minutes min")
        }
    }

    /** Photo, groupe de photos, vidéo privée, sans la conversation derrière : comptés seuls, messages avec la mémoire. */
    @Test fun `photo et video privee sans la conversation derriere restent des messages`() {
        for (name in listOf("v08_ig_dm_photo", "v08_ig_dm_photo_group", "v08_ig_dm_video")) {
            val alone = withoutThread(name)
            assertEquals(InstagramRules.APP, detector.detect(alone).target, "$name seul")
            see("v08_ig_dm_thread")
            assertDm(see(alone), name)
        }
    }

    @Test fun `un ecran illisible pendant la memoire est un message`() {
        see("v08_ig_dm_thread")
        val unreadable = SnapshotBuilder.unreadable(InstagramRules.PACKAGE, "457.0.0.55.73", 0)
        assertEquals(InstagramRules.APP, detector.detect(unreadable).target)
        assertDm(see(unreadable), "illisible")
    }

    /** Reel, post et profil ouverts depuis une conversation comptent, et la mémoire prend fin. */
    @Test fun `reel post et profil mettent fin a la memoire`() {
        for (name in listOf("v08_ig_dm_reel", "v08_ig_dm_post", "v08_ig_dm_profile", "v07_ig_dm_reel", "v07_ig_dm_reel_swipe", "v07_ig_dm_profile")) {
            see("v08_ig_dm_thread")
            val r = see(name)
            assertCounted(r, name)
            assertEquals(Change.ENDED_BY_SCREEN, r.change, name)
            assertFalse(memory.active, name)
            // Après la fin, un écran ouvert depuis la conversation compte de nouveau tant qu'on n'y est pas revenu.
            assertCounted(see("v08_ig_dm_details"), name)
        }
    }

    /** Un Reel empilé sur une conversation encore visible dans l'arbre : le signal de fin l'emporte. */
    @Test fun `un reel empile sur la conversation compte`() {
        val thread = load("v08_ig_dm_thread")
        val reel = load("v08_ig_dm_reel")
        val stacked = reel.copy(nodes = reel.nodes + thread.nodes.filter { it.depth > 0 })
        see(thread)
        val r = see(stacked)
        assertCounted(r, "empilé")
        assertEquals(Change.ENDED_BY_SCREEN, r.change)
    }

    /** Depuis la liste, un autre onglet (Accueil, Reels, Explorer) met fin à la mémoire à la première analyse. */
    @Test fun `un autre onglet met fin a la memoire`() {
        for (name in listOf("v07_ig_home", "v07_ig_reel", "v07_ig_explore")) {
            see("v08_ig_dm_list")
            val r = see(name)
            assertCounted(r, name)
            assertEquals(Change.ENDED_BY_SCREEN, r.change, name)
        }
    }

    @Test fun `cinq minutes sans messages mettent fin a la memoire`() {
        see("v08_ig_dm_thread")
        assertDm(see("v08_ig_dm_details", t0.plus(Duration.ofMinutes(5)).minusMillis(1)), "4:59")
        val r = see("v08_ig_dm_details", t0.plus(Duration.ofMinutes(5)))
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
        val r = see("v08_ig_dm_details", t0.minusSeconds(1))
        assertCounted(r, "heure reculée")
        assertEquals(Change.CLOCK_BACK, r.change)
    }

    /** Sortie d'Instagram (le service efface la mémoire), puis retour sur un écran ouvert depuis la conversation. */
    @Test fun `effacee a la sortie d Instagram`() {
        see("v08_ig_dm_thread")
        assertEquals(Change.CLEARED, memory.clear())
        assertNull(memory.clear())
        assertCounted(see("v08_ig_dm_details"), "après sortie")
    }

    @Test fun `X au premier plan efface la memoire d Instagram, X reste sans memoire`() {
        see("v08_ig_dm_thread")
        val x = see("v07_x_home", pkg = TwitterRules.PACKAGE)
        assertEquals(TwitterRules.APP, x.detection.target)
        assertEquals(Change.CLEARED, x.change)
        see("v07_x_dm_thread", pkg = TwitterRules.PACKAGE)
        assertFalse(memory.active)
        assertEquals(TwitterRules.APP, see("v07_x_home", pkg = TwitterRules.PACKAGE).detection.target)
        assertCounted(see("v08_ig_dm_details"), "Instagram après X")
    }

    @Test fun `sans conversation vue, rien ne change`() {
        for (name in CapturesV08Test.COUNTED) {
            val r = see(name)
            assertCounted(r, name)
            assertNull(r.change, name)
        }
    }

    /** Aucun écran de messages ne porte un signal de fin : il compterait, et la mémoire ne s'ouvrirait jamais. */
    @Test fun `les ecrans de messages ne portent aucun signal de fin`() {
        for (name in CapturesV08Test.MESSAGES + listOf("v08_ig_dm_emoji_keyboard", "v08_ig_dm_details", "v07_ig_dm_list", "v07_ig_dm_thread")) {
            assertFalse(detector.detect(load(name)).leavesMessages, name)
        }
    }

    private companion object {
        val THREAD_IDS = listOf("thread_view_root", "message_list")
    }
}
