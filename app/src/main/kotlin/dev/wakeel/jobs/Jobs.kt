package dev.wakeel.jobs

import dev.wakeel.config.WakeelConfig
import dev.wakeel.db.jooq.Tables.BOOKINGS
import dev.wakeel.db.jooq.Tables.BUSINESSES
import dev.wakeel.db.jooq.Tables.CLIENTS
import dev.wakeel.db.jooq.Tables.NOTIFICATIONS
import dev.wakeel.db.jooq.Tables.SERVICES
import dev.wakeel.db.jooq.Tables.STAFF
import dev.wakeel.notify.Mailer
import dev.wakeel.notify.Outbox
import dev.wakeel.scheduling.SlotFinder
import dev.wakeel.seed.DemoSeed
import dev.wakeel.waitlist.Offers
import io.micronaut.scheduling.annotation.Scheduled
import jakarta.inject.Singleton
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.slf4j.LoggerFactory
import java.time.Clock
import java.time.Duration
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * Background work, run in the `all` and `services` roles. Each job claims its rows with
 * `FOR UPDATE SKIP LOCKED`, so two replicas never do the same work.
 */
@Singleton
class Jobs(
    private val dsl: DSLContext,
    private val clock: Clock,
    private val mailer: Mailer,
    private val offers: Offers,
    private val config: WakeelConfig,
    private val demo: DemoSeed,
) {
    private val log = LoggerFactory.getLogger(Jobs::class.java)
    private val on get() = config.jobsEnabled && config.roleValue.runsServices

    @Scheduled(fixedDelay = "20s", initialDelay = "10s")
    fun tick() {
        if (!on) return
        runCatching { sendOutbox() }.onFailure { log.error("outbox failed", it) }
        runCatching { offers.expireDue() }.onFailure { log.error("offer expiry failed", it) }
        runCatching { queueReminders() }.onFailure { log.error("reminders failed", it) }
        if (config.demoReset) runCatching { demo.resetIfStale() }.onFailure { log.error("demo reset failed", it) }
    }

    /** Sends queued emails. A failed send is retried up to five times. */
    fun sendOutbox(): Int = dsl.transactionResult { cfg ->
        val tx = DSL.using(cfg)
        val batch = tx.selectFrom(NOTIFICATIONS).where(NOTIFICATIONS.STATUS.eq("queued"))
            .orderBy(NOTIFICATIONS.CREATED_AT).limit(20).forUpdate().skipLocked().fetch()
        batch.forEach { n ->
            try {
                mailer.send(n.toEmail, n.subject, n.body)
                n.status = "sent"
                n.sentAt = clock.instant().atOffset(ZoneOffset.UTC)
            } catch (e: Exception) {
                n.attempts += 1
                if (n.attempts >= 5) n.status = "failed"
                log.warn("email to {} failed (attempt {})", n.toEmail, n.attempts, e)
            }
            n.store()
        }
        batch.count { it.status == "sent" }
    }

    /** Queues a reminder for each appointment starting in the next 24 hours, once. */
    fun queueReminders(): Int = dsl.transactionResult { cfg ->
        val tx = DSL.using(cfg)
        val now = clock.instant()
        val due = tx.select(BOOKINGS.ID, BOOKINGS.BUSINESS_ID, BOOKINGS.STARTS_AT, BOOKINGS.CODE, CLIENTS.NAME, CLIENTS.EMAIL, SERVICES.NAME, STAFF.NAME, BUSINESSES.NAME, BUSINESSES.TIME_ZONE)
            .from(BOOKINGS)
            .join(CLIENTS).on(CLIENTS.ID.eq(BOOKINGS.CLIENT_ID))
            .join(SERVICES).on(SERVICES.ID.eq(BOOKINGS.SERVICE_ID))
            .join(STAFF).on(STAFF.ID.eq(BOOKINGS.STAFF_ID))
            .join(BUSINESSES).on(BUSINESSES.ID.eq(BOOKINGS.BUSINESS_ID))
            .where(BOOKINGS.STATUS.eq("booked"))
            .and(BOOKINGS.REMINDER_SENT_AT.isNull)
            .and(BOOKINGS.STARTS_AT.gt(now.atOffset(ZoneOffset.UTC)))
            .and(BOOKINGS.STARTS_AT.le(now.plus(Duration.ofHours(24)).atOffset(ZoneOffset.UTC)))
            // A booking made in the last two hours just got its confirmation; no reminder on top.
            .and(BOOKINGS.CREATED_AT.le(now.minus(Duration.ofHours(2)).atOffset(ZoneOffset.UTC)))
            .forUpdate().of(BOOKINGS).skipLocked()
            .fetch()
        due.forEach { r ->
            val zone = ZoneId.of(r.get(BUSINESSES.TIME_ZONE))
            Outbox.enqueue(
                tx, r.get(BOOKINGS.BUSINESS_ID), r.get(CLIENTS.EMAIL), "Reminder: ${r.get(SERVICES.NAME)} at ${r.get(BUSINESSES.NAME)}",
                """
                Assalaamu alaykum ${r.get(CLIENTS.NAME)},

                A reminder of your ${r.get(SERVICES.NAME)} with ${r.get(STAFF.NAME)} on ${SlotFinder.localLabel(r.get(BOOKINGS.STARTS_AT).toInstant(), zone)}.
                Booking code: ${r.get(BOOKINGS.CODE)}

                Need to change it? Chat with ${r.get(BUSINESSES.NAME)} and give this code and your email.
                """.trimIndent(),
            )
            tx.update(BOOKINGS).set(BOOKINGS.REMINDER_SENT_AT, now.atOffset(ZoneOffset.UTC)).where(BOOKINGS.ID.eq(r.get(BOOKINGS.ID))).execute()
        }
        due.size
    }
}
