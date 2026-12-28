package com.orbitdesk.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.orbitdesk.core.database.entity.AccountEntity
import com.orbitdesk.core.database.entity.AccountProxyAssignmentEntity
import com.orbitdesk.core.database.entity.AppSettingEntity
import com.orbitdesk.core.database.entity.AttachmentEntity
import com.orbitdesk.core.database.entity.AuditEventEntity
import com.orbitdesk.core.database.entity.NoteEntity
import com.orbitdesk.core.database.entity.PromptTemplateEntity
import com.orbitdesk.core.database.entity.ProviderEntity
import com.orbitdesk.core.database.entity.ProxyProfileEntity
import com.orbitdesk.core.database.entity.SecretMetadataEntity
import com.orbitdesk.core.database.entity.SessionProfileEntity
import com.orbitdesk.core.database.entity.TaskEntity
import com.orbitdesk.core.database.entity.TaskTargetEntity
import com.orbitdesk.core.database.entity.VpnProfileEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface ProviderDao {
    @Query("SELECT * FROM providers ORDER BY is_favorite DESC, display_name ASC")
    fun observeAll(): Flow<List<ProviderEntity>>

    @Query("SELECT * FROM providers ORDER BY is_favorite DESC, display_name ASC")
    suspend fun findAll(): List<ProviderEntity>

    @Query("SELECT * FROM providers WHERE id = :id LIMIT 1")
    suspend fun findById(id: String): ProviderEntity?

    @Query("SELECT * FROM providers WHERE provider_key = :key LIMIT 1")
    suspend fun findByKey(key: String): ProviderEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(provider: ProviderEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(providers: List<ProviderEntity>)
}

@Dao
interface AccountDao {
    @Query("SELECT * FROM accounts ORDER BY is_preferred DESC, priority ASC, sort_order ASC, created_at_ms DESC")
    fun observeAll(): Flow<List<AccountEntity>>

    @Query("SELECT * FROM accounts ORDER BY is_preferred DESC, priority ASC, sort_order ASC, created_at_ms DESC")
    suspend fun findAll(): List<AccountEntity>

    @Query("SELECT * FROM accounts WHERE provider_id = :providerId ORDER BY is_preferred DESC, priority ASC, sort_order ASC")
    suspend fun findByProviderId(providerId: String): List<AccountEntity>

    @Query("SELECT * FROM accounts WHERE id = :id LIMIT 1")
    suspend fun findById(id: String): AccountEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(account: AccountEntity)

    @Query(
        "UPDATE accounts SET account_state = :state, last_error_code = :lastErrorCode, updated_at_ms = :updatedAtMs WHERE id = :id",
    )
    suspend fun updateLifecycleState(
        id: String,
        state: String,
        lastErrorCode: String?,
        updatedAtMs: Long,
    )

    @Query("UPDATE accounts SET is_preferred = 0, updated_at_ms = :updatedAtMs WHERE provider_id = :providerId")
    suspend fun clearPreferredForProvider(providerId: String, updatedAtMs: Long)

    @Query("DELETE FROM accounts WHERE id = :id")
    suspend fun deleteById(id: String)
}

@Dao
interface SessionProfileDao {
    @Query("SELECT * FROM session_profiles WHERE account_id = :accountId LIMIT 1")
    suspend fun findByAccountId(accountId: String): SessionProfileEntity?

    @Query("SELECT * FROM session_profiles WHERE profile_handle = :profileHandle LIMIT 1")
    suspend fun findByProfileHandle(profileHandle: String): SessionProfileEntity?

    @Query("SELECT * FROM session_profiles ORDER BY updated_at_ms DESC")
    suspend fun findAll(): List<SessionProfileEntity>

    @Query("SELECT * FROM session_profiles ORDER BY updated_at_ms DESC")
    fun observeAll(): Flow<List<SessionProfileEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(profile: SessionProfileEntity)

    @Query(
        "UPDATE session_profiles SET profile_state = :profileState, last_error_code = :lastErrorCode, updated_at_ms = :updatedAtMs WHERE account_id = :accountId",
    )
    suspend fun updateProfileState(
        accountId: String,
        profileState: String,
        lastErrorCode: String?,
        updatedAtMs: Long,
    )

    @Query(
        "UPDATE session_profiles SET webview_provider_version = :providerVersion, isolation_verified = 0, last_verified_at_ms = NULL, updated_at_ms = :updatedAtMs WHERE account_id = :accountId",
    )
    suspend fun invalidateVerificationForProviderChange(
        accountId: String,
        providerVersion: String,
        updatedAtMs: Long,
    )

    @Query("DELETE FROM session_profiles WHERE account_id = :accountId")
    suspend fun deleteByAccountId(accountId: String)
}

@Dao
interface SecretMetadataDao {
    @Query("SELECT * FROM secret_metadata WHERE vault_key_id = :vaultKeyId LIMIT 1")
    suspend fun findByVaultKeyId(vaultKeyId: String): SecretMetadataEntity?

    @Query("SELECT * FROM secret_metadata WHERE owner_type = :ownerType AND owner_id = :ownerId")
    suspend fun findByOwner(ownerType: String, ownerId: String): List<SecretMetadataEntity>

    @Query("SELECT COUNT(*) FROM secret_metadata")
    fun observeCount(): Flow<Int>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(meta: SecretMetadataEntity)

    @Query("DELETE FROM secret_metadata WHERE vault_key_id = :vaultKeyId")
    suspend fun deleteByVaultKeyId(vaultKeyId: String)
}

@Dao
interface PromptTemplateDao {
    @Query("SELECT * FROM prompt_templates ORDER BY is_favorite DESC, updated_at_ms DESC")
    fun observeAll(): Flow<List<PromptTemplateEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(template: PromptTemplateEntity)

    @Query("DELETE FROM prompt_templates WHERE id = :id")
    suspend fun deleteById(id: String)
}

@Dao
interface NoteDao {
    @Query("SELECT * FROM notes ORDER BY is_pinned DESC, updated_at_ms DESC")
    fun observeAll(): Flow<List<NoteEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(note: NoteEntity)

    @Query("DELETE FROM notes WHERE id = :id")
    suspend fun deleteById(id: String)
}

@Dao
interface TaskDao {
    @Query("SELECT * FROM tasks ORDER BY created_at_ms DESC")
    fun observeAllTasks(): Flow<List<TaskEntity>>

    @Query("SELECT * FROM task_targets WHERE task_id = :taskId ORDER BY sequence_no ASC")
    fun observeTargetsForTask(taskId: String): Flow<List<TaskTargetEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTask(task: TaskEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTargets(targets: List<TaskTargetEntity>)

    @Query("DELETE FROM tasks WHERE id = :taskId")
    suspend fun deleteTask(taskId: String)
}

@Dao
interface ProxyDao {
    @Query("SELECT * FROM proxy_profiles ORDER BY name ASC")
    fun observeProfiles(): Flow<List<ProxyProfileEntity>>

    @Query("SELECT * FROM account_proxy_assignments WHERE account_id = :accountId LIMIT 1")
    suspend fun findAssignmentForAccount(accountId: String): AccountProxyAssignmentEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertProfile(profile: ProxyProfileEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAssignment(assignment: AccountProxyAssignmentEntity)

    @Query("DELETE FROM proxy_profiles WHERE id = :profileId")
    suspend fun deleteProfile(profileId: String)
}

@Dao
interface VpnProfileDao {
    @Query("SELECT * FROM vpn_profiles ORDER BY is_active DESC, name ASC")
    fun observeAll(): Flow<List<VpnProfileEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(profile: VpnProfileEntity)

    @Query("DELETE FROM vpn_profiles WHERE id = :profileId")
    suspend fun deleteById(profileId: String)
}

@Dao
interface AppSettingDao {
    @Query("SELECT * FROM app_settings")
    fun observeAll(): Flow<List<AppSettingEntity>>

    @Query("SELECT setting_value FROM app_settings WHERE setting_key = :key LIMIT 1")
    suspend fun getValue(key: String): String?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(setting: AppSettingEntity)
}

@Dao
interface AttachmentDao {
    @Query("SELECT * FROM attachments WHERE task_id = :taskId ORDER BY created_at_ms ASC")
    suspend fun findByTaskId(taskId: String): List<AttachmentEntity>

    @Query("SELECT * FROM attachments WHERE note_id = :noteId ORDER BY created_at_ms ASC")
    suspend fun findByNoteId(noteId: String): List<AttachmentEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(attachment: AttachmentEntity)
}

@Dao
interface AuditEventDao {
    @Query("SELECT * FROM audit_events ORDER BY created_at_ms DESC LIMIT :limit")
    fun observeRecent(limit: Int = 100): Flow<List<AuditEventEntity>>

    @Query("SELECT COUNT(*) FROM audit_events")
    fun observeCount(): Flow<Int>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(event: AuditEventEntity)
}
