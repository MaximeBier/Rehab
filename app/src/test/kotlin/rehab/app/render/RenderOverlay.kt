package rehab.app.render

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import rehab.app.overlay.BlockOverlay
import rehab.app.overlay.HoldButton
import rehab.app.overlay.HoldKind
import rehab.app.overlay.OverlayState
import rehab.app.overlay.OverlayText
import rehab.app.ui.components.RehabText
import rehab.app.ui.theme.RehabColors
import rehab.domain.model.BlockReason
import rehab.domain.model.NightWindow
import rehab.domain.model.QuotaWindow
import rehab.domain.policy.PressOutcome
import rehab.domain.policy.StreakSummary
import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Rendus de l'overlay de blocage, en PNG (app/build/renders) pour relecture visuelle contre
 * les maquettes `Overlay-*` et `Etats-Bouton`. Aucune assertion sur les pixels ; ignoré sauf
 * -Prehab.render=true. La bande « barre de navigation système · non couverte » des maquettes est une
 * annotation, pas de l'UI : elle n'est pas dessinée.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class RenderOverlay {
    @get:Rule val compose = createComposeRule()

    @Before fun gate() = assumeRendering()

    private val zone = ZoneId.of("Europe/Paris")
    private fun at(d: Int, h: Int, m: Int) = ZonedDateTime.of(2026, 9, d, h, m, 0, 0, zone).toInstant()

    private val record = StreakSummary(24, 24, 23)
    private val night = NightWindow(LocalTime.of(23, 0), LocalTime.of(7, 30))

    private fun state(reason: BlockReason, unlock: Instant, detail: String, outcome: PressOutcome, streak: StreakSummary = record) =
        OverlayState(reason, unlock.toEpochMilli(), detail, streak, outcome, 10_000, 5, 15, null, zone)

    /** [link] faux : app sans ouverture fiable (emplacement vide). [height] 768 : overlay borné par la barre d'onglets. */
    private fun overlay(name: String, state: OverlayState, now: Instant, link: Boolean = true, height: Int = 844, fontScale: Float = 1f) =
        compose.renderPng(name) {
            Box(Modifier.size(390.dp, height.dp)) {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = fontScale)) {
                    BlockOverlay(state, nowMillis = { now.toEpochMilli() }, onQuit = {}, onHoldCompleted = {}, onOpenMessages = if (link) ({}) else null)
                }
            }
        }

    private fun quotaState() =
        state(BlockReason.Quota, at(20, 22, 18), OverlayText.quotaDetail(QuotaWindow(Duration.ofMinutes(30), Duration.ofMinutes(5))), PressOutcome.Joker(1))

    // v0.7.1 — planches Overlay-Messages, -SansLien, -130, -Borne.
    @Test fun `overlay messages`() = overlay("overlay-messages", quotaState(), at(20, 22, 0))
    @Test fun `overlay sans lien`() = overlay("overlay-sanslien", quotaState(), at(20, 22, 0), link = false)
    @Test fun `overlay 130`() = overlay("overlay-130", quotaState(), at(20, 22, 0), fontScale = 1.3f)
    @Test fun `overlay borne`() = overlay("overlay-borne", quotaState(), at(20, 22, 0), height = 768)
    // Écran bas en portrait (écran partagé, taille d'affichage agrandie) : l'anneau rétrécit puis disparaît, jamais de défilement.
    @Test fun `overlay portrait 600`() = overlay("overlay-portrait-600", quotaState(), at(20, 22, 0), height = 600)
    @Test fun `overlay portrait 480 130`() = overlay("overlay-portrait-480-130", quotaState(), at(20, 22, 0), height = 480, fontScale = 1.3f)
    @Test fun `overlay borne 130`() = overlay(
        "overlay-borne-130",
        state(BlockReason.Night, at(21, 7, 30), OverlayText.nightDetail(DayOfWeek.SUNDAY, night), PressOutcome.Relapse(24)),
        at(20, 23, 30), height = 768, fontScale = 1.3f,
    )

    @Test fun `overlay quota`() = overlay(
        "overlay-quota",
        state(BlockReason.Quota, at(20, 22, 18), OverlayText.quotaDetail(QuotaWindow(Duration.ofMinutes(30), Duration.ofMinutes(5))), PressOutcome.Joker(1)),
        at(20, 22, 0),
    )

    @Test fun `overlay nuit`() = overlay(
        "overlay-nuit",
        state(BlockReason.Night, at(21, 7, 30), OverlayText.nightDetail(DayOfWeek.SUNDAY, night), PressOutcome.Relapse(24)),
        at(20, 23, 30),
    )

    @Test fun `overlay relapse`() = overlay(
        "overlay-relapse",
        state(BlockReason.Quota, at(20, 22, 18), OverlayText.jokersExhausted(2), PressOutcome.Relapse(24)),
        at(20, 22, 0),
    )

    // La légende de l'overlay-nuit tient sur deux lignes complètes
    // (« ... et ton streak de 24 jours tombe ») ; à 130 % de police système, la 2ᵉ ligne était coupée
    // avant que la boîte ne soit calculée en sp (voir BlockOverlay). Vérifié en relisant le PNG.
    @Test fun `overlay nuit 130`() = compose.renderPng("overlay-nuit-130") {
        val now = at(20, 23, 30)
        Box(Modifier.size(390.dp, 844.dp)) {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 1.3f)) {
                BlockOverlay(
                    state(BlockReason.Night, at(21, 7, 30), OverlayText.nightDetail(DayOfWeek.SUNDAY, night), PressOutcome.Relapse(24)),
                    nowMillis = { now.toEpochMilli() },
                    onQuit = {},
                    onHoldCompleted = {},
                    onOpenMessages = {},
                )
            }
        }
    }

    // Mode développeur — planche EnCours-Overlay-Relapse : en-tête ambre, bouton relapse inactif.
    @Test fun `overlay session de test relapse`() = overlay(
        "encours-overlay-relapse",
        state(BlockReason.Quota, at(20, 22, 18), OverlayText.jokersExhausted(2), PressOutcome.Relapse(24)).copy(testSession = true),
        at(20, 22, 0),
    )
    @Test fun `overlay session de test joker`() = overlay("encours-overlay-joker", quotaState().copy(testSession = true), at(20, 22, 0))
    @Test fun `overlay session de test relapse 130`() = overlay(
        "encours-overlay-relapse-130",
        state(BlockReason.Quota, at(20, 22, 18), OverlayText.jokersExhausted(2), PressOutcome.Relapse(24)).copy(testSession = true),
        at(20, 22, 0), fontScale = 1.3f,
    )

    @Test fun `overlay hors record`() = overlay(
        "overlay-hors-record",
        state(BlockReason.Night, at(21, 7, 30), OverlayText.nightDetail(DayOfWeek.SUNDAY, night), PressOutcome.Relapse(12), StreakSummary(12, 23, 23)),
        at(20, 23, 30),
    )

    @Test fun `overlay etats bouton`() = compose.renderPng("overlay-etats-bouton") {
        Column(Modifier.width(390.dp).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            listOf(HoldKind.Joker to "+5", HoldKind.Relapse to "+15").forEach { (kind, doneValue) ->
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Cell("${kind.name} · repos") { HoldButton(kind, 0f, 10, false, doneValue, 1f) {} }
                    Cell("${kind.name} · appui") { HoldButton(kind, 0.6f, 4, false, doneValue, 1f) {} }
                    Cell("${kind.name} · terminé") { HoldButton(kind, 1f, 0, true, doneValue, 1f) {} }
                }
            }
        }
    }

    @Composable
    private fun Cell(label: String, button: @Composable () -> Unit) {
        Column(
            Modifier.width(112.dp).background(RehabColors.Panel, RoundedCornerShape(20.dp)).padding(vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            button()
            Text(label, style = RehabText.small11)
        }
    }
}

/** Même rendu en paysage (v0.6.2) : fenêtre 844 x 390 dp, d'où une classe à part (qualifiers fixés par classe). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w844dp-h390dp-xxhdpi")
class RenderOverlayLandscape {
    @get:Rule val compose = createComposeRule()

    @Before fun gate() = assumeRendering()

    private val zone = ZoneId.of("Europe/Paris")
    private fun at(d: Int, h: Int, m: Int) = ZonedDateTime.of(2026, 9, d, h, m, 0, 0, zone).toInstant()
    private val record = StreakSummary(24, 24, 23)
    private val night = NightWindow(LocalTime.of(23, 0), LocalTime.of(7, 30))

    private fun state(reason: BlockReason, unlock: Instant, detail: String, outcome: PressOutcome, streak: StreakSummary = record) =
        OverlayState(reason, unlock.toEpochMilli(), detail, streak, outcome, 10_000, 5, 15, null, zone)

    private fun landscape(name: String, state: OverlayState, now: Instant, width: Int = 844, height: Int = 390, fontScale: Float = 1f) =
        compose.renderPng(name) {
            Box(Modifier.size(width.dp, height.dp)) {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = fontScale)) {
                    BlockOverlay(state, nowMillis = { now.toEpochMilli() }, onQuit = {}, onHoldCompleted = {}, onOpenMessages = {})
                }
            }
        }

    @Test fun `overlay paysage quota`() = landscape(
        "overlay-paysage-quota",
        state(BlockReason.Quota, at(20, 22, 18), OverlayText.quotaDetail(QuotaWindow(Duration.ofMinutes(30), Duration.ofMinutes(5))), PressOutcome.Joker(1)),
        at(20, 22, 0),
    )

    @Test fun `overlay paysage relapse`() = landscape(
        "overlay-paysage-relapse",
        state(BlockReason.Night, at(21, 7, 30), OverlayText.nightDetail(DayOfWeek.SUNDAY, night), PressOutcome.Relapse(24)),
        at(20, 23, 30),
    )

    @Test fun `overlay paysage 130`() = landscape(
        "overlay-paysage-130",
        state(BlockReason.Night, at(21, 7, 30), OverlayText.nightDetail(DayOfWeek.SUNDAY, night), PressOutcome.Relapse(24)),
        at(20, 23, 30),
        fontScale = 1.3f,
    )

    // Fenêtre basse (écran partagé, overlay borné par une barre d'onglets) : tout doit rester atteignable par défilement.
    @Test fun `overlay paysage bas`() = landscape(
        "overlay-paysage-bas",
        state(BlockReason.Quota, at(20, 22, 18), OverlayText.jokersExhausted(2), PressOutcome.Relapse(24)),
        at(20, 22, 0),
        height = 300,
    )

}
