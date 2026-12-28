package dev.wakeel

import io.micronaut.runtime.Micronaut

fun main(args: Array<String>) {
    Micronaut.build(*args).eagerInitSingletons(true).mainClass(Application::class.java).start()
}

/** Marker for Micronaut's main class. */
class Application
