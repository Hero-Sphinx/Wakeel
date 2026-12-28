package dev.wakeel.owner

import at.favre.lib.crypto.bcrypt.BCrypt
import dev.wakeel.db.jooq.Tables.OWNERS
import dev.wakeel.http.LOGIN_FAILURES_ALLOWED
import dev.wakeel.http.LOGIN_WINDOW_SECONDS
import dev.wakeel.http.RateLimiter
import dev.wakeel.http.loginKey
import io.micronaut.http.HttpRequest
import io.micronaut.security.authentication.AuthenticationFailureReason
import io.micronaut.security.authentication.AuthenticationRequest
import io.micronaut.security.authentication.AuthenticationResponse
import io.micronaut.security.authentication.provider.HttpRequestExecutorAuthenticationProvider
import jakarta.inject.Singleton
import org.jooq.DSLContext

/** Owner sign-in: email and bcrypt password. Unknown emails cost the same time as wrong passwords. */
@Singleton
class OwnerAuth<B>(private val dsl: DSLContext, private val limiter: RateLimiter) : HttpRequestExecutorAuthenticationProvider<B> {
    override fun authenticate(request: HttpRequest<B>?, auth: AuthenticationRequest<String, String>): AuthenticationResponse {
        // Only failures count: an owner who signs in often is never locked out, a guesser is.
        val key = loginKey(request?.let { limiter.ip(it) } ?: "unknown")
        if (limiter.count(key, LOGIN_WINDOW_SECONDS) >= LOGIN_FAILURES_ALLOWED) return AuthenticationResponse.failure(AuthenticationFailureReason.ACCOUNT_LOCKED)
        val email = auth.identity.trim().lowercase()
        val owner = dsl.selectFrom(OWNERS).where(OWNERS.EMAIL.eq(email)).fetchOne()
        val ok = BCrypt.verifyer().verify(auth.secret.toCharArray(), owner?.passwordHash ?: DUMMY).verified
        if (owner == null || !ok) {
            limiter.allow(key, LOGIN_FAILURES_ALLOWED, LOGIN_WINDOW_SECONDS)
            return AuthenticationResponse.failure(AuthenticationFailureReason.CREDENTIALS_DO_NOT_MATCH)
        }
        // Successes don't wipe the failures: the demo password is public, so that would let a guesser reset the count.
        return AuthenticationResponse.success(owner.email, listOf("owner"), mapOf("businessId" to owner.businessId.toString(), "name" to owner.name))
    }

    companion object {
        private val DUMMY: String = BCrypt.withDefaults().hashToString(12, "not-a-real-password".toCharArray())
        fun hash(password: String): String = BCrypt.withDefaults().hashToString(12, password.toCharArray())
    }
}
