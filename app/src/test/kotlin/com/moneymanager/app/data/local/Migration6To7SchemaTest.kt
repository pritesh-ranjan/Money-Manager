package com.moneymanager.app.data.local

import androidx.sqlite.db.SupportSQLiteDatabase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

class Migration6To7SchemaTest {

    @Test
    fun testMigration6To7_versions() {
        assertEquals(6, Migrations.MIGRATION_6_7.startVersion)
        assertEquals(7, Migrations.MIGRATION_6_7.endVersion)
    }

    @Test
    fun testMigration6To7_createsAlertRulesTableAndSeedsDefaults() {
        val capturedSqls = mutableListOf<String>()

        val fakeDb = Proxy.newProxyInstance(
            SupportSQLiteDatabase::class.java.classLoader,
            arrayOf(SupportSQLiteDatabase::class.java)
        ) { _, method, args ->
            if (method.name == "execSQL" && args != null && args.isNotEmpty()) {
                capturedSqls.add((args[0] as String).trim())
            }
            null
        } as SupportSQLiteDatabase

        Migrations.MIGRATION_6_7.migrate(fakeDb)

        val fullScript = capturedSqls.joinToString("\n")
        assertTrue(
            "Must create alert_rules table",
            fullScript.contains("CREATE TABLE IF NOT EXISTS `alert_rules`")
        )
        assertTrue("Must define uid", fullScript.contains("`uid` TEXT NOT NULL"))
        assertTrue("Must define type", fullScript.contains("`type` TEXT NOT NULL"))
        assertTrue("Must define isEnabled", fullScript.contains("`isEnabled` INTEGER NOT NULL"))
        assertTrue("Must define isSystemDefault", fullScript.contains("`isSystemDefault` INTEGER NOT NULL"))
        assertTrue("Must define createdAt", fullScript.contains("`createdAt` INTEGER NOT NULL"))
        assertTrue(
            "Must create type index",
            fullScript.contains("CREATE INDEX IF NOT EXISTS `index_alert_rules_type`")
        )
        val insertCount = capturedSqls.count { it.startsWith("INSERT OR IGNORE INTO `alert_rules`") }
        assertEquals(3, insertCount)
    }
}
