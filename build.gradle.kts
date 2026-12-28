plugins {
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.allopen) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.micronaut.application) apply false
    alias(libs.plugins.protobuf) apply false
}

subprojects {
    group = "dev.wakeel"
    version = "0.1.0"
    repositories { mavenCentral() }
}
