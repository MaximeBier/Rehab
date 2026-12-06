package rehab.app.data

import android.content.SharedPreferences
import rehab.domain.model.Settings
import rehab.domain.ports.SettingsRepo

class PrefsSettingsRepo(private val prefs: SharedPreferences) : SettingsRepo {
    @Volatile private var cached: Settings = SettingsCodec.decodeOrDefault(prefs.getString(KEY, null))

    override fun get(): Settings = cached

    override fun set(settings: Settings) {
        cached = settings
        prefs.edit().putString(KEY, SettingsCodec.encode(settings)).apply()
    }

    /** JSON tel qu'enregistré, `null` si aucun réglage n'a jamais été enregistré (session de test). */
    fun rawJson(): String? = prefs.getString(KEY, null)

    /**
     * Remet un JSON enregistré par [rawJson] (fermeture d'une session de test). Lève s'il ne se décode pas : rien
     * n'est alors touché, jamais de retour silencieux aux réglages par défaut. `null` : aucun réglage enregistré.
     */
    @Synchronized
    fun restoreRaw(json: String?) {
        val settings = if (json == null) Settings.DEFAULT else try {
            SettingsCodec.decode(json)
        } catch (e: Exception) {
            throw IllegalArgumentException("réglages illisibles", e)
        }
        val editor = if (json == null) prefs.edit().remove(KEY) else prefs.edit().putString(KEY, json)
        check(editor.commit()) { "écriture des réglages impossible" }
        cached = settings
    }

    private companion object { const val KEY = "settings_json" }
}
