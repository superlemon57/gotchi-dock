package io.github.gotchidock

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.location.LocationRequest
import android.os.SystemClock
import io.github.gotchidock.link.Fix
import java.time.Instant
import java.time.temporal.ChronoUnit

/** Reads the position with the platform API. Runs only between [start] and [stop]. */
class Gps(private val context: Context, private val found: (Fix) -> Unit) : LocationListener {
    private val manager = context.getSystemService(LocationManager::class.java)
    private var seconds = 0
    private var still = Stillness()
    private var slowed = false
    var active = false
        private set

    val precise get() = context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
    val allowed get() = precise || context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
    val turnedOn get() = manager.isLocationEnabled

    private fun provider(): String? {
        val wanted = if (precise) {
            listOf(LocationManager.GPS_PROVIDER, LocationManager.FUSED_PROVIDER)
        } else {
            listOf(LocationManager.FUSED_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER)
        }
        return wanted.firstOrNull { manager.hasProvider(it) }
    }

    fun start(everySeconds: Int) {
        if (active && seconds == everySeconds) return
        stop()
        if (!allowed) return
        seconds = everySeconds
        still = Stillness()
        slowed = false
        active = request(everySeconds)
    }

    @SuppressLint("MissingPermission") // checked in start(); a late revocation is caught
    private fun request(every: Int): Boolean {
        val provider = provider() ?: return false
        val request = LocationRequest.Builder(every * 1000L)
            .setQuality(LocationRequest.QUALITY_HIGH_ACCURACY)
            .setMinUpdateIntervalMillis(every * 500L)
            .build()
        return try {
            manager.requestLocationUpdates(provider, request, context.mainExecutor, this)
            true
        } catch (_: SecurityException) {
            false
        }
    }

    fun stop() {
        if (active) manager.removeUpdates(this)
        active = false
    }

    override fun onLocationChanged(location: Location) {
        val age = (SystemClock.elapsedRealtimeNanos() - location.elapsedRealtimeNanos) / 1_000_000
        if (age > MAX_AGE_MS || (location.latitude == 0.0 && location.longitude == 0.0)) return
        found(
            Fix(
                latitude = location.latitude,
                longitude = location.longitude,
                altitude = if (location.hasAltitude()) location.altitude else null,
                accuracy = if (location.hasAccuracy()) location.accuracy else null,
                speed = if (location.hasSpeed()) location.speed else null,
                time = Instant.ofEpochMilli(location.time).truncatedTo(ChronoUnit.MILLIS).toString(),
                elapsed = location.elapsedRealtimeNanos / 1_000_000,
            ),
        )
        val slow = still.update(location.latitude, location.longitude, location.accuracy, SystemClock.elapsedRealtime())
        if (slow != slowed && active) {
            slowed = slow
            manager.removeUpdates(this)
            active = request(if (slow) maxOf(seconds, STILL_SECONDS) else seconds)
        }
    }

    override fun onProviderDisabled(provider: String) = Unit
    override fun onProviderEnabled(provider: String) = Unit

    companion object {
        /** The Pi refuses positions older than 30 s, so the slow pace stays below that. */
        const val STILL_SECONDS = 20
        const val MAX_AGE_MS = 25_000L
    }
}

/** True once the phone has stayed within its accuracy for two minutes. */
class Stillness(private val afterMs: Long = 120_000) {
    private var lat = 0.0
    private var lon = 0.0
    private var since = -1L

    fun update(latitude: Double, longitude: Double, accuracy: Float, now: Long): Boolean {
        val dy = (latitude - lat) * 111_320
        val dx = (longitude - lon) * 111_320 * Math.cos(Math.toRadians(latitude))
        if (since < 0 || Math.hypot(dx, dy) > maxOf(20f, accuracy)) {
            lat = latitude
            lon = longitude
            since = now
        }
        return now - since >= afterMs
    }
}
