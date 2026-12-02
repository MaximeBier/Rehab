package rehab.rules

class ScreenDetector(private val catalog: RuleCatalog) {

    fun detect(snapshot: Snapshot): Detection {
        val rules = catalog.forPackage(snapshot.packageName) ?: return Detection.NONE
        val nodes = snapshot.nodes
        val navBar = rules.navBarMatcher?.firstMatch(nodes)?.bounds
        val homeTab = rules.homeTabMatcher?.firstMatch(nodes) != null
        val leaves = rules.messagesMemory?.exitMatcher?.firstMatch(nodes) != null

        for (rule in rules.targets.sortedByDescending { it.priority }) {
            if (!rule.screenMatchers.all { it.firstMatch(nodes) != null }) continue
            // Un signal de fin de la mémoire des messages (Reel, post, profil, autre onglet) l'emporte sur l'exclusion
            // des messages : un Reel empilé sur une conversation encore visible compte.
            if (!leaves && rule.excludeMatchers.any { it.firstMatch(nodes) != null }) continue
            val triggered = rule.triggerMatchers.isEmpty() ||
                rule.triggerMatchers.any { it.firstMatch(nodes) != null }
            return Detection(if (triggered) rule.id else null, rule.screenId, navBar, unknownScreen = false, homeTabSelected = homeTab, leavesMessages = leaves)
        }

        val known = rules.knownScreens.firstOrNull { k -> k.matchers.all { it.firstMatch(nodes) != null } }
        return Detection(null, known?.screenId, navBar, unknownScreen = known == null, homeTabSelected = homeTab, leavesMessages = leaves)
    }
}
