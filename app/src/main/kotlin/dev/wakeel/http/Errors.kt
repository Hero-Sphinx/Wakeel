package dev.wakeel.http

import com.fasterxml.jackson.databind.ObjectMapper
import dev.wakeel.agent.DailyCapReached
import dev.wakeel.agent.PlannerBusy
import dev.wakeel.agent.PlannerUnavailable
import dev.wakeel.agent.UnknownBusiness
import io.grpc.Status
import io.grpc.StatusRuntimeException
import io.micronaut.context.annotation.Replaces
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.MediaType
import io.micronaut.http.MutableHttpResponse
import io.micronaut.http.annotation.Produces
import io.micronaut.http.server.exceptions.ExceptionHandler
import io.micronaut.http.server.exceptions.response.ErrorContext
import io.micronaut.http.server.exceptions.response.ErrorResponseProcessor
import jakarta.inject.Singleton
import org.slf4j.LoggerFactory

/** A problem the caller can fix, with a message they can read. */
class ApiException(val status: HttpStatus, message: String) : RuntimeException(message)

private val errorJson = ObjectMapper()

/** The one error shape, `{"error": "..."}`, written out here so it survives filters as well as handlers. */
fun errorBody(message: String): String = errorJson.writeValueAsString(mapOf("error" to message))

fun error(status: HttpStatus, message: String): HttpResponse<String> =
    HttpResponse.status<String>(status).body(errorBody(message)).contentType(MediaType.APPLICATION_JSON_TYPE)

/** Every error the framework produces (bad JSON, failed validation, 404s) leaves as `{error}`. */
@Singleton
@Replaces(ErrorResponseProcessor::class)
class JsonErrors : ErrorResponseProcessor<String> {
    override fun processResponse(ctx: ErrorContext, response: MutableHttpResponse<*>): MutableHttpResponse<String> {
        val status = response.status
        val raw = ctx.errors.firstOrNull()?.message
        val message = when {
            status.code >= 500 -> GENERIC
            status == HttpStatus.UNAUTHORIZED -> "Please sign in."
            status == HttpStatus.FORBIDDEN -> "Not allowed."
            status == HttpStatus.NOT_FOUND -> "Not found."
            raw == null -> status.reason
            raw.startsWith("Invalid JSON") -> "The request body isn't valid JSON."
            else -> raw.replace(Regex("^[\\w.\\[\\]<>]*\\.(\\w+: )"), "$1").take(200)
        }
        @Suppress("UNCHECKED_CAST")
        return (response as MutableHttpResponse<String>).body(errorBody(message)).contentType(MediaType.APPLICATION_JSON_TYPE)
    }

    companion object {
        const val GENERIC = "Something went wrong. Please try again."
    }
}

@Produces
@Singleton
class ApiExceptionHandler : ExceptionHandler<ApiException, HttpResponse<*>> {
    override fun handle(request: HttpRequest<*>, e: ApiException): HttpResponse<*> = error(e.status, e.message ?: e.status.reason)
}

/** The services' gRPC statuses, turned into HTTP. Their descriptions are written for people. */
@Produces
@Singleton
class GrpcStatusHandler : ExceptionHandler<StatusRuntimeException, HttpResponse<*>> {
    private val log = LoggerFactory.getLogger(GrpcStatusHandler::class.java)

    override fun handle(request: HttpRequest<*>, e: StatusRuntimeException): HttpResponse<*> {
        val text = e.status.description
        return when (e.status.code) {
            Status.Code.NOT_FOUND -> error(HttpStatus.NOT_FOUND, text ?: "Not found.")
            Status.Code.INVALID_ARGUMENT -> error(HttpStatus.BAD_REQUEST, text ?: "That request isn't valid.")
            Status.Code.FAILED_PRECONDITION, Status.Code.ALREADY_EXISTS, Status.Code.ABORTED -> error(HttpStatus.CONFLICT, text ?: "That can't be done now.")
            Status.Code.PERMISSION_DENIED -> error(HttpStatus.FORBIDDEN, "Not allowed.")
            Status.Code.UNAUTHENTICATED -> error(HttpStatus.UNAUTHORIZED, "Please sign in again.")
            Status.Code.UNAVAILABLE, Status.Code.DEADLINE_EXCEEDED -> error(HttpStatus.SERVICE_UNAVAILABLE, "Bookings are unavailable for a moment. Please try again shortly.")
            else -> {
                log.error("gRPC call failed", e)
                error(HttpStatus.INTERNAL_SERVER_ERROR, JsonErrors.GENERIC)
            }
        }
    }
}

@Produces
@Singleton
class PlannerUnavailableHandler : ExceptionHandler<PlannerUnavailable, HttpResponse<*>> {
    override fun handle(request: HttpRequest<*>, e: PlannerUnavailable): HttpResponse<*> = error(HttpStatus.SERVICE_UNAVAILABLE, e.message!!)
}

@Produces
@Singleton
class PlannerBusyHandler : ExceptionHandler<PlannerBusy, HttpResponse<*>> {
    override fun handle(request: HttpRequest<*>, e: PlannerBusy): HttpResponse<*> = error(HttpStatus.SERVICE_UNAVAILABLE, e.message!!)
}

@Produces
@Singleton
class DailyCapReachedHandler : ExceptionHandler<DailyCapReached, HttpResponse<*>> {
    override fun handle(request: HttpRequest<*>, e: DailyCapReached): HttpResponse<*> = error(HttpStatus.SERVICE_UNAVAILABLE, e.message!!)
}

@Produces
@Singleton
class UnknownBusinessHandler : ExceptionHandler<UnknownBusiness, HttpResponse<*>> {
    override fun handle(request: HttpRequest<*>, e: UnknownBusiness): HttpResponse<*> = error(HttpStatus.NOT_FOUND, e.message!!)
}
