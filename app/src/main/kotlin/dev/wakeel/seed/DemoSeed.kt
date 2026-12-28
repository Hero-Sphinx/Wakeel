package dev.wakeel.seed

import dev.wakeel.config.WakeelConfig
import dev.wakeel.db.jooq.Tables.APPROVALS
import dev.wakeel.db.jooq.Tables.AUDIT_LOG
import dev.wakeel.db.jooq.Tables.BOOKINGS
import dev.wakeel.db.jooq.Tables.CLIENTS
import dev.wakeel.db.jooq.Tables.CONVERSATIONS
import dev.wakeel.db.jooq.Tables.MESSAGES
import dev.wakeel.db.jooq.Tables.NOTIFICATIONS
import dev.wakeel.db.jooq.Tables.WAITLIST_ENTRIES
import dev.wakeel.db.jooq.Tables.WAITLIST_OFFERS
import dev.wakeel.db.jooq.Tables.BUSINESSES
import dev.wakeel.db.jooq.Tables.OPENING_HOURS
import dev.wakeel.db.jooq.Tables.OWNERS
import dev.wakeel.db.jooq.Tables.SERVICES
import dev.wakeel.db.jooq.Tables.STAFF
import dev.wakeel.db.jooq.Tables.STAFF_SERVICES
import dev.wakeel.owner.OwnerAuth
import io.micronaut.context.event.StartupEvent
import io.micronaut.runtime.event.annotation.EventListener
import jakarta.inject.Singleton
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.slf4j.LoggerFactory
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

/**
 * Two made-up businesses for the demo and the tests. Safe to run on every start: a business that
 * already exists is left as it is.
 */
@Singleton
class DemoSeed(private val dsl: DSLContext, private val config: WakeelConfig) {
    private val log = LoggerFactory.getLogger(DemoSeed::class.java)

    @EventListener
    fun onStartup(@Suppress("UNUSED_PARAMETER") e: StartupEvent) {
        if (config.seedDemo && config.roleValue.runsServices) seed()
    }

    fun seed() = dsl.transaction { cfg -> seedAll(DSL.using(cfg), emptyMap()) }

    /**
     * Once a day the public demo goes back to its starting data, so one visitor's bookings, renamed
     * services or changed hours don't greet the next. A sleeping free instance misses the hour, so this
     * is checked on every job tick: the demo is stale when it was seeded before the current day began.
     * Each business keeps its id, so an owner who is signed in stays signed in.
     */
    fun resetIfStale(): Boolean = dsl.transactionResult { cfg ->
        val tx = DSL.using(cfg)
        val stale = tx.select(BUSINESSES.ID, BUSINESSES.SLUG).from(BUSINESSES)
            .where(BUSINESSES.SLUG.`in`(DEMO_SLUGS)).and(BUSINESSES.CREATED_AT.lt(dayStart(tx)))
            .forUpdate().fetch()
        if (stale.isEmpty()) return@transactionResult false
        val ids = tx.select(BUSINESSES.SLUG, BUSINESSES.ID).from(BUSINESSES).where(BUSINESSES.SLUG.`in`(DEMO_SLUGS)).fetchMap(BUSINESSES.SLUG, BUSINESSES.ID)
        wipe(tx, ids.values)
        seedAll(tx, ids)
        log.info("Reset the demo businesses {}", ids.keys)
        true
    }

    /** Every row that belongs to these businesses, children first. */
    private fun wipe(tx: DSLContext, ids: Collection<UUID>) {
        tx.deleteFrom(MESSAGES).where(MESSAGES.CONVERSATION_ID.`in`(tx.select(CONVERSATIONS.ID).from(CONVERSATIONS).where(CONVERSATIONS.BUSINESS_ID.`in`(ids)))).execute()
        tx.deleteFrom(CONVERSATIONS).where(CONVERSATIONS.BUSINESS_ID.`in`(ids)).execute()
        tx.deleteFrom(AUDIT_LOG).where(AUDIT_LOG.BUSINESS_ID.`in`(ids)).execute()
        tx.deleteFrom(NOTIFICATIONS).where(NOTIFICATIONS.BUSINESS_ID.`in`(ids)).execute()
        tx.deleteFrom(APPROVALS).where(APPROVALS.BUSINESS_ID.`in`(ids)).execute()
        tx.deleteFrom(WAITLIST_OFFERS).where(WAITLIST_OFFERS.BUSINESS_ID.`in`(ids)).execute()
        tx.deleteFrom(WAITLIST_ENTRIES).where(WAITLIST_ENTRIES.BUSINESS_ID.`in`(ids)).execute()
        tx.deleteFrom(BOOKINGS).where(BOOKINGS.BUSINESS_ID.`in`(ids)).execute()
        tx.deleteFrom(CLIENTS).where(CLIENTS.BUSINESS_ID.`in`(ids)).execute()
        tx.deleteFrom(OPENING_HOURS).where(OPENING_HOURS.BUSINESS_ID.`in`(ids)).execute()
        tx.deleteFrom(STAFF_SERVICES).where(STAFF_SERVICES.BUSINESS_ID.`in`(ids)).execute()
        tx.deleteFrom(SERVICES).where(SERVICES.BUSINESS_ID.`in`(ids)).execute()
        tx.deleteFrom(STAFF).where(STAFF.BUSINESS_ID.`in`(ids)).execute()
        tx.deleteFrom(OWNERS).where(OWNERS.BUSINESS_ID.`in`(ids)).execute()
        tx.deleteFrom(BUSINESSES).where(BUSINESSES.ID.`in`(ids)).execute()
    }

    private fun seedAll(tx: DSLContext, ids: Map<String, UUID>) {
        val password = config.demoPassword.ifBlank { error("WAKEEL_DEMO_PASSWORD is required to seed the demo") }
        run {
            business(
                tx, Biz("noor-hair", "Noor Hair Studio", "America/Toronto", 1500, ids["noor-hair"]), DEMO_OWNER, "Maryam (demo)", password,
                staff = listOf("Amina", "Yusuf"),
                services = listOf(
                    Svc("Haircut", 45, 4000, listOf("Amina", "Yusuf")),
                    Svc("Beard trim", 20, 1500, listOf("Yusuf")),
                    Svc("Colour", 120, 11000, listOf("Amina")),
                ),
                hours = (1..6).flatMap { d ->
                    if (d == 5) listOf(Triple(d, "09:00", "12:30"), Triple(d, "14:30", "18:00")) // Jumu'ah break on Friday
                    else listOf(Triple(d, "09:00", "18:00"))
                },
            )
            business(
                tx, Biz("sabr-physio", "Sabr Physio", "America/Vancouver", 0, ids["sabr-physio"]), "owner@sabr.example", "Idris (demo)", password,
                staff = listOf("Layla"),
                services = listOf(Svc("Assessment", 60, 9000, listOf("Layla"))),
                hours = (1..5).map { Triple(it, "08:00", "16:00") },
            )
        }
    }

    companion object {
        const val DEMO_OWNER = "owner@noor.example"
        val DEMO_SLUGS = listOf("noor-hair", "sabr-physio")

        /** When the current day began: 08:00 UTC (03:00 in Toronto), by the database's clock. */
        fun dayStart(dsl: DSLContext): OffsetDateTime {
            val now = dsl.select(DSL.currentOffsetDateTime()).fetchOne()!!.value1().withOffsetSameInstant(ZoneOffset.UTC)
            val today = now.withHour(8).withMinute(0).withSecond(0).withNano(0)
            return if (now.isBefore(today)) today.minusDays(1) else today
        }
    }

    private data class Biz(val slug: String, val name: String, val zone: String, val lateFeeCents: Int, val id: UUID? = null)
    private data class Svc(val name: String, val minutes: Int, val priceCents: Int, val staff: List<String>)

    private fun business(
        tx: DSLContext, b: Biz, ownerEmail: String, ownerName: String, password: String,
        staff: List<String>, services: List<Svc>, hours: List<Triple<Int, String, String>>,
    ) {
        if (tx.fetchExists(BUSINESSES, BUSINESSES.SLUG.eq(b.slug))) return
        val id: UUID = tx.insertInto(BUSINESSES)
            .set(BUSINESSES.ID, b.id ?: UUID.randomUUID())
            .set(BUSINESSES.SLUG, b.slug).set(BUSINESSES.NAME, b.name).set(BUSINESSES.TIME_ZONE, b.zone)
            .set(BUSINESSES.LATE_CANCEL_FEE_CENTS, b.lateFeeCents)
            .returning(BUSINESSES.ID).fetchOne()!!.id
        tx.insertInto(OWNERS).set(OWNERS.BUSINESS_ID, id).set(OWNERS.EMAIL, ownerEmail).set(OWNERS.NAME, ownerName)
            .set(OWNERS.PASSWORD_HASH, OwnerAuth.hash(password)).execute()
        val staffIds = staff.associateWith { name ->
            tx.insertInto(STAFF).set(STAFF.BUSINESS_ID, id).set(STAFF.NAME, name).returning(STAFF.ID).fetchOne()!!.id
        }
        services.forEach { s ->
            val sid = tx.insertInto(SERVICES).set(SERVICES.BUSINESS_ID, id).set(SERVICES.NAME, s.name)
                .set(SERVICES.DURATION_MINUTES, s.minutes).set(SERVICES.PRICE_CENTS, s.priceCents)
                .returning(SERVICES.ID).fetchOne()!!.id
            s.staff.forEach { tx.insertInto(STAFF_SERVICES).set(STAFF_SERVICES.BUSINESS_ID, id).set(STAFF_SERVICES.STAFF_ID, staffIds[it]).set(STAFF_SERVICES.SERVICE_ID, sid).execute() }
        }
        hours.forEach { (d, o, c) ->
            tx.insertInto(OPENING_HOURS).set(OPENING_HOURS.BUSINESS_ID, id).set(OPENING_HOURS.WEEKDAY, d)
                .set(OPENING_HOURS.OPENS, LocalTime.parse(o)).set(OPENING_HOURS.CLOSES, LocalTime.parse(c)).execute()
        }
        log.info("Seeded demo business {}", b.slug)
    }
}
