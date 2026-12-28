package dev.wakeel.grpc

import dev.wakeel.config.GrpcConfig
import dev.wakeel.config.WakeelConfig
import dev.wakeel.security.TokenInterceptor
import io.grpc.BindableService
import io.grpc.Server
import io.grpc.ServerInterceptors
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder
import io.micronaut.context.annotation.Context
import jakarta.annotation.PreDestroy
import org.slf4j.LoggerFactory
import java.util.concurrent.TimeUnit

/**
 * The gRPC server for the scheduling, waitlist, approvals, notification and owner services. Every
 * service sits behind [TokenInterceptor]. Started in the `all` and `services` roles.
 */
@Context
class GrpcServer(config: WakeelConfig, grpc: GrpcConfig, services: List<BindableService>, interceptor: TokenInterceptor) {
    private val log = LoggerFactory.getLogger(GrpcServer::class.java)
    private val server: Server? =
        if (!config.roleValue.runsServices) null
        else NettyServerBuilder.forPort(grpc.port)
            .maxInboundMessageSize(1 shl 20)
            .apply { services.forEach { addService(ServerInterceptors.intercept(it, interceptor)) } }
            .build()
            .start()
            .also { log.info("gRPC services listening on {} ({} services)", it.port, services.size) }

    /** The bound port (useful when configured as 0), or null when this role runs no services. */
    val port: Int? get() = server?.port

    @PreDestroy
    fun stop() {
        server?.shutdown()?.awaitTermination(5, TimeUnit.SECONDS)
    }
}
