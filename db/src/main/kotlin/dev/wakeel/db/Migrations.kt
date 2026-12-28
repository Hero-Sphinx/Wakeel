package dev.wakeel.db

import org.flywaydb.core.Flyway
import javax.sql.DataSource

/** Applies db/migration. Safe to run on every start: Flyway skips what's already applied. */
object Migrations {
    fun migrate(dataSource: DataSource) {
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate()
    }
}
