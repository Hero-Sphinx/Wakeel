package dev.wakeel.audit

import com.fasterxml.jackson.databind.ObjectMapper
import dev.wakeel.db.jooq.Tables.AUDIT_LOG
import jakarta.inject.Singleton
import org.jooq.DSLContext
import org.jooq.JSONB
import org.slf4j.LoggerFactory
import java.util.UUID

/** Every action the agent or an owner takes, with its inputs and result. Owners read it in Activity. */
@Singleton
class AuditLog(private val dsl: DSLContext) {
    private val json = ObjectMapper()
    private val log = LoggerFactory.getLogger(AuditLog::class.java)

    fun record(businessId: UUID?, actor: String, action: String, outcome: String, detail: Map<String, Any?>) {
        val text = json.writeValueAsString(detail).let { if (it.length > 8000) json.writeValueAsString(mapOf("truncated" to it.take(7900))) else it }
        try {
            dsl.insertInto(AUDIT_LOG)
                .set(AUDIT_LOG.BUSINESS_ID, businessId)
                .set(AUDIT_LOG.ACTOR, actor.take(200))
                .set(AUDIT_LOG.ACTION, action.take(200))
                .set(AUDIT_LOG.OUTCOME, outcome)
                .set(AUDIT_LOG.DETAIL, JSONB.valueOf(text))
                .execute()
        } catch (e: Exception) {
            // The audit must never be silently lost: log loudly so it shows up in the platform's logs.
            log.error("audit write failed: {} {} {}", actor, action, outcome, e)
        }
    }
}
