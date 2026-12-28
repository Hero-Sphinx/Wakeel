package dev.wakeel.config

import io.micronaut.context.annotation.Factory
import jakarta.inject.Singleton
import java.time.Clock

@Factory
class ClockFactory {
    /** Tests replace this with a fixed clock. */
    @Singleton
    fun clock(): Clock = Clock.systemUTC()
}
