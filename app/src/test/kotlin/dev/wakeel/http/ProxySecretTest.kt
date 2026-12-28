package dev.wakeel.http

import dev.wakeel.support.Http
import dev.wakeel.support.IntegrationTest
import io.micronaut.runtime.server.EmbeddedServer
import jakarta.inject.Inject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** The deployed shape: Vercel proxies /api to Render and vouches for each visitor's address. */
class ProxySecretTest : IntegrationTest() {
    @Inject lateinit var server: EmbeddedServer
    private lateinit var http: Http

    override fun getProperties(): Map<String, String> = super.getProperties() + mapOf("wakeel.proxy-secret" to SECRET)

    @BeforeEach
    fun client() { http = Http(server) }

    private fun viaProxy(ip: String) = Http(server).apply {
        headers[PROXY_SECRET_HEADER] = SECRET
        headers[CLIENT_IP_HEADER] = ip
    }

    @Test
    fun `calls that skip the proxy are refused, but the health check still answers`() {
        val direct = http.get("/api/public/noor-hair")
        assertEquals(403, direct.status)
        assertEquals("Use the Wakeel website to reach this.", direct.json["error"])
        assertEquals(403, Http(server).apply { headers[PROXY_SECRET_HEADER] = "a-guess" }.get("/api/public/noor-hair").status)
        assertEquals(200, http.get("/health").status)
        assertEquals(200, viaProxy("203.0.113.7").get("/api/public/noor-hair").status)
    }

    @Test
    fun `the lockout follows the visitor's address the proxy vouches for, not the proxy's own`() {
        val guesser = viaProxy("203.0.113.7")
        repeat(LOGIN_FAILURES_ALLOWED) { assertEquals(401, guesser.login("owner@noor.example", "wrong-password").status) }
        assertEquals(429, guesser.login("owner@noor.example", "test-demo-pass-2027").status)
        assertEquals(200, viaProxy("198.51.100.20").login("owner@noor.example", "test-demo-pass-2027").status)
    }

    private companion object { const val SECRET = "test-proxy-secret-0123456789" }
}
