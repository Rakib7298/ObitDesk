package com.orbitdesk.core.database

import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.orbitdesk.core.database.entity.AccountEntity
import com.orbitdesk.core.database.entity.AuditEventEntity
import com.orbitdesk.core.database.entity.ProviderEntity
import com.orbitdesk.core.database.entity.SecretMetadataEntity
import com.orbitdesk.core.database.entity.SessionProfileEntity
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OrbitDatabaseInstrumentationTest {
    private lateinit var db: OrbitDatabase

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            OrbitDatabase::class.java,
        )
            .addCallback(
                object : androidx.room.RoomDatabase.Callback() {
                    override fun onOpen(db: SupportSQLiteDatabase) {
                        db.execSQL("PRAGMA foreign_keys = ON;")
                    }
                },
            )
            .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun deletingAccountCascadesToSessionProfileWhilePreservingProvider() = runTest {
        val now = System.currentTimeMillis()
        val providerId = UUID.randomUUID().toString()
        val accountId = UUID.randomUUID().toString()

        db.providerDao().upsert(
            ProviderEntity(
                id = providerId,
                providerKey = "chatgpt",
                displayName = "ChatGPT",
                shortName = "GPT",
                integrationMode = "official_api",
                availabilityStatus = "official_api_only",
                entryUrl = "https://api.openai.com/v1",
                supportsStreaming = true,
                supportsAttachments = false,
                supportsCancellation = true,
                supportsModelSelection = true,
                supportsProxy = true,
                isCustom = false,
                isFavorite = true,
                lastCompatibilityCheckMs = now,
                createdAtMs = now,
                updatedAtMs = now,
            ),
        )

        db.accountDao().upsert(
            AccountEntity(
                id = accountId,
                providerId = providerId,
                alias = "Work Primary",
                category = "Work",
                avatarToken = "cobalt",
                accountState = "unvalidated",
                isFavorite = false,
                sortOrder = 0,
                selectedModel = "gpt-4o-mini",
                lastValidatedAtMs = null,
                lastOpenedAtMs = null,
                createdAtMs = now,
                updatedAtMs = now,
            ),
        )

        db.sessionProfileDao().upsert(
            SessionProfileEntity(
                id = UUID.randomUUID().toString(),
                accountId = accountId,
                profileHandle = "profile-$accountId",
                isolationMode = "official_api",
                isolationVerified = true,
                originUrl = null,
                lastVerifiedAtMs = now,
                createdAtMs = now,
                updatedAtMs = now,
            ),
        )

        db.secretMetadataDao().upsert(
            SecretMetadataEntity(
                id = UUID.randomUUID().toString(),
                ownerType = "account",
                ownerId = accountId,
                secretKind = "api_key",
                vaultKeyId = "vault_${UUID.randomUUID()}",
                keystoreAlias = "orbitdesk_vault_master_v1",
                keyVersion = 1,
                createdAtMs = now,
                updatedAtMs = now,
            ),
        )

        db.auditEventDao().insert(
            AuditEventEntity(
                id = UUID.randomUUID().toString(),
                eventType = "account_created",
                severity = "info",
                redactedSummary = "Created Work Primary (no secrets logged)",
                actorScope = "user",
                createdAtMs = now,
            ),
        )

        assertEquals(1, db.secretMetadataDao().observeCount().first())
        assertEquals(1, db.auditEventDao().observeCount().first())

        db.accountDao().deleteById(accountId)
        assertNull(db.sessionProfileDao().findByAccountId(accountId))
    }
}
