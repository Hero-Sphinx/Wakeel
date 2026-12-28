plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin { jvmToolchain(21) }

// jOOQ classes are generated from a real, migrated Postgres and committed under src/main/generated.
// `./gradlew :db:jooqCodegen` regenerates them; CI fails if the committed copy is stale.
sourceSets {
    main { java.srcDir("src/main/generated") }
    create("codegen") {
        kotlin.srcDir("src/codegen/kotlin")
    }
}

val codegenImplementation by configurations.getting

dependencies {
    api(libs.jooq)
    api(libs.flyway.core)
    implementation(libs.flyway.postgres)
    implementation(libs.postgres)

    codegenImplementation(libs.jooq.codegen)
    codegenImplementation(libs.jooq.meta)
    codegenImplementation(libs.flyway.core)
    codegenImplementation(libs.flyway.postgres)
    codegenImplementation(libs.postgres)
    codegenImplementation(libs.embedded.postgres)
    codegenImplementation(platform(libs.pg.binaries.bom))
    codegenImplementation(files("src/main/resources"))

    testImplementation(platform(libs.junit.bom))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    testImplementation(libs.embedded.postgres)
    testImplementation(platform(libs.pg.binaries.bom))
}

tasks.register<JavaExec>("jooqCodegen") {
    group = "build"
    description = "Migrates an embedded Postgres and regenerates the jOOQ classes."
    classpath = sourceSets["codegen"].runtimeClasspath
    mainClass.set("dev.wakeel.codegen.CodegenKt")
    args(layout.projectDirectory.dir("src/main/generated").asFile.absolutePath)
}

tasks.test { useJUnitPlatform() }
