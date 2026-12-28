package dev.wakeel.support

import com.fasterxml.jackson.databind.ObjectMapper
import io.micronaut.runtime.server.EmbeddedServer
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse

data class Res(val status: Int, val body: String, val headers: java.net.http.HttpHeaders) {
    @Suppress("UNCHECKED_CAST")
    val json: Map<String, Any?> get() = ObjectMapper().readValue(body, Map::class.java) as Map<String, Any?>
}

/** A plain HTTP client against the running test server; errors come back as responses, not exceptions. */
class Http(server: EmbeddedServer) {
    private val base = server.url.toString().trimEnd('/')
    private val client = HttpClient.newHttpClient()
    private val mapper = ObjectMapper()
    var cookie: String? = null
    /** Sent with every request, e.g. the proxy's headers. */
    val headers = mutableMapOf<String, String>()

    fun get(path: String) = send(HttpRequest.newBuilder(URI.create(base + path)).GET())
    fun post(path: String, body: Any? = null, headers: Map<String, String> = emptyMap()): Res {
        val text = when (body) { null -> "{}"; is String -> body; else -> mapper.writeValueAsString(body) }
        val b = HttpRequest.newBuilder(URI.create(base + path)).header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(text))
        headers.forEach { (k, v) -> b.header(k, v) }
        return send(b)
    }

    fun login(email: String, password: String): Res {
        val r = post("/api/login", mapOf("username" to email, "password" to password))
        cookie = r.headers.allValues("set-cookie").firstOrNull { it.startsWith("JWT=") }?.substringBefore(';')
        return r
    }

    fun chat(slug: String, message: String, id: String, conversationId: String? = null) =
        post("/api/chat/$slug", mapOf("clientMessageId" to id, "message" to message, "conversationId" to conversationId))

    private fun send(b: HttpRequest.Builder): Res {
        cookie?.let { b.header("Cookie", it) }
        headers.forEach { (k, v) -> b.header(k, v) }
        val r = client.send(b.build(), HttpResponse.BodyHandlers.ofString())
        return Res(r.statusCode(), r.body(), r.headers())
    }
}
