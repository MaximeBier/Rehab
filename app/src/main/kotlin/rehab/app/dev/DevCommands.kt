package rehab.app.dev

import android.content.Context
import android.os.Bundle
import rehab.app.AppDisplayNames
import rehab.app.data.SettingsCodec
import rehab.app.di.AppGraph
import rehab.app.service.RehabAccessibilityService
import rehab.app.ui.DebugText
import rehab.domain.model.BlockReason
import rehab.domain.model.Decision
import rehab.domain.model.NightWindow
import rehab.domain.model.QuotaWindow
import rehab.domain.model.Settings
import rehab.domain.policy.PressOutcome
import rehab.domain.ports.DevOverrides
import rehab.rules.catalog.InstagramRules
import java.io.File
import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Commandes du mode développeur, appelées depuis adb par [DevProvider] seulement. Chaque commande rend un texte lu
 * dans le terminal. Aide, état, export et capture marchent aussi hors session ; toutes les autres exigent une session
 * ouverte, et toute commande passée pendant une session la renouvelle.
 */
class DevCommands(private val context: Context, private val graph: AppGraph) {

    data class Reply(val ok: Boolean, val text: String)

    private val session get() = graph.session
    private val service get() = RehabAccessibilityService.instance

    fun run(command: String, extras: Bundle?): Reply = try {
        dispatch(command.trim().lowercase(), extras ?: Bundle.EMPTY)
    } catch (e: IllegalArgumentException) {
        Reply(false, "Refusé : ${e.message}")
    }

    private fun dispatch(c: String, x: Bundle): Reply {
        if (c !in COMMANDS) return Reply(false, "Refusé : commande inconnue « $c ». Liste : help")
        if (c == "open") return open(x)
        if (c in WITHOUT_SESSION) {
            session.withActive { }
            return when (c) {
                "help" -> Reply(true, HELP)
                "state" -> Reply(true, state())
                "export" -> export()
                else -> capture()
            }
        }
        // Une fermeture interrompue peut être relancée par « close ».
        if (c == "close" && session.closingPending()) return session.close(DevSession.Closure.COMMAND).let { Reply(it.ok, it.message) }
        // Paramètres lus avant toute écriture : un paramètre invalide ne change rien.
        val action: (DevSession.State) -> Reply = when (c) {
            "renew" -> { _ -> Reply(true, "Session renouvelée") }
            "close" -> return session.close(DevSession.Closure.COMMAND).let { Reply(it.ok, it.message) }.also { service?.reevaluate() }
            "suspend" -> suspend(x)
            "force" -> force(x)
            "fill" -> fill(x)
            "shift" -> shift(x)
            "settings" -> settings(x)
            "overlay" -> overlay(x)
            "onboarding" -> { _ ->
                check(graph.uiPrefs.edit().putBoolean(AppGraph.ONBOARDING_DONE, false).commit())
                Reply(true, "Premier lancement relancé : il s'affiche au prochain retour de Rehab au premier plan")
            }
            "notify" -> { _ ->
                val version = graph.versionChecker.versionOf(InstagramRules.PACKAGE)
                graph.notifier.notifyOutOfRange(InstagramRules.PACKAGE, version)
                Reply(true, "Notification « Règles à mettre à jour pour ${AppDisplayNames.of(InstagramRules.PACKAGE)} $version » envoyée (si les notifications sont autorisées)")
            }
            else -> error("non géré : $c")
        }
        // Sous le verrou de la session : une fermeture ne peut pas se glisser entre le contrôle et l'écriture.
        val reply = session.withActive(action)
            ?: return Reply(false, "Refusé : ${session.refusalWithoutSession()}. Commande « $c » réservée à une session ouverte")
        if (c != "overlay") service?.reevaluate()
        return if (reply.ok) reply.copy(text = reply.text + " · fermeture prévue " + expiry()) else reply
    }

    // ---- session ----

    private fun open(x: Bundle): Reply {
        val project = x.getString("project")?.trim().orEmpty()
        require(project.isNotEmpty() && project.length <= 40) { "paramètre project manquant (ex. --extra project:s:Verso)" }
        val o = session.open(project)
        service?.reevaluate()
        return Reply(o.ok, if (o.ok) o.message + " · fermeture prévue " + expiry() + " sans renouvellement" else "Refusé : " + o.message)
    }

    private fun expiry(): String = session.state()?.let { realTime(it.expiresAtMillis) } ?: "—"

    /** Écrit [change] dans l'état de session ; appelé sous le verrou de [DevSession.withActive]. */
    private fun set(change: (DevSession.State) -> DevSession.State, reply: String): (DevSession.State) -> Reply =
        { _ -> session.update(change).let { Reply(it.ok, if (it.ok) reply else "Refusé : " + it.message) } }

    private fun suspend(x: Bundle): (DevSession.State) -> Reply {
        val on = bool(x, "on", default = true)
        return set({ it.copy(suspended = on) }, if (on) "Blocage suspendu" else "Blocage rétabli")
    }

    private fun force(x: Bundle): (DevSession.State) -> Reply {
        val condition = x.getString("condition") ?: throw IllegalArgumentException("paramètre condition manquant : night, quota, jokers ou notrecord")
        require(condition in VARIANTS) { "condition inconnue « $condition » : night, quota, jokers ou notrecord" }
        val on = bool(x, "on", default = true)
        // Fin fixée au moment du forçage, en heure de l'app.
        fun until(length: Duration) = if (on) graph.clock.now().plus(length).toEpochMilli() else 0L
        return set({
            when (condition) {
                "night" -> it.copy(forcedNightUntilMillis = until(DevOverrides.FORCED_NIGHT_LENGTH))
                "quota" -> it.copy(forcedQuotaUntilMillis = until(DevOverrides.FORCED_QUOTA_LENGTH))
                "jokers" -> it.copy(forceJokersExhausted = on)
                else -> it.copy(forceNotRecord = on)
            }
        }, "Condition $condition ${if (on) "forcée" else "levée"}")
    }

    private fun fill(x: Bundle): (DevSession.State) -> Reply {
        val minutes = int(x, "minutes")
        require(minutes in 1..24 * 60) { "minutes entre 1 et 1440" }
        return { _ ->
            val now = graph.clock.now()
            // Usage fictif, toujours marqué, terminé à l'heure de l'app.
            graph.usageLog.insertClosed(InstagramRules.APP, now.minus(Duration.ofMinutes(minutes.toLong())), now, test = true)
            Reply(true, "Quota rempli de $minutes min fictives")
        }
    }

    private fun shift(x: Bundle): (DevSession.State) -> Reply {
        val minutes = long(x, "minutes")
        // Pas de décalage négatif : de vraies lignes se retrouveraient dans le futur de l'app et compteraient.
        require(minutes in 0..60L * 24 * 30) { "minutes entre 0 et 43200 (30 jours) ; un décalage négatif est refusé" }
        return { _ ->
            session.update { it.copy(offsetMillis = minutes * 60_000) }.let {
                if (!it.ok) Reply(false, "Refusé : " + it.message)
                else Reply(true, if (minutes == 0L) "Heure de l'app remise à l'heure réelle" else "Heure de l'app décalée de +$minutes min : ${appTime()}")
            }
        }
    }

    private fun settings(x: Bundle): (DevSession.State) -> Reply {
        var s = graph.settingsRepo.get()
        val before = s
        x.getString("json")?.let { s = runCatching { SettingsCodec.decode(it) }.getOrElse { e -> throw IllegalArgumentException("json illisible : ${e.message}") } }
        if (x.containsKey("jokers")) s = s.copy(jokersPerDay = int(x, "jokers").also { require(it >= 0) { "jokers ≥ 0" } })
        if (x.containsKey("joker_min")) s = s.copy(jokerDuration = Duration.ofMinutes(positive(x, "joker_min")))
        if (x.containsKey("relapse_min")) s = s.copy(relapseDuration = Duration.ofMinutes(positive(x, "relapse_min")))
        if (x.containsKey("hold_s")) s = s.copy(holdDuration = Duration.ofSeconds(positive(x, "hold_s")))
        x.getString("quota")?.let { s = s.copy(quotaWindows = parseQuota(it)) }
        x.getString("night")?.let { s = s.copy(nights = s.nights + parseNight(it)) }
        require(s != before) { "aucun réglage donné. Paramètres : json, jokers, joker_min, relapse_min, hold_s, quota, night" }
        val proposed = s
        return { _ ->
            // Sans les verrous des réglages : c'est le but de la commande. La fermeture remet les réglages d'origine.
            graph.settingsRepo.set(proposed)
            Reply(true, "Réglages modifiés :\n" + SettingsCodec.encode(proposed))
        }
    }

    private fun overlay(x: Bundle): (DevSession.State) -> Reply {
        val variant = x.getString("variant") ?: throw IllegalArgumentException("paramètre variant manquant : night, quota, jokers ou notrecord")
        require(variant in VARIANTS) { "variante inconnue « $variant » : night, quota, jokers ou notrecord" }
        return { _ ->
            val s = service
            if (s == null) Reply(false, "Refusé : service d'accessibilité inactif, l'écran de blocage ne peut pas s'afficher")
            else {
                s.showDevOverlay(variant)
                Reply(true, "Écran de blocage « $variant » affiché jusqu'à « Quitter » ou la fin de la session")
            }
        }
    }

    // ---- sans session ----

    private fun capture(): Reply {
        graph.capture.request(0, graph.clock.now().toEpochMilli())
        service?.reevaluate()
        return Reply(true, "Capture demandée : le prochain écran d'Instagram ou de X analysé est enregistré dans files/captures/")
    }

    private fun export(): Reply {
        val stamp = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH-mm-ss").format(Instant.now().atZone(ZoneId.systemDefault()))
        // Un seul export gardé sur le téléphone : le précédent, déjà récupéré, est supprimé.
        File(context.filesDir, "export").deleteRecursively()
        // Un seul export gardé sur le téléphone : le précédent, déjà récupéré, est supprimé.
        File(context.filesDir, "export").deleteRecursively()
        // Un seul export gardé sur le téléphone : le précédent, déjà récupéré, est supprimé.
        File(context.filesDir, "export").deleteRecursively()
        // Un seul export gardé sur le téléphone : le précédent, déjà récupéré, est supprimé.
        File(context.filesDir, "export").deleteRecursively()
        val dir = File(context.filesDir, "export/$stamp").apply { mkdirs() }
        // Point de contrôle du journal WAL : sans lui, la copie de rehab.db serait incomplète.
        graph.db.openHelper.writableDatabase.query("PRAGMA wal_checkpoint(FULL)").use { it.moveToFirst() }
        val dbFile = context.getDatabasePath("rehab.db")
        listOf(dbFile, File(dbFile.path + "-wal"), File(dbFile.path + "-shm")).filter { it.exists() }.forEach { it.copyTo(File(dir, it.name), overwrite = true) }
        val prefsDir = File(context.applicationInfo.dataDir, "shared_prefs")
        prefsDir.listFiles()?.forEach { it.copyTo(File(dir, "shared_prefs/${it.name}"), overwrite = true) }
        File(dir, "settings.json").writeText(SettingsCodec.encode(graph.settingsRepo.get()))
        val files = dir.walkTopDown().filter { it.isFile }.map { it.relativeTo(dir).path.replace('\\', '/') }.sorted().toList()
        return Reply(true, "Export : files/export/$stamp\n" + files.joinToString("\n") { "  $it" } +
            "\nRécupération : adb exec-out run-as rehab.app tar -cf - -C files/export $stamp > export.tar")
    }

    fun state(): String {
        val now = graph.clock.now()
        val zone = graph.clock.zone()
        val settings = graph.settingsRepo.get()
        val s = session.state()
        val decision = graph.policy.evaluate(now)
        val unlock = graph.unlock.activeUnlock(now)
        val quota = graph.policy.quotaStatus(now)
        val streak = graph.streak.summary(now)
        val night = graph.schedule.activeNight(now)
        val last = graph.detectionState.last.value
        val jokersLeft = (settings.jokersPerDay - graph.unlock.jokersUsed(graph.schedule.dayOf(now))).coerceAtLeast(0)
        val press = when (val p = graph.unlock.preview(now)) {
            is PressOutcome.Joker -> "joker (${p.remainingAfter} restant(s) après)"
            is PressOutcome.Relapse -> if (s != null) "relapse, impossible pendant une session" else "relapse"
        }
        val sessionLine = if (s == null && session.closingPending()) {
            "fermeture en cours (interrompue, elle est retentée ; « close » la relance)"
        } else if (s == null) {
            "aucune" + (session.lastClosure()?.let { " (dernière fermeture : ${CLOSURES.getValue(it)})" } ?: "")
        } else buildList {
            add("ouverte · ${s.project}")
            add("fermeture prévue ${realTime(s.expiresAtMillis)} sans renouvellement")
            if (s.suspended) add("blocage suspendu")
            val forced = listOfNotNull(
                s.forcedNightUntilMillis.takeIf { it != 0L }?.let { "nuit jusqu'à " + Instant.ofEpochMilli(it).atZone(zone).format(HM) },
                s.forcedQuotaUntilMillis.takeIf { it != 0L }?.let { "quota jusqu'à " + Instant.ofEpochMilli(it).atZone(zone).format(HM) },
                "jokers épuisés".takeIf { s.forceJokersExhausted }, "hors record".takeIf { s.forceNotRecord })
            if (forced.isNotEmpty()) add("conditions forcées : " + forced.joinToString(", "))
            if (s.offsetMillis != 0L) add("heure décalée de +${s.offsetMillis / 60_000} min")
            add("lignes de test : ${graph.usageLog.countTest() + graph.eventLog.countTest()}")
        }.joinToString(" · ")
        val locks = buildList {
            night?.let { add("nuit du ${it.row.dayOfWeek} jusqu'à ${it.end.atZone(zone).format(HM)}") }
            quota.unlockAt?.let { add("quota jusqu'à ${it.atZone(zone).format(HM)}") }
        }.ifEmpty { listOf("aucun") }.joinToString(" · ")
        return buildString {
            appendLine("Rehab · état")
            appendLine("Session : $sessionLine")
            appendLine("Service d'accessibilité : " + if (graph.serviceState.connected.value) "actif" else "inactif")
            appendLine("Heure de l'app : ${appTime()}" + if (s?.offsetMillis ?: 0L != 0L) " (réelle : ${realTime(System.currentTimeMillis())})" else "")
            appendLine("Blocage : " + DebugText.decision(decision, unlock, quota.perWindow, zone))
            appendLine("Appui long : $press")
            appendLine("Jokers : $jokersLeft/${settings.jokersPerDay} restants")
            appendLine("Série : ${streak.current} · record ${streak.best} · " + if (streak.inRecord) "record en cours" else "hors record")
            appendLine("Quota : " + quota.perWindow.joinToString(" · ") { "${it.window.duration.toMinutes()} min : ${it.used.toMinutes()}/${it.window.cap.toMinutes()} min" + if (it.exceeded) " atteint" else "" }.ifEmpty { "aucune fenêtre" })
            appendLine("Verrous : $locks")
            appendLine("Dernière détection : " + (last?.let { "${it.packageName} ${it.appVersion} · ${it.screenId ?: "inconnu"} · cible ${it.target ?: "aucune"} · il y a ${DebugText.ago(now.toEpochMilli(), it.atMillis)}" } ?: "aucune"))
            appendLine("Premier lancement : " + if (graph.uiPrefs.getBoolean(AppGraph.ONBOARDING_DONE, false)) "terminé" else "à faire")
            append("Réglages : " + SettingsCodec.encode(settings))
        }
    }

    // ---- paramètres ----

    private fun appTime() = graph.clock.now().atZone(graph.clock.zone()).format(DATE_TIME)
    private fun realTime(millis: Long) = Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()).format(HM)

    private fun bool(x: Bundle, key: String, default: Boolean): Boolean = when (val v = x.get(key)) {
        null -> default
        is Boolean -> v
        is String -> v.toBooleanStrictOrNull() ?: throw IllegalArgumentException("$key : true ou false attendu")
        else -> throw IllegalArgumentException("$key : true ou false attendu")
    }

    private fun long(x: Bundle, key: String): Long = when (val v = x.get(key)) {
        is Int -> v.toLong()
        is Long -> v
        is String -> v.toLongOrNull() ?: throw IllegalArgumentException("$key : nombre entier attendu")
        null -> throw IllegalArgumentException("paramètre $key manquant")
        else -> throw IllegalArgumentException("$key : nombre entier attendu")
    }

    private fun int(x: Bundle, key: String): Int = long(x, key).let {
        require(it in Int.MIN_VALUE..Int.MAX_VALUE) { "$key hors limites" }
        it.toInt()
    }

    private fun positive(x: Bundle, key: String): Long = long(x, key).also { require(it > 0) { "$key doit être supérieur à 0" } }

    /** « 30/5,360/30 » : durée/plafond en minutes, fenêtres séparées par des virgules ; « aucune » : pas de quota. */
    private fun parseQuota(text: String): List<QuotaWindow> {
        if (text.trim() == "aucune") return emptyList()
        return text.split(',').map { part ->
            val (d, c) = part.trim().split('/').map { it.trim().toLongOrNull() ?: throw IllegalArgumentException("quota : « 30/5,360/30 » attendu") }
                .takeIf { it.size == 2 } ?: throw IllegalArgumentException("quota : « 30/5,360/30 » attendu")
            runCatching { QuotaWindow(Duration.ofMinutes(d), Duration.ofMinutes(c)) }.getOrElse { throw IllegalArgumentException("quota $part : ${it.message}") }
        }
    }

    /** « MONDAY,2300,0730 » (sans deux-points : adb les interprète) ; « ALL,2300,0730 » pour les sept jours. */
    private fun parseNight(text: String): Map<DayOfWeek, NightWindow> {
        val parts = text.split(',').map { it.trim() }
        require(parts.size == 3) { "night : « MONDAY,2300,0730 » ou « ALL,2300,0730 » attendu" }
        fun time(t: String): LocalTime = runCatching { LocalTime.of(t.substring(0, 2).toInt(), t.substring(2, 4).toInt()) }
            .getOrElse { throw IllegalArgumentException("night : heure « $t » invalide, HHmm attendu") }
        val w = NightWindow(time(parts[1]), time(parts[2]))
        val days = if (parts[0].uppercase() == "ALL") DayOfWeek.entries
        else listOf(runCatching { DayOfWeek.valueOf(parts[0].uppercase()) }.getOrElse { throw IllegalArgumentException("night : jour « ${parts[0]} » inconnu") })
        return days.associateWith { w }
    }

    companion object {
        private val HM = DateTimeFormatter.ofPattern("HH:mm")
        private val DATE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
        val VARIANTS = setOf("night", "quota", "jokers", "notrecord")
        private val WITHOUT_SESSION = setOf("help", "state", "export", "capture")
        private val COMMANDS = WITHOUT_SESSION + setOf("open", "renew", "close", "suspend", "force", "fill", "shift", "settings", "overlay", "onboarding", "notify")
        private val CLOSURES = mapOf(
            DevSession.Closure.COMMAND to "par commande",
            DevSession.Closure.USER to "par Maxime",
            DevSession.Closure.EXPIRED to "expirée",
        )

        /** Blocage affiché par une variante de la commande overlay. */
        fun variantDecision(variant: String, now: Instant): Decision.Block = when (variant) {
            "night" -> Decision.Block(BlockReason.Night, now.plus(DevOverrides.FORCED_NIGHT_LENGTH))
            else -> Decision.Block(BlockReason.Quota, now.plus(DevOverrides.FORCED_QUOTA_LENGTH))
        }

        val HELP = """
            Rehab · mode développeur. Commandes appelables seulement depuis adb :
              adb shell content call --uri content://rehab.app.dev --method <commande> [--extra <nom>:<type>:<valeur> …]
            Types : s (texte), i (entier), l (entier long), b (true/false).

            Hors session aussi :
              help                                   cette aide
              state                                  état complet : session, réglages, verrous, blocage, jokers, série, quota, détection
              export                                 copie la base et les réglages dans files/export/<date> (récupération : voir la réponse)
              capture                                enregistre le prochain écran d'Instagram ou de X analysé

            Session (une seule à la fois ; chaque commande la prolonge de 15 min, heure réelle ; sans commande pendant
            15 min elle se ferme seule et tout est annulé) :
              open      --extra project:s:Verso      ouvre une session au nom du projet
              renew                                  prolonge la session
              close                                  ferme la session : tout ce qui s'est passé pendant elle est annulé
              suspend   [--extra on:b:false]         suspend le blocage (nuit et quota), ou le rétablit
              force     --extra condition:s:night [--extra on:b:false]
                                                     force une condition : night, quota, jokers (épuisés), notrecord (hors record)
              fill      --extra minutes:i:20         ajoute N minutes d'usage fictif au quota
              shift     --extra minutes:l:4320       avance l'heure vue par l'app (0 : heure réelle) ; jamais celle du téléphone
              settings  [--extra jokers:i:0] [--extra joker_min:i:5] [--extra relapse_min:i:15] [--extra hold_s:i:10]
                        [--extra quota:s:30/5,360/30] [--extra night:s:ALL,2300,0730] [--extra json:s:<json>]
                                                     modifie les réglages sans les verrous
              overlay   --extra variant:s:night      affiche l'écran de blocage (night, quota, jokers, notrecord) jusqu'à « Quitter »
              onboarding                             relance le premier lancement
              notify                                 envoie la notification « Règles à mettre à jour »

            Pendant une session : aucun relapse possible, un joker est un joker de test ; Maxime voit un bandeau et une
            notification, et peut fermer la session. Après « Session fermée par Maxime », ne pas en rouvrir une.
        """.trimIndent()
    }
}
