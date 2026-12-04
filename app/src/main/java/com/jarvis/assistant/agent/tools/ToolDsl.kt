package com.jarvis.assistant.agent.tools

import com.jarvis.assistant.permissions.Capability

class ParamsBuilder {
    internal val params = mutableListOf<Param>()
    fun text(name: String, desc: String, required: Boolean = true, maxLength: Int = 500) {
        params += Param(name, desc, ParamType.Text(maxLength), required)
    }
    fun choice(name: String, desc: String, values: List<String>, required: Boolean = true) {
        params += Param(name, desc, ParamType.Text(64, values), required)
    }
    fun int(name: String, desc: String, min: Long, max: Long, required: Boolean = true) {
        params += Param(name, desc, ParamType.Integer(min, max), required)
    }
    fun bool(name: String, desc: String, required: Boolean = true) {
        params += Param(name, desc, ParamType.Bool, required)
    }
    fun list(name: String, desc: String, required: Boolean = true, maxItems: Int = 10) {
        params += Param(name, desc, ParamType.TextList(maxItems), required)
    }
}

fun spec(
    name: String,
    label: String,
    description: String,
    risk: Risk,
    vararg caps: Capability,
    params: ParamsBuilder.() -> Unit = {},
): ToolSpec = ToolSpec(name, description, ParamsBuilder().apply(params).params, risk, caps.toSet(), label)

/** Convenience base for tools defined with lambdas. */
open class SimpleTool(
    override val spec: ToolSpec,
    private val previewFn: (suspend (ToolArgs, ToolContext) -> PreviewOutcome)? = null,
    private val confirmWhen: ((ToolArgs) -> Boolean)? = null,
    private val run: suspend (ToolArgs, ToolContext) -> ToolResult,
) : Tool {
    override fun needsConfirmation(args: ToolArgs): Boolean = confirmWhen?.invoke(args) ?: super.needsConfirmation(args)

    override suspend fun preview(args: ToolArgs, ctx: ToolContext): PreviewOutcome =
        previewFn?.invoke(args, ctx) ?: super.preview(args, ctx)

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult = run(args, ctx)
}
