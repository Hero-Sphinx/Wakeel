package dev.wakeel.grpc

import io.grpc.Status
import io.grpc.StatusRuntimeException

/**
 * Errors a service sends back. The description is safe to show to a customer or an owner.
 * Runtime exceptions so they pass through jOOQ transactions unwrapped.
 */
object Errors {
    fun notFound(message: String) = StatusRuntimeException(Status.NOT_FOUND.withDescription(message))
    fun invalid(message: String) = StatusRuntimeException(Status.INVALID_ARGUMENT.withDescription(message))
    fun conflict(message: String) = StatusRuntimeException(Status.ALREADY_EXISTS.withDescription(message))
    fun failed(message: String) = StatusRuntimeException(Status.FAILED_PRECONDITION.withDescription(message))
    fun denied(message: String) = StatusRuntimeException(Status.PERMISSION_DENIED.withDescription(message))
}
