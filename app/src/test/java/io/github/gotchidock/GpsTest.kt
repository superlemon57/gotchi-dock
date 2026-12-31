package io.github.gotchidock

import android.Manifest
import android.app.Application
import android.content.Context
import android.location.Location
import android.location.LocationManager
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import io.github.gotchidock.link.Fix
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class GpsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val manager = context.getSystemService(LocationManager::class.java)
    private val fixes = mutableListOf<Fix>()
    private val gps = Gps(context) { fixes += it }

    private fun send(provider: String, metres: Float) {
        shadowOf(manager).simulateLocation(
            Location(provider).apply {
                latitude = 48.0
                longitude = 2.0
                accuracy = metres
                time = System.currentTimeMillis()
                elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
            },
        )
        ShadowLooper.idleMainLooper()
    }

    private fun prepare(vararg permissions: String) {
        shadowOf(context as Application).grantPermissions(*permissions)
        for (p in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) shadowOf(manager).setProviderEnabled(p, true)
        SystemClock.setCurrentTimeMillis(1_000_000)
    }

    @Test fun `a position arrives without satellites, and stops with the link`() {
        prepare(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        gps.start(5)
        assertTrue(gps.active)
        send(LocationManager.NETWORK_PROVIDER, 40f)
        assertEquals(listOf(40f), fixes.map { it.accuracy })
        send(LocationManager.GPS_PROVIDER, 5f)
        assertEquals(5f, fixes.last().accuracy)
        gps.stop()
        val before = fixes.size
        send(LocationManager.GPS_PROVIDER, 6f)
        send(LocationManager.NETWORK_PROVIDER, 41f)
        assertEquals(before, fixes.size)
        for (p in manager.allProviders) assertTrue(p, shadowOf(manager).getLocationRequests(p).isEmpty())
    }

    @Test fun `nothing is asked without the permission`() {
        gps.start(5)
        assertEquals(false, gps.active)
    }
}
