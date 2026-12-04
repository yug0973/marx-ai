package com.jarvis.assistant

import android.app.Application
import com.jarvis.assistant.automation.RoutineScheduler
import kotlinx.coroutines.launch

class JarvisApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        container.agent.speechSink = container.voice
        // Make sure routines are scheduled after updates / data restore.
        container.scope.launch { container.db.routines().enabled().forEach { RoutineScheduler.schedule(this@JarvisApp, it) } }
    }
}
