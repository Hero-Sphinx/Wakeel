package dev.wakeel.grpc

import dev.wakeel.config.GrpcConfig
import dev.wakeel.proto.ApprovalsGrpc
import dev.wakeel.proto.DirectoryGrpc
import dev.wakeel.proto.NotifyGrpc
import dev.wakeel.proto.OwnerGrpc
import dev.wakeel.proto.SchedulingGrpc
import dev.wakeel.proto.WaitlistGrpc
import dev.wakeel.security.TokenInterceptor
import io.grpc.CallCredentials
import io.grpc.ManagedChannel
import io.grpc.Metadata
import io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder
import io.grpc.stub.AbstractStub
import jakarta.annotation.PreDestroy
import jakarta.inject.Singleton
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit

/**
 * Clients for the services, used by the agent and the dashboard API. Every stub carries a call
 * token, so the services decide what the caller may do; nothing here is trusted.
 */
@Singleton
class Stubs(grpc: GrpcConfig, server: GrpcServer) {
    private val channel: ManagedChannel = run {
        val target = grpc.target.ifBlank { "localhost:${server.port ?: error("WAKEEL_GRPC_TARGET is required in the agent role")}" }
        NettyChannelBuilder.forTarget(target).usePlaintext().build()
    }

    private fun <S : AbstractStub<S>> S.authed(token: String): S =
        withCallCredentials(BearerToken(token)).withDeadlineAfter(10, TimeUnit.SECONDS)

    fun scheduling(token: String) = SchedulingGrpc.newBlockingStub(channel).authed(token)
    fun waitlist(token: String) = WaitlistGrpc.newBlockingStub(channel).authed(token)
    fun approvals(token: String) = ApprovalsGrpc.newBlockingStub(channel).authed(token)
    fun notify(token: String) = NotifyGrpc.newBlockingStub(channel).authed(token)
    fun owner(token: String) = OwnerGrpc.newBlockingStub(channel).authed(token)
    fun directory(token: String) = DirectoryGrpc.newBlockingStub(channel).authed(token)

    @PreDestroy
    fun close() {
        channel.shutdown().awaitTermination(5, TimeUnit.SECONDS)
    }
}

private class BearerToken(private val token: String) : CallCredentials() {
    override fun applyRequestMetadata(info: RequestInfo, appExecutor: Executor, applier: MetadataApplier) {
        applier.apply(Metadata().apply { put(TokenInterceptor.AUTHORIZATION, "Bearer $token") })
    }
}
