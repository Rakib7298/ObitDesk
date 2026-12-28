package com.orbitdesk.core.database

import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OrbitDatabaseMigrationTest {

    @get:Rule
    val helper: MigrationTestHelper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        OrbitDatabase::class.java,
    )

    @Test
    fun migrate1To2PreservesSessionProfilesNonDestructively() {
        val dbName = "orbitdesk_migration_test_1_2.db"
        helper.createDatabase(dbName, 1).apply {
            execSQL("PRAGMA foreign_keys = ON;")
            execSQL(
                """
                INSERT INTO providers(
                    id, provider_key, display_name, short_name, integration_mode, availability_status,
                    entry_url, supports_streaming, supports_attachments, supports_cancellation,
                    supports_model_selection, supports_proxy, is_custom, is_favorite,
                    last_compatibility_check_ms, created_at_ms, updated_at_ms
                ) VALUES (
                    'prov-1', 'muse', 'Muse', 'Muse', 'web_session', 'web_session_supported',
                    'https://muse.ai/', 1, 0, 1, 0, 0, 0, 0, 1000, 1000, 1000
                )
                """.trimIndent(),
            )
            execSQL(
                """
                INSERT INTO accounts(
                    id, provider_id, alias, category, avatar_token, account_state,
                    is_favorite, sort_order, selected_model, last_validated_at_ms,
                    last_opened_at_ms, created_at_ms, updated_at_ms
                ) VALUES (
                    'acc-1', 'prov-1', 'Work Muse', 'Work', 'cobalt', 'active',
                    0, 0, NULL, 1000, 1000, 1000, 1000
                )
                """.trimIndent(),
            )
            execSQL(
                """
                INSERT INTO session_profiles(
                    id, account_id, profile_handle, isolation_mode, isolation_verified,
                    origin_url, last_verified_at_ms, created_at_ms, updated_at_ms
                ) VALUES (
                    'sp-1', 'acc-1', 'odp_0123456789abcdef0123456789abcdef',
                    'webview_multi_profile', 0, 'https://muse.ai/', NULL, 1000, 1000
                )
                """.trimIndent(),
            )
            close()
        }

        val migrated2 = helper.runMigrationsAndValidate(dbName, 2, true, OrbitDatabase.MIGRATION_1_2)
        migrated2.query("SELECT profile_handle, profile_state FROM session_profiles WHERE account_id = 'acc-1'").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals("odp_0123456789abcdef0123456789abcdef", cursor.getString(0))
            assertEquals("INITIALIZING", cursor.getString(1))
        }
        migrated2.close()

        val migrated3 = helper.runMigrationsAndValidate(dbName, 3, true, OrbitDatabase.MIGRATION_2_3)
        migrated3.query("SELECT alias, is_enabled, priority, color_hex FROM accounts WHERE id = 'acc-1'").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals("Work Muse", cursor.getString(0))
            assertEquals(1, cursor.getInt(1))
            assertEquals(100, cursor.getInt(2))
            assertEquals("#3B82F6", cursor.getString(3))
        }
        migrated3.close()

        val migrated4 = helper.runMigrationsAndValidate(dbName, 4, true, OrbitDatabase.MIGRATION_3_4)
        migrated4.query(
            "SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name IN ('workspaces','workspace_members','workspace_invitations','channels','chat_messages','shared_ai_conversations')",
        ).use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals(6, cursor.getInt(0))
        }
        migrated4.close()

        val migrated5 = helper.runMigrationsAndValidate(dbName, 5, true, OrbitDatabase.MIGRATION_4_5)
        migrated5.query(
            "SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name IN ('shared_files','file_versions','file_permissions','chat_attachments')",
        ).use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals(4, cursor.getInt(0))
        }
        migrated5.close()

        val migrated6 = helper.runMigrationsAndValidate(dbName, 6, true, OrbitDatabase.MIGRATION_5_6)
        migrated6.query(
            "SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name IN ('meetings','meeting_participants','meeting_invitations','meeting_events','meeting_transcripts','meeting_summaries')",
        ).use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals(6, cursor.getInt(0))
        }
        migrated6.close()
    }
}
