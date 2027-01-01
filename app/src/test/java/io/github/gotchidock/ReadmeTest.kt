package io.github.gotchidock

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.widget.FrameLayout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.GlanceId
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.compose
import androidx.glance.appwidget.provideContent
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import io.github.gotchidock.link.Cred
import io.github.gotchidock.link.Lease
import io.github.gotchidock.link.Pairing
import io.github.gotchidock.link.RogueState
import io.github.gotchidock.link.Station
import io.github.gotchidock.ui.FullScreen
import io.github.gotchidock.ui.GotchiTheme
import io.github.gotchidock.ui.Root
import io.github.gotchidock.ui.Tab
import io.github.gotchidock.widget.WidgetContent
import io.github.gotchidock.widget.WidgetState
import io.github.gotchidock.widget.WidgetTheme
import java.io.File
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The pictures of the README. `tools/readme_image.py` puts them together. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h891dp-420dpi", application = android.app.Application::class)
class ReadmeTest {
    @get:Rule
    val rule = createComposeRule()

    init {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        Locale.setDefault(Locale.UK)
    }

    private fun shot(name: String, content: @Composable () -> Unit) {
        rule.mainClock.autoAdvance = false
        rule.setContent {
            GotchiTheme(orange = true) { Surface(Modifier.fillMaxSize(), content = content) }
        }
        rule.mainClock.advanceTimeBy(4_000)
        rule.onRoot().captureRoboImage("build/screens/readme-$name.png")
    }

    private val orange = Sample.saved.copy(settings = Settings(enabled = true, orange = true))

    private fun tab(name: String, tab: Tab, live: Live = Sample.connected) = shot(name) { Root(live, orange, Pairing.Closed, Sample.actions, tab) }

    @Test fun home() = tab("home", Tab.HOME)
    @Test fun boot() = tab("boot", Tab.HOME, Sample.booting)
    @Test fun captures() = tab("captures", Tab.CAPTURES)
    @Test fun rogue() = tab("rogue", Tab.ROGUE, Sample.connected.copy(rogue = RogueState(
        active = true, item = "0000000000000002", available = true, portal = true, portalAvailable = true, twin = true,
        clients = listOf(Station("a1b2c3d4e5f6a7b8", -42, "")),
        leases = listOf(Lease("a1b2c3d4e5f6a7b8", "10.0.0.23", "Johns-iPhone")),
        queries = listOf("captive.apple.com", "example.com"),
        captured = listOf(Cred(0, "10.0.0.23", "lemon@lab", "hunter2")),
    )))
    @Test @Config(qualifiers = "+night") fun logs() = tab("logs", Tab.LOGS)
    @Test @Config(qualifiers = "w891dp-h411dp-land-night-420dpi") fun full() = shot("full") { FullScreen(Sample.connected, orange) {} }

    private fun save(name: String, width: Int, height: Int, draw: (Canvas) -> Unit) {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        draw(Canvas(bitmap))
        File("build/screens").mkdirs()
        File("build/screens/readme-$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun widget() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val state = WidgetState("testgotchi", "(◕‿‿◕)", 1_767_321_120_000, true, 27, true)
        val widget = object : GlanceAppWidget() {
            override suspend fun provideGlance(context: Context, id: GlanceId) = provideContent { WidgetTheme(true) { WidgetContent(state, null, false) } }
        }
        val view = runBlocking { widget.compose(app, size = DpSize(184.dp, 87.dp)) }.apply(app, FrameLayout(app))
        val density = app.resources.displayMetrics.density
        val (w, h) = (184 * density).toInt() to (87 * density).toInt()
        view.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, w, h)
        save("widget", w, h, view::draw)
    }

    @Test fun icon() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        save("icon", 1080, 1080) { canvas ->
            canvas.drawColor(app.getColor(R.color.launcher_background))
            app.getDrawable(R.drawable.launcher_foreground)!!.apply { setBounds(0, 0, 1080, 1080) }.draw(canvas)
        }
    }
}
