package dev.wakeel.support

import com.google.protobuf.Empty
import dev.wakeel.db.jooq.Public
import dev.wakeel.db.jooq.Tables.BUSINESSES
import dev.wakeel.grpc.Stubs
import dev.wakeel.http.RateLimiter
import dev.wakeel.proto.FindSlotsRequest
import dev.wakeel.proto.Service
import dev.wakeel.proto.Slot
import dev.wakeel.security.CallTokens
import dev.wakeel.security.Scope
import dev.wakeel.seed.DemoSeed
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import io.micronaut.test.support.TestPropertyProvider
import jakarta.inject.Inject
import org.jooq.DSLContext
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.TestInstance
import java.util.UUID

/** A real app on a real Postgres, with the demo businesses fresh before every test. */
@MicronautTest(transactional = false)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
abstract class IntegrationTest : TestPropertyProvider {
    override fun getProperties(): Map<String, String> =
        mapOf("wakeel.db.url" to TestDb.url, "wakeel.db.user" to "postgres", "wakeel.db.password" to "postgres")

    @Inject lateinit var dsl: DSLContext
    @Inject lateinit var seed: DemoSeed
    @Inject lateinit var clock: TestClock
    @Inject lateinit var limiter: RateLimiter
    @Inject lateinit var planner: ScriptedPlanner
    @Inject lateinit var tokens: CallTokens
    @Inject lateinit var stubs: Stubs

    @BeforeEach
    fun resetWorld() {
        val tables = Public.PUBLIC.tables.filter { it.name != "flyway_schema_history" }
        dsl.truncate(tables).cascade().execute()
        seed.seed()
        clock.now = TestClock.START
        limiter.reset()
        planner.reset()
    }

    fun businessId(slug: String): UUID = dsl.select(BUSINESSES.ID).from(BUSINESSES).where(BUSINESSES.SLUG.eq(slug)).fetchOne(BUSINESSES.ID)!!

    fun agentToken(slug: String = "noor-hair") = tokens.issue(businessId(slug), Scope.AGENT, "agent")
    fun ownerToken(slug: String = "noor-hair") = tokens.issue(businessId(slug), Scope.OWNER_ALL, "owner:test")

    fun service(name: String, slug: String = "noor-hair"): Service =
        stubs.scheduling(agentToken(slug)).listServices(Empty.getDefaultInstance()).servicesList.first { it.name == name }

    fun slots(serviceName: String, date: String, slug: String = "noor-hair", after: String? = null): List<Slot> =
        stubs.scheduling(agentToken(slug)).findSlots(
            FindSlotsRequest.newBuilder().setServiceId(service(serviceName, slug).id).setFromDate(date).setDays(1)
                .apply { after?.let { setAfterTime(it) } }.build(),
        ).slotsList
}
