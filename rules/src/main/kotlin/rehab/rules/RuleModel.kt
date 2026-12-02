package rehab.rules

import rehab.domain.model.TargetId
import java.time.Duration

/** Une cible : [screenMatchers] doivent tous matcher un nœud et aucun de [excludeMatchers] ; si [triggerMatchers] est non vide, au moins un doit matcher pour activer la cible. */
data class TargetRule(
    val id: TargetId,
    val screenId: String,
    val screenMatchers: List<Matcher>,
    val triggerMatchers: List<Matcher> = emptyList(),
    val priority: Int = 0,
    /** Si l'un d'eux correspond, la cible est écartée (ex. les DM de X, v0.6.0). */
    val excludeMatchers: List<Matcher> = emptyList(),
)

/** Écran reconnu mais non ciblé (DM, profil…), pour savoir que les règles fonctionnent encore. */
data class KnownScreen(val screenId: String, val matchers: List<Matcher>)

data class PackageRules(
    val packageName: String,
    val testedVersions: VersionRange,
    val targets: List<TargetRule>,
    val knownScreens: List<KnownScreen> = emptyList(),
    val navBarMatcher: Matcher? = null,
    val homeTabMatcher: Matcher? = null,
    /**
     * Adresse qui ouvre directement la liste des conversations (lien « Ouvrir mes messages » de l'écran de blocage,
     * v0.7.1). `null` = pas d'ouverture fiable : le lien n'est pas affiché pour cette app.
     */
    val messagesUri: String? = null,
    /** Mémoire des messages (v0.8.0, voir [MessagesMemory]) ; `null` = chaque écran est jugé seul. */
    val messagesMemory: MessagesMemoryRules? = null,
)

/**
 * Mémoire des messages d'une app : après un écran [dmScreenId], les écrans suivants sont des messages jusqu'à ce que
 * [exitMatcher] corresponde (autre onglet, Reel, post, profil) ou que [timeout] passe sans revoir [dmScreenId].
 * [exitMatcher] l'emporte aussi sur les signaux de messages de la cible ([TargetRule.excludeMatchers]).
 */
data class MessagesMemoryRules(
    val dmScreenId: String,
    val exitMatcher: Matcher,
    val timeout: Duration = Duration.ofMinutes(5),
)

data class Detection(
    val target: TargetId?,
    val screenId: String?,
    val navBarBounds: Bounds?,
    val unknownScreen: Boolean,
    val homeTabSelected: Boolean,
    /** L'écran met fin à la mémoire des messages ([MessagesMemoryRules.exitMatcher]). */
    val leavesMessages: Boolean = false,
) {
    companion object {
        val NONE = Detection(null, null, null, unknownScreen = true, homeTabSelected = false)
    }
}
