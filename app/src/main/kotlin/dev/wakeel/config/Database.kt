package dev.wakeel.config

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import dev.wakeel.db.Migrations
import io.micronaut.context.annotation.Bean
import io.micronaut.context.annotation.Factory
import io.micronaut.context.annotation.Requires
import io.micronaut.context.exceptions.ConfigurationException
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres
import jakarta.inject.Singleton
import org.jooq.DSLContext
import org.jooq.SQLDialect
import org.jooq.conf.Settings
import org.jooq.impl.DSL
import java.io.File
import java.time.Duration
import javax.sql.DataSource

/** Where the database is: a configured URL, or (dev only) a Postgres kept in .data/pg. */
interface DatabaseLocation {
    val url: String
    val user: String
    val password: String
}

@Factory
class DatabaseFactory {
    @Singleton
    @Requires(property = "wakeel.embedded-postgres", value = "false", defaultValue = "false")
    fun configured(db: DbConfig): DatabaseLocation {
        if (db.url.isBlank()) throw ConfigurationException("DATABASE_URL is not set")
        return object : DatabaseLocation {
            override val url = db.url
            override val user = db.user
            override val password = db.password
        }
    }

    @Singleton
    @Requires(property = "wakeel.embedded-postgres", value = "true")
    @Requires(classes = [EmbeddedPostgres::class])
    fun embedded(): DatabaseLocation {
        val dir = File(".data/pg").absoluteFile.also { it.mkdirs() }
        val pg = EmbeddedPostgres.builder().setDataDirectory(dir).setCleanDataDirectory(false).setPort(54329).start()
        Runtime.getRuntime().addShutdownHook(Thread { pg.close() })
        return object : DatabaseLocation {
            override val url = pg.getJdbcUrl("postgres", "postgres")
            override val user = "postgres"
            override val password = "postgres"
        }
    }

    @Singleton
    @Bean(preDestroy = "close")
    fun dataSource(location: DatabaseLocation, db: DbConfig): HikariDataSource {
        val cfg = HikariConfig().apply {
            jdbcUrl = location.url
            username = location.user.ifBlank { null }
            password = location.password.ifBlank { null }
            maximumPoolSize = db.poolSize
            connectionTimeout = Duration.ofSeconds(10).toMillis()
        }
        return HikariDataSource(cfg).also { Migrations.migrate(it) }
    }

    @Singleton
    fun dsl(ds: DataSource): DSLContext =
        DSL.using(ds, SQLDialect.POSTGRES, Settings().withExecuteWithOptimisticLocking(false))
}
