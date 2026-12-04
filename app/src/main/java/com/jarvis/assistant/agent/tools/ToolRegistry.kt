package com.jarvis.assistant.agent.tools

/**
 * The only set of actions the agent can take. There is deliberately no "run shell",
 * "eval", "open arbitrary intent" or "HTTP request" tool. New capabilities are added by
 * registering another [Tool]; the orchestrator and providers need no changes.
 */
class ToolRegistry {
    private val tools = LinkedHashMap<String, Tool>()

    fun register(vararg t: Tool) {
        t.forEach {
            require(it.spec.name !in tools) { "Duplicate tool ${it.spec.name}" }
            tools[it.spec.name] = it
        }
    }

    operator fun get(name: String): Tool? = tools[name]
    val specs: List<ToolSpec> get() = tools.values.map { it.spec }
    val all: Collection<Tool> get() = tools.values
}
