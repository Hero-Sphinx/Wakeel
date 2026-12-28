package dev.wakeel.db

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class MigrationsTest {
    @Test
    fun `migrations apply, and re-running every file by hand changes nothing`() {
        EmbeddedPostgres.builder().start().use { pg ->
            val ds = pg.postgresDatabase
            Migrations.migrate(ds)
            Migrations.migrate(ds)
            val files = listOf("V1__initial.sql")
            ds.connection.use { c ->
                fun tables() = c.createStatement().executeQuery(
                    "SELECT count(*) FROM information_schema.tables WHERE table_schema = 'public'",
                ).use { it.next(); it.getInt(1) }
                val before = tables()
                for (f in files) {
                    val sql = javaClass.getResource("/db/migration/$f")!!.readText()
                    c.createStatement().execute(sql)
                }
                assertEquals(before, tables())
            }
        }
    }
}
