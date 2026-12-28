package dev.wakeel.codegen

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres
import org.flywaydb.core.Flyway
import org.jooq.codegen.GenerationTool
import org.jooq.meta.jaxb.Configuration
import org.jooq.meta.jaxb.Database
import org.jooq.meta.jaxb.Generate
import org.jooq.meta.jaxb.Generator
import org.jooq.meta.jaxb.Jdbc
import org.jooq.meta.jaxb.Target
import java.io.File

/** Starts a throwaway Postgres, applies the migrations, and writes the jOOQ classes to args[0]. */
fun main(args: Array<String>) {
    val out = File(args.single())
    EmbeddedPostgres.builder().start().use { pg ->
        val url = pg.getJdbcUrl("postgres", "postgres")
        Flyway.configure().dataSource(url, "postgres", "postgres").locations("classpath:db/migration").load().migrate()
        out.deleteRecursively()
        GenerationTool.generate(
            Configuration()
                .withJdbc(Jdbc().withDriver("org.postgresql.Driver").withUrl(url).withUser("postgres").withPassword("postgres"))
                .withGenerator(
                    Generator()
                        .withDatabase(
                            Database()
                                .withName("org.jooq.meta.postgres.PostgresDatabase")
                                .withInputSchema("public")
                                .withExcludes("flyway_schema_history|gbt_.*|gbtreekey.*|int2_dist|int4_dist|int8_dist|float4_dist|float8_dist|oid_dist|cash_dist|date_dist|time_dist|ts_dist|tstz_dist|interval_dist")
                                .withIncludeRoutines(false),
                        )
                        .withGenerate(Generate().withJavaTimeTypes(true).withRecords(true).withPojos(false).withDeprecated(false).withGeneratedAnnotation(false))
                        .withTarget(Target().withPackageName("dev.wakeel.db.jooq").withDirectory(out.absolutePath)),
                ),
        )
    }
}
