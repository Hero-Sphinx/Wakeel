plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.allopen)
    alias(libs.plugins.ksp)
    alias(libs.plugins.micronaut.application)
}

kotlin { jvmToolchain(21) }

micronaut {
    version(libs.versions.micronaut.get())
    runtime("netty")
    testRuntime("junit5")
    processing {
        incremental(true)
        annotations("dev.wakeel.*")
    }
}

application { mainClass.set("dev.wakeel.ApplicationKt") }

// Micronaut applies validation and other advice by subclassing, so these classes must be open.
allOpen {
    annotation("io.micronaut.aop.Around")
    annotation("io.micronaut.http.annotation.Controller")
}

dependencies {
    implementation(project(":proto"))
    implementation(project(":db"))

    ksp("io.micronaut:micronaut-http-validation")
    ksp("io.micronaut.serde:micronaut-serde-processor")
    ksp("io.micronaut.validation:micronaut-validation-processor")
    ksp("io.micronaut.security:micronaut-security-annotations")

    implementation("io.micronaut.kotlin:micronaut-kotlin-runtime")
    implementation("io.micronaut.serde:micronaut-serde-jackson")
    implementation("io.micronaut.validation:micronaut-validation")
    implementation("jakarta.validation:jakarta.validation-api")
    implementation("io.micronaut.security:micronaut-security-jwt")
    implementation("io.micronaut:micronaut-management")
    implementation("com.zaxxer:HikariCP")
    implementation("com.fasterxml.jackson.core:jackson-databind")
    implementation(libs.grpc.netty)
    implementation(libs.protobuf.java.util)
    implementation(libs.bcrypt)
    implementation(libs.postgres)
    implementation("org.eclipse.angus:angus-mail:2.0.3")
    implementation("org.jetbrains.kotlin:kotlin-reflect")
    runtimeOnly("ch.qos.logback:logback-classic")
    runtimeOnly("org.yaml:snakeyaml")

    // A local Postgres for `./gradlew :app:run` with no database installed. Never in the shipped image.
    compileOnly(libs.embedded.postgres)
    developmentOnly(libs.embedded.postgres)
    developmentOnly(platform(libs.pg.binaries.bom))

    testImplementation(libs.embedded.postgres)
    testImplementation(platform(libs.pg.binaries.bom))
    testImplementation(libs.grpc.inprocess)
    testImplementation("io.micronaut:micronaut-http-client")
}

tasks.named<JavaExec>("run") {
    environment("MICRONAUT_ENVIRONMENTS", "dev")
}

tasks.test {
    useJUnitPlatform()
    systemProperty("micronaut.environments", "test")
    maxHeapSize = "1g"
}

// The React app (web/) is built into src/main/resources/public by `npm run build` in web/.
