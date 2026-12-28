package dev.wakeel.notify

import dev.wakeel.db.jooq.Tables.NOTIFICATIONS
import org.jooq.DSLContext
import java.util.UUID

/**
 * Emails are written to the outbox in the same transaction as the change they describe, and sent
 * by [OutboxSender]. A booking that rolls back never sends a confirmation.
 */
object Outbox {
    fun enqueue(dsl: DSLContext, businessId: UUID, to: String, subject: String, body: String) {
        dsl.insertInto(NOTIFICATIONS)
            .set(NOTIFICATIONS.BUSINESS_ID, businessId)
            .set(NOTIFICATIONS.TO_EMAIL, to)
            .set(NOTIFICATIONS.SUBJECT, subject.take(200))
            .set(NOTIFICATIONS.BODY, body.take(5000))
            .execute()
    }
}
