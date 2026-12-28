package dev.wakeel.support

import dev.wakeel.agent.GeminiPlanner
import dev.wakeel.agent.Planner
import dev.wakeel.agent.Step
import dev.wakeel.agent.ToolSpec
import dev.wakeel.agent.Turn
import io.micronaut.context.annotation.Replaces
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres
import jakarta.inject.Singleton
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

/** One Postgres for the whole test run. */
object TestDb {
    private val pg: EmbeddedPostgres by lazy {
        EmbeddedPostgres.builder().start().also { p -> Runtime.getRuntime().addShutdownHook(Thread { p.close() }) }
    }
    val url: String get() = pg.getJdbcUrl("postgres", "postgres")
}

/** A clock the tests move by hand. Starts on Monday 11 January 2027, 10:00 in Toronto. */
@Singleton
@Replaces(Clock::class)
class TestClock : Clock() {
    @Volatile var now: Instant = START

    fun advance(d: Duration) { now = now.plus(d) }

    override fun instant(): Instant = now
    override fun getZone(): ZoneId = ZoneOffset.UTC
    override fun withZone(zone: ZoneId): Clock = Zoned(this, zone)

    private class Zoned(val base: TestClock, val z: ZoneId) : Clock() {
        override fun instant(): Instant = base.now
        override fun getZone(): ZoneId = z
        override fun withZone(zone: ZoneId): Clock = Zoned(base, zone)
    }

    companion object {
        val START: Instant = Instant.parse("2027-01-11T15:00:00Z")
    }
}

/**
 * Stands in for Gemini. Each test queues the model's steps; each step sees the history so far, so
 * a script can read tool results (a slot time, a booking code) the way a model would.
 */
@Singleton
@Replaces(GeminiPlanner::class)
class ScriptedPlanner : Planner {
    private val script = ArrayDeque<(List<Turn>) -> Step>()
    val calls: MutableList<List<Turn>> = java.util.Collections.synchronizedList(mutableListOf())
    @Volatile var lastSystem: String = ""
    /** When set, every step comes from this instead of the queue: safe for concurrent chats. */
    @Volatile var policy: ((List<Turn>) -> Step)? = null

    fun then(step: (List<Turn>) -> Step) = apply { synchronized(script) { script.addLast(step) } }
    fun reset() { synchronized(script) { script.clear() }; calls.clear(); lastSystem = ""; policy = null }

    override fun next(system: String, history: List<Turn>, tools: List<ToolSpec>): Step {
        lastSystem = system
        calls += history.toList()
        policy?.let { return it(history) }
        return synchronized(script) { script.removeFirstOrNull() }?.invoke(history) ?: Step.Reply("(script ended)")
    }
}

/** The result of the last tool call in this history, as the model would see it. */
@Suppress("UNCHECKED_CAST")
fun List<Turn>.lastResult(): Map<String, Any?> = (last() as Turn.Results).results.last().result

@Suppress("UNCHECKED_CAST")
fun Map<String, Any?>.firstSlot(): Map<String, Any?> = (this["slots"] as List<Map<String, Any?>>).first()

fun call(name: String, vararg args: Pair<String, Any?>): Step = Step.Call(listOf(dev.wakeel.agent.ToolCall(name, mapOf(*args))))

/** The last tool result in the history and the tool that produced it. */
fun List<Turn>.lastTool(): Pair<String, Map<String, Any?>>? =
    (lastOrNull() as? Turn.Results)?.results?.last()?.let { it.name to it.result }

fun List<Turn>.customerText(): String = filterIsInstance<Turn.Customer>().last().text
