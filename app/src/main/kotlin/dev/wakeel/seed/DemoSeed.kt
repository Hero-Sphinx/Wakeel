package dev.wakeel.seed

import dev.wakeel.config.WakeelConfig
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

    fun seed() {
        val password = config.demoPassword.ifBlank { error("WAKEEL_DEMO_PASSWORD is required to seed the demo") }
        dsl.transaction { cfg ->
            val tx = DSL.using(cfg)
            business(
                tx, Biz("noor-hair", "Noor Hair Studio", "America/Toronto", 1500), DEMO_OWNER, "Maryam (demo)", password,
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
                tx, Biz("sabr-physio", "Sabr Physio", "America/Vancouver", 0), "owner@sabr.example", "Idris (demo)", password,
                staff = listOf("Layla"),
                services = listOf(Svc("Assessment", 60, 9000, listOf("Layla"))),
                hours = (1..5).map { Triple(it, "08:00", "16:00") },
            )
        }
    }

    companion object {
        const val DEMO_OWNER = "owner@noor.example"
    }

    private data class Biz(val slug: String, val name: String, val zone: String, val lateFeeCents: Int)
    private data class Svc(val name: String, val minutes: Int, val priceCents: Int, val staff: List<String>)

    private fun business(
        tx: DSLContext, b: Biz, ownerEmail: String, ownerName: String, password: String,
        staff: List<String>, services: List<Svc>, hours: List<Triple<Int, String, String>>,
    ) {
        if (tx.fetchExists(BUSINESSES, BUSINESSES.SLUG.eq(b.slug))) return
        val id: UUID = tx.insertInto(BUSINESSES)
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
