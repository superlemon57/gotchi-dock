package io.github.gotchidock

import androidx.test.core.app.ActivityScenario
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The real application and activity, from a cold start with nothing stored. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StartTest {
    private fun start() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { assertEquals(false, it.isFinishing) }
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            scenario.recreate()
        }
    }

    @Test @Config(sdk = [31]) fun oldest() = start()
    @Test @Config(sdk = [36]) fun recent() = start()
}
