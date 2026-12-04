package com.jarvis.assistant

import android.content.Context
import com.jarvis.assistant.agent.AgentOrchestrator
import com.jarvis.assistant.agent.tools.PermissionPolicy
import com.jarvis.assistant.agent.tools.ToolRegistry
import com.jarvis.assistant.agent.tools.impl.CallTools
import com.jarvis.assistant.agent.tools.impl.CommunicationTools
import com.jarvis.assistant.agent.tools.impl.DeviceTools
import com.jarvis.assistant.agent.tools.impl.PersonalTools
import com.jarvis.assistant.agent.tools.impl.ScreenTools
import com.jarvis.assistant.automation.ModeManager
import com.jarvis.assistant.automation.Notifier
import com.jarvis.assistant.data.JarvisDatabase
import com.jarvis.assistant.data.SecureStore
import com.jarvis.assistant.data.SettingsRepository
import com.jarvis.assistant.device.ContactResolver
import com.jarvis.assistant.llm.ProviderRegistry
import com.jarvis.assistant.permissions.CapabilityChecker
import com.jarvis.assistant.telecom.CallController
import com.jarvis.assistant.telecom.CallCoordinator
import com.jarvis.assistant.voice.VoiceSessionManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/** Manual dependency graph. One instance per process, owned by [JarvisApp]. */
class AppContainer(context: Context) {
    val app: Context = context.applicationContext
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .build()

    val db = JarvisDatabase.create(app)
    val settings = SettingsRepository(app)
    val secrets = SecureStore(app)
    val capabilities = CapabilityChecker(app)
    val policy = PermissionPolicy(capabilities)
    val notifier = Notifier(app)
    val modes = ModeManager(app)
    val contacts = ContactResolver(app, db.memory())
    val callController = CallController(app)
    val providers = ProviderRegistry(http, settings, secrets)

    val tools = ToolRegistry().apply {
        (CommunicationTools.all() + CallTools.all() + DeviceTools.all() + ScreenTools.all() + PersonalTools.all()).forEach { register(it) }
    }

    val agent = AgentOrchestrator(this, scope)
    val voice = VoiceSessionManager(this)
    val calls = CallCoordinator(this, scope)
    val callAssistant = com.jarvis.assistant.telecom.CallAssistant(this)
}
