package dev.wakeel.http

import dev.wakeel.config.WakeelConfig
import io.micronaut.http.HttpMethod
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.annotation.RequestFilter
import io.micronaut.http.annotation.ServerFilter
import jakarta.inject.Singleton
import java.net.URI
import java.security.MessageDigest
import java.time.Clock
import java.util.concurrent.ConcurrentHashMap

/**
 * Refuses state-changing API calls from other sites. Browsers always send Origin on a cross-site
 * POST, so a request whose Origin is neither this app nor its own host is turned away.
 */
@ServerFilter("/api/**")
class SameOriginFilter(config: WakeelConfig) {
    private val appOrigin = URI.create(config.baseUrl).let { "${it.scheme}://${it.authority}" }

    @RequestFilter
    fun check(request: HttpRequest<*>): HttpResponse<*>? {
        if (request.method == HttpMethod.GET || request.method == HttpMethod.HEAD || request.method == HttpMethod.OPTIONS) return null
        if (request.headers.get("Sec-Fetch-Site") == "cross-site") return refuse()
        val origin = request.headers.get("Origin") ?: return null
        val host = request.headers.get("Host")
        val ok = origin == appOrigin || (host != null && runCatching { URI.create(origin).authority == host }.getOrDefault(false))
        return if (ok) null else refuse()
    }

    private fun refuse() = error(HttpStatus.FORBIDDEN, "Requests from other sites aren't allowed.")
}

/**
 * When the website proxies the API (Vercel in front of Render), the backend's own address is public too.
 * A call that skipped the proxy could claim any visitor address and dodge the rate limits, so with a
 * proxy secret set, the API answers only calls that carry it.
 */
@ServerFilter("/api/**")
class ProxySecretFilter(private val config: WakeelConfig) {
    @RequestFilter
    fun check(request: HttpRequest<*>): HttpResponse<*>? =
        if (config.proxySecret.isEmpty() || fromProxy(request, config)) null
        else error(HttpStatus.FORBIDDEN, "Use the Wakeel website to reach this.")
}

const val PROXY_SECRET_HEADER = "X-Wakeel-Proxy-Secret"
const val CLIENT_IP_HEADER = "X-Wakeel-Client-Ip"

fun fromProxy(request: HttpRequest<*>, config: WakeelConfig): Boolean {
    val sent = request.headers.get(PROXY_SECRET_HEADER) ?: return false
    return config.proxySecret.isNotEmpty() && MessageDigest.isEqual(sent.toByteArray(), config.proxySecret.toByteArray())
}

/** Turns away sign-ins from an address with too many recent failures, with a message that says so. */
@ServerFilter("/api/login")
class LoginThrottleFilter(private val limiter: RateLimiter) {
    @RequestFilter
    fun check(request: HttpRequest<*>): HttpResponse<*>? =
        if (request.method == HttpMethod.POST && limiter.count(loginKey(limiter.ip(request)), LOGIN_WINDOW_SECONDS) >= LOGIN_FAILURES_ALLOWED) {
            error(HttpStatus.TOO_MANY_REQUESTS, "Too many sign-in tries. Wait 10 minutes and try again.")
        } else null
}

const val LOGIN_FAILURES_ALLOWED = 10
const val LOGIN_WINDOW_SECONDS = 600L
fun loginKey(ip: String) = "login:$ip"

/** A fixed-window counter per key. Enough for one process; each replica counts on its own. */
@Singleton
class RateLimiter(private val clock: Clock, private val config: WakeelConfig) {
    private class Window(val start: Long, var count: Int)
    private val windows = ConcurrentHashMap<String, Window>()

    fun allow(key: String, limit: Int, windowSeconds: Long): Boolean {
        val now = clock.millis()
        if (windows.size > 50_000) windows.entries.removeIf { now - it.value.start > windowSeconds * 1000 }
        val w = windows.compute(key) { _, old -> if (old == null || now - old.start > windowSeconds * 1000) Window(now, 1) else old.apply { count++ } }!!
        return w.count <= limit
    }

    /** How many times the key was counted in the current window, without counting this look. */
    fun count(key: String, windowSeconds: Long): Int {
        val w = windows[key] ?: return 0
        return if (clock.millis() - w.start > windowSeconds * 1000) 0 else w.count
    }

    fun reset() = windows.clear()

    /**
     * The caller's address. Through the website's proxy, the address the proxy vouches for.
     * Otherwise only the last X-Forwarded-For entry, the one the proxy added, is used, and only when configured: clients can forge the rest. */
    fun ip(request: HttpRequest<*>): String {
        if (fromProxy(request, config)) request.headers.get(CLIENT_IP_HEADER)?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        if (config.trustProxy) request.headers.get("X-Forwarded-For")?.split(',')?.lastOrNull()?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        return request.remoteAddress.address?.hostAddress ?: "unknown"
    }
}
