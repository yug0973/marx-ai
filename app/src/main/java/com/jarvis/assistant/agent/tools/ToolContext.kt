package com.jarvis.assistant.agent.tools

import android.content.Context
import com.jarvis.assistant.AppContainer

/** Everything a tool may use. Tools never receive the LLM client. */
class ToolContext(
    val app: Context,
    val container: AppContainer,
    val origin: Origin,
)
