package dev.wakeel.scheduling

import dev.wakeel.db.jooq.Tables.CLIENTS
import org.jooq.DSLContext
import java.util.UUID

object Clients {
    /** The business's client with this email, created or renamed. */
    fun upsert(tx: DSLContext, businessId: UUID, name: String, email: String): UUID =
        tx.insertInto(CLIENTS)
            .set(CLIENTS.BUSINESS_ID, businessId)
            .set(CLIENTS.NAME, name)
            .set(CLIENTS.EMAIL, email)
            .onConflict(CLIENTS.BUSINESS_ID, CLIENTS.EMAIL).doUpdate().set(CLIENTS.NAME, name)
            .returning(CLIENTS.ID).fetchOne()!!.id
}
