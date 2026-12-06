package rehab.app.ui

import rehab.app.dev.DevSession

/** Textes de la session de test (mode développeur), repris mot pour mot de la fiche et des planches EnCours-…. */
object DevText {
    /** Bandeau de l'Accueil (EnCours-Main). */
    fun banner(s: DevSession.State): String = buildString {
        append("Session de test · ${s.project}")
        if (s.suspended) append(" · blocage suspendu")
        if (s.offsetMillis != 0L) append(" · heure décalée")
    }

    const val CLOSE = "Fermer"

    fun notificationTitle(s: DevSession.State) = "Session de test · ${s.project}"
    fun notificationText(s: DevSession.State) =
        if (s.suspended) "Blocage suspendu tant que Claude Code travaille" else "Données de test, annulées à la fermeture"
    const val CHANNEL = "Session de test"

    /** En-tête de l'écran de blocage (EnCours-Overlay-Relapse), affiché en capitales comme « REHAB · BLOCAGE ». */
    const val OVERLAY_HEADER = "Rehab · session de test"
    const val RELAPSE_IMPOSSIBLE = "Relapse impossible pendant une session de test"

    /** Préfixe ambre du type d'une ligne du Journal écrite pendant une session (EnCours-Journal). */
    const val JOURNAL_PREFIX = "Test · "
}
