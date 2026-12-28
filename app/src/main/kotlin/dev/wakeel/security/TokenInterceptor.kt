package dev.wakeel.security

import com.google.protobuf.Message
import com.google.protobuf.util.JsonFormat
import dev.wakeel.audit.AuditLog
import io.grpc.Context
import io.grpc.Contexts
import io.grpc.ForwardingServerCall
import io.grpc.ForwardingServerCallListener
import io.grpc.Metadata
import io.grpc.ServerCall
import io.grpc.ServerCallHandler
import io.grpc.ServerInterceptor
import io.grpc.Status
import jakarta.inject.Singleton

/**
 * Runs before every gRPC handler. It checks the call token against [MethodPolicy] (deny by default),
 * puts the caller's identity in the gRPC context, and audits refusals, every write, and every call
 * the agent makes.
 */
@Singleton
class TokenInterceptor(private val tokens: CallTokens, private val audit: AuditLog) : ServerInterceptor {
    companion object {
        val IDENTITY: Context.Key<CallIdentity> = Context.key("wakeel-identity")
        val AUTHORIZATION: Metadata.Key<String> = Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER)

        /** The verified caller. Only callable inside a gRPC handler. */
        fun identity(): CallIdentity = IDENTITY.get() ?: throw IllegalStateException("no call identity")
    }

    private val printer = JsonFormat.printer().omittingInsignificantWhitespace()

    override fun <Q, R> interceptCall(call: ServerCall<Q, R>, headers: Metadata, next: ServerCallHandler<Q, R>): ServerCall.Listener<Q> {
        val method = call.methodDescriptor.fullMethodName
        val rule = MethodPolicy.ruleFor(method)
        val token = headers.get(AUTHORIZATION)?.removePrefix("Bearer ")?.trim()
        val identity = tokens.verify(token)
        val refusal = when {
            rule == null -> Status.PERMISSION_DENIED.withDescription("Unknown method")
            identity == null -> Status.UNAUTHENTICATED.withDescription("Missing or invalid call token")
            rule.scope !in identity.scopes -> Status.PERMISSION_DENIED.withDescription("Not allowed")
            rule.needsBusiness && identity.businessId == null -> Status.PERMISSION_DENIED.withDescription("This call needs a business")
            else -> null
        }
        if (refusal != null) {
            audit.record(identity?.businessId, identity?.actor ?: "unknown", method, "refused", mapOf("reason" to refusal.description))
            call.close(refusal, Metadata())
            return object : ServerCall.Listener<Q>() {}
        }
        identity!!
        val audited = rule!!.writes || identity.actor == "agent"
        if (!audited) return Contexts.interceptCall(Context.current().withValue(IDENTITY, identity), call, headers, next)

        var request: Any? = null
        var response: Any? = null
        val wrapped = object : ForwardingServerCall.SimpleForwardingServerCall<Q, R>(call) {
            override fun sendMessage(message: R) {
                response = message
                super.sendMessage(message)
            }

            override fun close(status: Status, trailers: Metadata) {
                val outcome = when {
                    status.isOk -> "ok"
                    status.code in setOf(Status.Code.PERMISSION_DENIED, Status.Code.UNAUTHENTICATED) -> "refused"
                    status.code == Status.Code.UNKNOWN || status.code == Status.Code.INTERNAL -> "error"
                    else -> "refused"
                }
                audit.record(
                    identity.businessId,
                    identity.actor,
                    method,
                    outcome,
                    mapOf("request" to json(request), "response" to json(response), "message" to status.description),
                )
                super.close(status, trailers)
            }
        }
        val listener = Contexts.interceptCall(Context.current().withValue(IDENTITY, identity), wrapped, headers, next)
        return object : ForwardingServerCallListener.SimpleForwardingServerCallListener<Q>(listener) {
            override fun onMessage(message: Q) {
                request = message
                super.onMessage(message)
            }
        }
    }

    private fun json(m: Any?): Any? = (m as? Message)?.let { com.fasterxml.jackson.databind.ObjectMapper().readTree(printer.print(it)) }
}
