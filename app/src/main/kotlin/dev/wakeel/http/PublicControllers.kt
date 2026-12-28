package dev.wakeel.http

import com.google.protobuf.Empty
import dev.wakeel.agent.ChatReply
import dev.wakeel.agent.ChatService
import dev.wakeel.config.WakeelConfig
import dev.wakeel.seed.DemoSeed.Companion.DEMO_OWNER
import dev.wakeel.grpc.Stubs
import dev.wakeel.grpc.Tenants
import dev.wakeel.grpc.toInstant
import dev.wakeel.proto.ClaimOfferRequest
import dev.wakeel.proto.OfferView
import dev.wakeel.security.Scope
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.MediaType
import io.micronaut.http.annotation.Body
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.http.annotation.Post
import io.micronaut.http.annotation.Produces
import io.micronaut.scheduling.TaskExecutors
import io.micronaut.scheduling.annotation.ExecuteOn
import io.micronaut.security.annotation.Secured
import io.micronaut.security.rules.SecurityRule
import io.micronaut.serde.annotation.Serdeable
import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Size

@Serdeable
data class ChatRequest(
    @field:Size(max = 64) val conversationId: String? = null,
    @field:NotBlank @field:Size(max = 64) @field:Pattern(regexp = "^[A-Za-z0-9_-]+$") val clientMessageId: String,
    @field:NotBlank @field:Size(max = 1000) val message: String,
)

@Serdeable
data class ChatResponse(val conversationId: String, val reply: String)

/** The customer chat. Anonymous by design; rate limited per address and per business. */
@Controller("/api/chat")
@Secured(SecurityRule.IS_ANONYMOUS)
@ExecuteOn(TaskExecutors.BLOCKING)
open class ChatController(private val chat: ChatService, private val limiter: RateLimiter) {
    @Post("/{slug}")
    open fun send(slug: String, @Valid @Body body: ChatRequest, request: HttpRequest<*>): HttpResponse<*> {
        if (!limiter.allow("chat:${limiter.ip(request)}", 20, 300) || !limiter.allow("chat-biz:$slug", 600, 3600)) {
            return error(HttpStatus.TOO_MANY_REQUESTS, "That's a lot of messages. Please wait a few minutes and try again.")
        }
        val r: ChatReply = chat.handle(slug, body.conversationId, body.clientMessageId, body.message.trim())
        return HttpResponse.ok(ChatResponse(r.conversationId, r.reply))
    }
}

/** What anyone may see about a business: its name, services and hours. Anonymous by design. */
@Controller("/api/public")
@Secured(SecurityRule.IS_ANONYMOUS)
@ExecuteOn(TaskExecutors.BLOCKING)
class PublicController(private val tenants: Tenants, private val stubs: Stubs, private val config: WakeelConfig) {
    /** The demo owner's sign-in, shown on the login page. Only exists when the demo data is on. */
    @Get("/demo")
    fun demo(): HttpResponse<*> =
        if (config.seedDemo && config.demoPassword.isNotBlank()) HttpResponse.ok(mapOf("ownerEmail" to DEMO_OWNER, "password" to config.demoPassword, "slug" to "noor-hair"))
        else error(HttpStatus.NOT_FOUND, "There's no demo on this site.")

    @Get("/{slug}")
    fun business(slug: String): Map<String, Any?> {
        val s = stubs.scheduling(tenants.token(slug, setOf(Scope.PUBLIC_READ), "public"))
        val b = s.getBusiness(Empty.getDefaultInstance())
        return mapOf(
            "name" to b.name, "slug" to b.slug, "timeZone" to b.timeZone,
            "services" to s.listServices(Empty.getDefaultInstance()).servicesList.filter { it.active }
                .map { mapOf("name" to it.name, "minutes" to it.durationMinutes, "priceCents" to it.priceCents) },
            "hours" to s.listHours(Empty.getDefaultInstance()).hoursList.map { mapOf("weekday" to it.weekday, "opens" to it.opens, "closes" to it.closes) },
        )
    }
}

/** Waitlist offer links from emails. The token in the link is the only credential. Anonymous by design. */
@Controller("/api/offers")
@Secured(SecurityRule.IS_ANONYMOUS)
@ExecuteOn(TaskExecutors.BLOCKING)
class OfferController(private val tenants: Tenants, private val stubs: Stubs, private val limiter: RateLimiter) {
    @Get("/{slug}/{token}")
    fun view(slug: String, token: String, request: HttpRequest<*>): HttpResponse<*> = guard(request, token) {
        offer(stubs.waitlist(tenants.token(slug, setOf(Scope.OFFER), "client")).viewOffer(ClaimOfferRequest.newBuilder().setToken(token).build()))
    }

    @Post("/{slug}/{token}/claim")
    fun claim(slug: String, token: String, request: HttpRequest<*>): HttpResponse<*> = guard(request, token) {
        offer(stubs.waitlist(tenants.token(slug, setOf(Scope.OFFER), "client")).claimOffer(ClaimOfferRequest.newBuilder().setToken(token).build()))
    }

    private fun guard(request: HttpRequest<*>, token: String, body: () -> Map<String, Any?>): HttpResponse<*> {
        if (!limiter.allow("offer:${limiter.ip(request)}", 30, 300)) return error(HttpStatus.TOO_MANY_REQUESTS, "Too many tries. Please wait a few minutes.")
        if (!token.matches(Regex("^[A-Za-z0-9_-]{20,100}$"))) return error(HttpStatus.NOT_FOUND, "This offer link isn't valid.")
        return HttpResponse.ok(body())
    }

    private fun offer(o: OfferView) = mapOf(
        "status" to o.status, "service" to o.serviceName, "when" to o.localTime, "expiresAt" to o.expiresAt.toInstant().toString(),
        "booking" to if (o.hasBooking()) mapOf("code" to o.booking.code, "when" to o.booking.localTime, "with" to o.booking.staffName) else null,
    )
}

/** Liveness for Kubernetes and uptime pingers, which send HEAD. Anonymous by design. */
@Controller("/health")
@Secured(SecurityRule.IS_ANONYMOUS)
class HealthController {
    @Get
    @Produces(MediaType.APPLICATION_JSON)
    fun get() = mapOf("status" to "UP")
}

/** Serves the single-page app for its routes. Anonymous by design: the pages hold no data. */
@Controller
@Secured(SecurityRule.IS_ANONYMOUS)
class SpaController {
    private val index: String? = javaClass.getResourceAsStream("/public/index.html")?.use { String(it.readAllBytes()) }

    @Get("/")
    @Produces(MediaType.TEXT_HTML)
    fun root() = page()

    @Get("/b/{+path}")
    @Produces(MediaType.TEXT_HTML)
    fun chat(path: String) = page()

    @Get("/offer/{+path}")
    @Produces(MediaType.TEXT_HTML)
    fun offer(path: String) = page()

    @Get("/owner{/path:.*}")
    @Produces(MediaType.TEXT_HTML)
    fun owner(path: String?) = page()

    private fun page(): HttpResponse<String> =
        HttpResponse.ok(index ?: "<!doctype html><title>Wakeel</title><p>The web app isn't built. Run npm run build in web/.</p>")
            .header("Cache-Control", "no-cache")
}
