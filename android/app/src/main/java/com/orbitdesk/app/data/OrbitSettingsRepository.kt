package com.orbitdesk.app.data

import com.orbitdesk.core.database.dao.AppSettingDao
import com.orbitdesk.core.database.entity.AppSettingEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

data class OrbitAppPreferences(
    val darkTheme: Boolean = true,
    val reducedMotion: Boolean = false,
    val onboardingCompleted: Boolean = false,
)

/**
 * Room-backed non-secret application preference repository (`app_settings` table).
 */
class OrbitSettingsRepository(
    private val appSettingDao: AppSettingDao,
) {
    val preferences: Flow<OrbitAppPreferences> = appSettingDao.observeAll().map { rows ->
        val map = rows.associate { it.settingKey to it.settingValue }
        OrbitAppPreferences(
            darkTheme = map[KEY_DARK_THEME]?.toBooleanStrictOrNull() ?: true,
            reducedMotion = map[KEY_REDUCED_MOTION]?.toBooleanStrictOrNull() ?: false,
            onboardingCompleted = map[KEY_ONBOARDING_COMPLETED]?.toBooleanStrictOrNull() ?: false,
        )
    }

    suspend fun setDarkTheme(enabled: Boolean) {
        save(KEY_DARK_THEME, enabled.toString())
    }

    suspend fun setReducedMotion(enabled: Boolean) {
        save(KEY_REDUCED_MOTION, enabled.toString())
    }

    suspend fun setOnboardingCompleted(completed: Boolean) {
        save(KEY_ONBOARDING_COMPLETED, completed.toString())
    }

    private suspend fun save(key: String, value: String) {
        appSettingDao.upsert(
            AppSettingEntity(
                id = "setting_$key",
                settingKey = key,
                settingValue = value,
                updatedAtMs = System.currentTimeMillis(),
            ),
        )
    }

    companion object {
        const val KEY_DARK_THEME = "appearance.dark_theme"
        const val KEY_REDUCED_MOTION = "appearance.reduced_motion"
        const val KEY_ONBOARDING_COMPLETED = "onboarding.completed"
    }
}
