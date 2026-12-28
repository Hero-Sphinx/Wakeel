package dev.wakeel.agent

import com.fasterxml.jackson.databind.JsonNode

/** A tool the model may call. `parameters` is a JSON Schema object. */
data class ToolSpec(val name: String, val description: String, val parameters: Map<String, Any?>)

data class ToolCall(val name: String, val args: Map<String, Any?>)
data class ToolResult(val name: String, val result: Map<String, Any?>)

/** One entry of what the model sees: earlier messages, then this turn's calls and their results. */
sealed interface Turn {
    data class Customer(val text: String) : Turn
    data class Agent(val text: String) : Turn
    /** The model's own call turn. `raw` is its content exactly as returned, echoed back unchanged. */
    data class Calls(val calls: List<ToolCall>, val raw: JsonNode? = null) : Turn
    data class Results(val results: List<ToolResult>) : Turn
}

sealed interface Step {
    data class Reply(val text: String) : Step
    data class Call(val calls: List<ToolCall>, val raw: JsonNode? = null) : Step
}

/** Decides the agent's next step. Gemini in production; a scripted planner in tests. */
interface Planner {
    fun next(system: String, history: List<Turn>, tools: List<ToolSpec>): Step
}

/** No model is configured. */
class PlannerUnavailable : RuntimeException("Wakeel's assistant isn't switched on yet.")

/** The model is over quota or down. */
class PlannerBusy(cause: Throwable? = null) : RuntimeException("The assistant is busy right now. Please try again in a minute.", cause)

/** The site has answered its daily allowance of customer messages (a cap on the model bill). */
class DailyCapReached : RuntimeException("The demo has answered all the messages it can for today. Please come back tomorrow.")
