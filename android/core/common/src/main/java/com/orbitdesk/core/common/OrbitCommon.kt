package com.orbitdesk.core.common

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

/**
 * Single runtime metadata snapshot populated from `version.properties` via `BuildConfig`.
 */
data class OrbitVersionMetadata(
    val versionName: String,
    val versionCode: Int,
    val uniffiContractVersion: Int,
)

/**
 * Injectable coroutine dispatchers for deterministic testing across Android layers.
 */
interface OrbitDispatchers {
    val main: CoroutineDispatcher
    val io: CoroutineDispatcher
    val default: CoroutineDispatcher
}

object DefaultOrbitDispatchers : OrbitDispatchers {
    override val main: CoroutineDispatcher = Dispatchers.Main
    override val io: CoroutineDispatcher = Dispatchers.IO
    override val default: CoroutineDispatcher = Dispatchers.Default
}
