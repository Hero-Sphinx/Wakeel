package dev.wakeel.grpc

import dev.wakeel.agent.UnknownBusiness
import dev.wakeel.proto.ResolveRequest
import dev.wakeel.proto.ResolvedBusiness
import dev.wakeel.security.CallTokens
import dev.wakeel.security.Scope
import io.grpc.Status
import io.grpc.StatusRuntimeException
import jakarta.inject.Singleton
import java.util.UUID

/** Turns a public slug into a business, using a token that can do nothing else. */
@Singleton
class Tenants(private val stubs: Stubs, private val tokens: CallTokens) {
    fun resolve(slug: String): ResolvedBusiness {
        if (!slug.matches(Regex("^[a-z0-9-]{3,60}$"))) throw UnknownBusiness()
        return try {
            stubs.directory(tokens.issue(null, setOf(Scope.DIRECTORY), "agent")).resolve(ResolveRequest.newBuilder().setSlug(slug).build())
        } catch (e: StatusRuntimeException) {
            if (e.status.code == Status.Code.NOT_FOUND) throw UnknownBusiness() else throw e
        }
    }

    /** A short-lived token for one request, limited to this business and these scopes. */
    fun token(slug: String, scopes: Set<Scope>, actor: String): String =
        tokens.issue(UUID.fromString(resolve(slug).businessId), scopes, actor)
}
