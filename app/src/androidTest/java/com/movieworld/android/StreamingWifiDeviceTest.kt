package com.movieworld.android

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StreamingWifiDeviceTest {
    @Test fun streamingLockHasRequiredPermissionsAndReleasesOnThisDevice() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val lock = StreamingWifiLock(context)
        try { assertTrue(lock.isHeld) }
        finally { lock.close() }
        assertFalse(lock.isHeld)
        lock.close()
        assertFalse(lock.isHeld)
    }
}
