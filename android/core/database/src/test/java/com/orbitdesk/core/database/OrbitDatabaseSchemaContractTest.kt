package com.orbitdesk.core.database

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OrbitDatabaseSchemaContractTest {

    private fun readExportedSchema(version: Int): String {
        val candidates = listOf(
            File("schemas/com.orbitdesk.core.database.OrbitDatabase/$version.json"),
            File("core/database/schemas/com.orbitdesk.core.database.OrbitDatabase/$version.json"),
        )
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Exported Room schema $version.json not found in ${candidates.map { it.absolutePath }}")
        return file.readText(Charsets.UTF_8)
    }

    @Test
    fun exportedRoomSchemaDeclaresExactFourteenApprovedTablesAndForeignKeys() {
        val rawJson = readExportedSchema(OrbitDatabase.SCHEMA_VERSION)
        val tableRegex = Regex(""""tableName"\s*:\s*"([^"]+)"""")
        val actualTables = tableRegex.findAll(rawJson).map { it.groupValues[1] }.toSet()

        assertEquals(OrbitDatabase.APPROVED_TABLE_NAMES.size, actualTables.size)
        assertEquals(OrbitDatabase.APPROVED_TABLE_NAMES, actualTables)
        assertTrue("Foreign keys must be declared in exported schema", rawJson.contains(""""foreignKeys""""))
        assertTrue("Indexes must be declared in exported schema", rawJson.contains(""""indices""""))
        assertTrue("Non-destructive migrations must be registered", OrbitDatabase.ALL_MIGRATIONS.size >= 5)
        assertEquals(1, OrbitDatabase.MIGRATION_1_2.startVersion)
        assertEquals(2, OrbitDatabase.MIGRATION_1_2.endVersion)
        assertEquals(3, OrbitDatabase.MIGRATION_3_4.startVersion)
        assertEquals(4, OrbitDatabase.MIGRATION_3_4.endVersion)
        assertEquals(4, OrbitDatabase.MIGRATION_4_5.startVersion)
        assertEquals(5, OrbitDatabase.MIGRATION_4_5.endVersion)
        assertEquals(5, OrbitDatabase.MIGRATION_5_6.startVersion)
        assertEquals(6, OrbitDatabase.MIGRATION_5_6.endVersion)
    }

    @Test
    fun exportedRoomSchemaContainsZeroRawSecretColumns() {
        val rawJson = readExportedSchema(OrbitDatabase.SCHEMA_VERSION)
        val columnRegex = Regex(""""columnName"\s*:\s*"([^"]+)"""")
        val columns = columnRegex.findAll(rawJson).map { it.groupValues[1].lowercase() }.toSet()
        assertTrue("Expected non-empty column list in schema", columns.isNotEmpty())

        val forbidden = listOf(
            "api_key",
            "password",
            "cookie",
            "access_token",
            "refresh_token",
            "raw_secret",
            "pin_hash",
            "private_key",
        )
        columns.forEach { col ->
            forbidden.forEach { bad ->
                assertFalse(
                    "Room schema must never store raw secret column '$col'",
                    col.contains(bad),
                )
            }
        }
    }
}
