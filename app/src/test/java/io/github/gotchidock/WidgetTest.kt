package io.github.gotchidock

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.widget.FrameLayout
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.GlanceId
import androidx.glance.GlanceTheme
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.compose
import androidx.glance.appwidget.provideContent
import androidx.test.core.app.ApplicationProvider
import io.github.gotchidock.widget.WidgetContent
import io.github.gotchidock.widget.WidgetState
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h891dp-420dpi", application = Application::class)
class WidgetTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    private fun shot(name: String, w: Int, h: Int, state: WidgetState, face: FaceImage? = null, hidden: Boolean = false) {
        val widget = object : GlanceAppWidget() {
            override suspend fun provideGlance(context: Context, id: GlanceId) =
                provideContent { GlanceTheme { WidgetContent(state, face, hidden) } }
        }
        val views = runBlocking { widget.compose(context, size = DpSize(w.dp, h.dp)) }
        val parent = FrameLayout(context)
        val view = views.apply(context, parent)
        val d = context.resources.displayMetrics.density
        val (pw, ph) = (w * d).toInt() to (h * d).toInt()
        view.measure(View.MeasureSpec.makeMeasureSpec(pw, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(ph, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, pw, ph)
        val bitmap = Bitmap.createBitmap(pw, ph, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        File("build/screens").mkdirs()
        File("build/screens/widget-$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private val live = WidgetState("testgotchi", "(◕‿‿◕)", 1_767_321_120_000, true, 27, true)

    @Test fun small() = shot("small", 130, 56, live)
    @Test @Config(qualifiers = "+fr") fun smallPhone() = shot("small-fr", 184, 87, live.copy(face = "(⊙_⊙  )", captures = 26))
    @Test fun smallOff() = shot("small-off", 184, 87, live.copy(connected = false, gps = false))
    @Test fun wide() = shot("wide", 220, 110, live)
    @Test fun large() = shot("large", 300, 220, live)
    @Test fun stopped() = shot("stopped", 300, 220, live.copy(connected = false, gps = false))
    @Test fun screen() = shot("screen", 300, 220, live, Sample.face("happy"))
    @Test fun hidden() = shot("hidden", 220, 110, live, hidden = true)
    @Test @Config(qualifiers = "+night") fun night() = shot("night", 300, 220, live)
}
