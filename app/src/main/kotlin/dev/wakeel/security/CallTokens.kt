package dev.wakeel.security

import com.fasterxml.jackson.databind.ObjectMapper
import dev.wakeel.config.WakeelConfig
import io.micronaut.context.exceptions.ConfigurationException
import jakarta.inject.Singleton
import java.security.MessageDigest
import java.time.Clock
import java.time.Duration
import java.util.Base64
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** What a caller may do. A token carries only the scopes its holder needs. */
enum class Scope {
    /** Read a business's services, staff, hours and open slots. */
    PUBLIC_READ,
    BOOK,
    /** Look up, move or cancel a booking, given its code and the client's email. */
    MANAGE_BOOKING,
    WAITLIST,
    /** Claim a waitlist offer, given its token. */
    OFFER,
    /** Propose a refund, fee or deposit for the owner to decide. Never execute one. */
    PROPOSE,
    /** Everything the owner's dashboard does. */
    OWNER,
    /** Resolve a public slug to a business. Needs no business. */
    DIRECTORY,
    ;

    companion object {
        val AGENT = setOf(PUBLIC_READ, BOOK, MANAGE_BOOKING, WAITLIST, PROPOSE)
        val OWNER_ALL = values().toSet() - DIRECTORY
    }
}

/** Who is calling, for which business. Set by [TokenInterceptor] after the token checks out. */
data class CallIdentity(val businessId: UUID?, val scopes: Set<Scope>, val actor: String) {
    fun business(): UUID = businessId ?: throw Refused("This call needs a business")
}

class Refused(message: String) : RuntimeException(message)

/**
 * Short-lived, HMAC-signed tokens for service calls: `base64url(json).base64url(hmac-sha256)`.
 * The agent gets one per message for one business; the dashboard gets one per request for the
 * signed-in owner's business. The services trust nothing else about who is calling.
 */
@Singleton
class CallTokens(config: WakeelConfig, private val clock: Clock) {
    private val key: ByteArray = config.callTokenSecret.toByteArray().also {
        if (it.size < 32) throw ConfigurationException("WAKEEL_CALL_TOKEN_SECRET must be at least 32 characters")
    }
    private val json = ObjectMapper()
    private val enc = Base64.getUrlEncoder().withoutPadding()
    private val dec = Base64.getUrlDecoder()

    fun issue(businessId: UUID?, scopes: Set<Scope>, actor: String, ttl: Duration = Duration.ofMinutes(5)): String {
        require(scopes.isNotEmpty())
        val payload = mapOf(
            "b" to businessId?.toString(),
            "s" to scopes.map { it.name }.sorted(),
            "a" to actor,
            "e" to clock.instant().plus(ttl).epochSecond,
        )
        val body = enc.encodeToString(json.writeValueAsBytes(payload))
        return "$body.${enc.encodeToString(sign(body))}"
    }

    /** The identity in a token, or null if it is malformed, forged or expired. */
    fun verify(token: String?): CallIdentity? {
        if (token.isNullOrBlank() || token.length > 2048) return null
        val parts = token.split('.')
        if (parts.size != 2) return null
        val given = runCatching { dec.decode(parts[1]) }.getOrNull() ?: return null
        if (!MessageDigest.isEqual(given, sign(parts[0]))) return null
        val node = runCatching { json.readTree(dec.decode(parts[0])) }.getOrNull() ?: return null
        if (node.path("e").asLong(0) < clock.instant().epochSecond) return null
        val scopes = node.path("s").mapNotNull { s -> Scope.values().firstOrNull { it.name == s.asText() } }.toSet()
        if (scopes.isEmpty()) return null
        val business = node.path("b").takeIf { it.isTextual }?.let { runCatching { UUID.fromString(it.asText()) }.getOrNull() }
        return CallIdentity(business, scopes, node.path("a").asText("unknown"))
    }

    private fun sign(body: String): ByteArray =
        Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(body.toByteArray())
}
