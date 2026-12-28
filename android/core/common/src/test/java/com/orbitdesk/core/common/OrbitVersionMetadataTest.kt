package com.orbitdesk.core.common

import org.junit.Assert.assertEquals
import org.junit.Test

class OrbitVersionMetadataTest {
    @Test
    fun holdsAuthoritativeVersionFields() {
        val meta = OrbitVersionMetadata(
            versionName = "1.0.0",
            versionCode = 10000,
            uniffiContractVersion = 1,
        )
        assertEquals("1.0.0", meta.versionName)
        assertEquals(10000, meta.versionCode)
        assertEquals(1, meta.uniffiContractVersion)
    }
}
