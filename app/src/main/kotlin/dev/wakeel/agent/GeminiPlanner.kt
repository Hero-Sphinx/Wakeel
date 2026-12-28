package dev.wakeel.agent

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ObjectNode
import dev.wakeel.config.GeminiConfig
import jakarta.inject.Singleton
import org.slf4j.LoggerFactory
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

/**
 * The only place Wakeel talks to Gemini. It uses function calling: the model never touches the
 * database, it can only ask for one of the tools, and the services decide whether that is allowed.
 */
@Singleton
open class GeminiPlanner(private val config: GeminiConfig) : Planner {
    private val log = LoggerFactory.getLogger(GeminiPlanner::class.java)
    private val json = ObjectMapper()
    private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build()

    override fun next(system: String, history: List<Turn>, tools: List<ToolSpec>): Step {
        if (config.apiKey.isBlank()) throw PlannerUnavailable()
        val body = json.createObjectNode().apply {
            putObject("systemInstruction").putArray("parts").addObject().put("text", system)
            val contents = putArray("contents")
            history.forEach { contents.add(content(it)) }
            putArray("tools").addObject().set<JsonNode>("functionDeclarations", json.valueToTree(tools.map {
                // A tool without arguments is sent without a schema: Gemini rejects an empty object.
                val props = it.parameters["properties"] as? Map<*, *>
                if (props.isNullOrEmpty()) mapOf("name" to it.name, "description" to it.description)
                else mapOf("name" to it.name, "description" to it.description, "parameters" to it.parameters)
            }))
            putObject("generationConfig").put("temperature", 0.2)
        }
        val reply = post(body)
        val content = reply.path("candidates").path(0).path("content")
        val parts = content.path("parts")
        val calls = parts.filter { it.has("functionCall") }.map {
            val fc = it["functionCall"]
            @Suppress("UNCHECKED_CAST")
            ToolCall(fc.path("name").asText(), json.convertValue(fc.path("args"), Map::class.java) as Map<String, Any?>? ?: emptyMap())
        }
        if (calls.isNotEmpty()) return Step.Call(calls, content)
        val text = parts.filter { it.has("text") && !it.path("thought").asBoolean(false) }.joinToString("") { it["text"].asText() }.trim()
        return Step.Reply(text.ifBlank { "Sorry, I didn't catch that. Could you say it another way?" })
    }

    private fun content(turn: Turn): JsonNode = when (turn) {
        is Turn.Customer -> text("user", turn.text)
        is Turn.Agent -> text("model", turn.text)
        is Turn.Calls -> turn.raw ?: json.createObjectNode().apply {
            put("role", "model")
            val parts = putArray("parts")
            turn.calls.forEach { c -> parts.addObject().putObject("functionCall").put("name", c.name).set<JsonNode>("args", json.valueToTree(c.args)) }
        }
        is Turn.Results -> json.createObjectNode().apply {
            put("role", "user")
            val parts = putArray("parts")
            turn.results.forEach { r ->
                parts.addObject().putObject("functionResponse").put("name", r.name).set<JsonNode>("response", json.valueToTree(r.result))
            }
        }
    }

    private fun text(role: String, text: String): ObjectNode = json.createObjectNode().apply {
        put("role", role)
        putArray("parts").addObject().put("text", text)
    }

    private fun post(body: JsonNode): JsonNode {
        val request = HttpRequest.newBuilder(URI.create("https://generativelanguage.googleapis.com/v1beta/models/${config.model}:generateContent"))
            .header("Content-Type", "application/json")
            .header("x-goog-api-key", config.apiKey)
            .timeout(Duration.ofSeconds(30))
            .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)))
            .build()
        var last: Exception? = null
        repeat(2) { attempt ->
            try {
                val res = http.send(request, HttpResponse.BodyHandlers.ofString())
                when {
                    res.statusCode() == 200 -> return json.readTree(res.body())
                    res.statusCode() == 429 -> throw PlannerBusy()
                    res.statusCode() >= 500 -> last = IllegalStateException("Gemini ${res.statusCode()}")
                    else -> {
                        log.error("Gemini refused the request: {} {}", res.statusCode(), res.body().take(500))
                        throw PlannerBusy()
                    }
                }
            } catch (e: PlannerBusy) {
                throw e
            } catch (e: Exception) {
                last = e
            }
            if (attempt == 0) Thread.sleep(800)
        }
        log.warn("Gemini unavailable", last)
        throw PlannerBusy(last)
    }
}
