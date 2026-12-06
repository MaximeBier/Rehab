package rehab.app.data

/**
 * Dit si les lignes écrites maintenant appartiennent à une session de test (mode développeur). Lu à chaque
 * écriture : les adaptateurs Room marquent leurs lignes, et la fermeture de la session ne fait que supprimer les
 * lignes marquées.
 */
fun interface TestMarker {
    fun isTest(): Boolean

    companion object {
        val NEVER = TestMarker { false }
    }
}
