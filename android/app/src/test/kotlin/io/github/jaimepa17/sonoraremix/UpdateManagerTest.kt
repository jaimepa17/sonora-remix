package io.github.jaimepa17.sonoraremix

import io.github.jaimepa17.sonoraremix.update.UpdateManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateManagerTest {
    @Test
    fun compareVersionsHandlesSemverAndDevSuffix() {
        assertTrue(UpdateManager.compareVersions("0.1.2", "0.1.1") > 0)
        assertTrue(UpdateManager.compareVersions("0.2.0", "0.1.9") > 0)
        assertTrue(UpdateManager.compareVersions("0.1.1", "0.1.1-dev") > 0)
        assertEquals(0, UpdateManager.compareVersions("android-v0.1.1", "0.1.1"))
        assertTrue(UpdateManager.compareVersions("0.1.0", "0.1.1") < 0)
    }
}
