package rehab.rules.catalog

import rehab.rules.DefaultCatalog
import rehab.rules.Fixtures
import rehab.rules.ScreenDetector
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

/**
 * Captures Rehab prises sur le Pixel le 2026-12-01, Instagram 457.0, anonymisées (voir VERSIONS.md) : écrans ouverts
 * depuis une conversation. Verrouille ce que voit la détection écran par écran, sans mémoire des messages.
 */
class CapturesV08Test {
    private val detector = ScreenDetector(DefaultCatalog.create())

    private fun ig(name: String) = Fixtures.load("$name.json", InstagramRules.PACKAGE)

    /** Liste, conversations (simple, avec partages, carte de profil en haut, groupe), photo, groupe de photos, vidéo privée. */
    @Test fun `ecrans reconnus comme messages`() {
        for (name in MESSAGES) {
            val s = ig(name)
            assertFalse(s.truncated, name)
            val d = detector.detect(s)
            assertNull(d.target, name)
            assertEquals("instagram.dm", d.screenId, name)
        }
    }

    /**
     * Comptés écran par écran : la conversation réduite par le clavier sur la page des emojis et les détails de la
     * conversation (la mémoire les couvre), puis le Reel, le post et le profil ouverts depuis une conversation.
     */
    @Test fun `ecrans comptes sans memoire`() {
        for (name in COUNTED) {
            val s = ig(name)
            assertFalse(s.truncated, name)
            assertEquals(InstagramRules.APP, detector.detect(s).target, name)
        }
    }

    companion object {
        val MESSAGES = listOf(
            "v08_ig_dm_list", "v08_ig_dm_thread", "v08_ig_dm_thread_shared", "v08_ig_dm_thread_top_card",
            "v08_ig_dm_thread_group", "v08_ig_dm_photo", "v08_ig_dm_photo_group", "v08_ig_dm_video",
        )
        val COUNTED = listOf(
            "v08_ig_dm_emoji_keyboard", "v08_ig_dm_details", "v08_ig_dm_reel", "v08_ig_dm_post", "v08_ig_dm_profile",
        )
    }
}
