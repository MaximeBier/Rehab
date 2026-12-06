package rehab.app

import android.app.Application
import rehab.app.di.AppGraph
import rehab.app.dev.DevNotifier
import rehab.app.service.AndroidRulesNotifier

class RehabApp : Application() {
    lateinit var graph: AppGraph
        private set

    override fun onCreate() {
        super.onCreate()
        graph = AppGraph(this)
        AndroidRulesNotifier.createChannel(this)
        DevNotifier.createChannel(this)
        // Mode développeur : reprend une fermeture interrompue, ferme une session expirée (hors fil principal : Room).
        Thread({ graph.session.recoverAtStartup() }, "rehab-dev-recover").start()
    }
}
