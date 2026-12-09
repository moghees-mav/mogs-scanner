package com.mogs.scanner.data.db

import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Migration-test scaffolding for the committed schema (T-06, ADR 008 section 11).
 *
 * Version 1 is the first schema, so there is no migration to run yet. This test proves that the
 * exported schema is present as an androidTest asset and that `MigrationTestHelper` can create the
 * database from it — the exact thing the first real migration test will build on:
 *
 * ```
 * helper.createDatabase(DB_NAME, 1).close()
 * helper.runMigrationsAndValidate(DB_NAME, 2, true, MIGRATION_1_2).close()
 * ```
 */
@RunWith(AndroidJUnit4::class)
class MogsDatabaseMigrationTest {

    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        MogsDatabase::class.java,
    )

    @Test
    fun exportedVersionOneSchemaCreatesEveryTable() {
        helper.createDatabase(DB_NAME, MogsDatabase.VERSION).use { database ->
            val tables = mutableSetOf<String>()
            database.query("SELECT name FROM sqlite_master WHERE type = 'table'").use { cursor ->
                while (cursor.moveToNext()) {
                    tables += cursor.getString(0)
                }
            }

            assertTrue("projects table missing: $tables", tables.contains("projects"))
            assertTrue("pages table missing: $tables", tables.contains("pages"))
            assertTrue("derived_artifacts table missing: $tables", tables.contains("derived_artifacts"))
        }
    }

    @Test
    fun exportedVersionOneSchemaHasThePageColumns() {
        helper.createDatabase(DB_NAME, MogsDatabase.VERSION).use { database ->
            val columns = mutableListOf<String>()
            database.query("PRAGMA table_info(pages)").use { cursor ->
                val nameIndex = cursor.getColumnIndexOrThrow("name")
                while (cursor.moveToNext()) {
                    columns += cursor.getString(nameIndex)
                }
            }

            assertEquals(PAGE_COLUMNS, columns)
        }
    }

    private companion object {
        const val DB_NAME = "migration-test.db"
        val PAGE_COLUMNS = listOf(
            "id",
            "projectId",
            "originalPath",
            "contourJson",
            "filterSpecJson",
            "rotation",
            "orderIndex",
            "revision",
            "createdAt",
            "contourNeedsReview",
            "originalMissing",
        )
    }
}
