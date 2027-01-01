package io.github.gotchidock

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import com.github.takahirom.roborazzi.captureRoboImage
import io.github.gotchidock.link.BootPhase
import io.github.gotchidock.link.BootProgress
import io.github.gotchidock.link.Capture
import io.github.gotchidock.link.Fix
import io.github.gotchidock.link.NetworkKind
import io.github.gotchidock.link.Pairing
import io.github.gotchidock.link.PiStatus
import io.github.gotchidock.link.Plugin
import io.github.gotchidock.link.Cred
import io.github.gotchidock.link.Lease
import io.github.gotchidock.link.RogueState
import io.github.gotchidock.link.Station
import io.github.gotchidock.link.ConvertResult
import io.github.gotchidock.link.Transport
import io.github.gotchidock.link.WifiAp
import io.github.gotchidock.link.WifiScan
import io.github.gotchidock.ui.Actions
import io.github.gotchidock.ui.Diagnosis
import io.github.gotchidock.ui.FullScreen
import io.github.gotchidock.ui.GotchiTheme
import io.github.gotchidock.ui.Page
import io.github.gotchidock.ui.Root
import io.github.gotchidock.ui.Setup
import io.github.gotchidock.ui.Tab
import java.io.File
import java.util.Locale
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private const val PHONE = "w411dp-h891dp-420dpi"

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = PHONE, application = android.app.Application::class)
class ScreensTest {
    @get:Rule
    val rule = createComposeRule()

    init {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        Locale.setDefault(Locale.UK)
    }

    private fun shot(name: String) = rule.onRoot().captureRoboImage("build/screens/$name.png")

    private fun show(name: String, qualifiers: String = "", font: Float = 1f, content: @Composable () -> Unit) {
        if (qualifiers.isNotEmpty()) RuntimeEnvironment.setQualifiers("+$qualifiers")
        RuntimeEnvironment.setFontScale(font)
        rule.setContent { GotchiTheme { Surface(Modifier.fillMaxSize(), content = content) } }
        rule.waitForIdle()
        shot(name)
    }

    @Composable
    private fun Home(live: Live = connected, saved: Saved = Sample.saved) = Root(live, saved, Pairing.Closed, Sample.actions)

    @Test fun home() {
        show("home") { Home() }
        rule.onNodeWithText("Connected over USB").assertIsDisplayed()
        rule.onNodeWithText("Position shared, ±4 m").assertIsDisplayed()
    }

    @Test fun homeDark() = show("home-dark", "night") { Home() }
    @Test fun homeLargeFont() = show("home-font2", font = 2f) { Home() }
    @Test fun homeFrench() = show("home-fr", "fr") { Home() }
    @Test fun homeTablet() = show("home-tablet", "w1280dp-h800dp-land-240dpi") { Home() }
    @Test fun homeFold() = show("home-fold", "w673dp-h841dp-420dpi") { Home() }

    @Test fun homeLost() {
        show("home-lost") { Home(connected.copy(pis = emptyMap(), last = connected.pis, links = setOf(Transport.USB))) }
        rule.onNodeWithText("Not connected").assertIsDisplayed()
        rule.onNodeWithText("Last picture at", substring = true).assertIsDisplayed()
    }

    @Test @Config(qualifiers = "w891dp-h411dp-land-420dpi") fun fullScreen() {
        show("full") { Home() }
        rule.onNodeWithContentDescription("Full screen").performClick()
        rule.waitForIdle()
        shot("full-controls")
        rule.onNodeWithContentDescription("Exit full screen").assertIsDisplayed()
        rule.mainClock.advanceTimeBy(5_000)
        shot("full-screen")
        rule.onNodeWithContentDescription("Exit full screen").assertDoesNotExist()
        rule.onRoot().performTouchInput { click(center) }
        rule.mainClock.advanceTimeBy(500)
        rule.onNodeWithContentDescription("Exit full screen").performClick()
        rule.onNodeWithText("Connected over USB").assertExists()
    }

    @Test @Config(qualifiers = "w891dp-h411dp-land-420dpi") fun fullScreenLost() =
        show("full-lost") { FullScreen(connected.copy(pis = emptyMap(), last = connected.pis), Sample.saved) {} }

    @Test fun commandsAskFirst() {
        var sent = ""
        show("home-menu") { Root(connected, Sample.saved, Pairing.Closed, Actions(facts = Sample.facts, command = { sent = it })) }
        rule.onNodeWithContentDescription("Restart or shut down").performClick()
        rule.onNodeWithText("Shut down the Pi").performClick()
        rule.onNodeWithText("Shut down the Pi?").assertIsDisplayed()
        assertEquals("", sent)
        rule.onNodeWithText("Shut down the Pi").performClick()
        assertEquals("shutdown", sent)
    }

    @Test fun boot() {
        rule.mainClock.autoAdvance = false
        rule.setContent { GotchiTheme { Home(Sample.booting) } }
        rule.mainClock.advanceTimeBy(600)
        shot("boot")
        rule.onNodeWithText("61 of 94").assertExists()
        rule.onNodeWithText("Screen stays on").assertExists()
    }

    @Test fun bootFailed() {
        show("boot-failed", "night") { Home(Sample.failed) }
        rule.onNodeWithText("Failed: bettercap.service").assertExists()
    }

    @Test fun captures() {
        show("captures") { Root(connected, Sample.saved, Pairing.Closed, Sample.actions, Tab.CAPTURES) }
        rule.onNodeWithText("ExampleNet").performClick()
        rule.waitForIdle()
        shot("capture-detail")
        rule.onNodeWithText("02:00:00:00:00:01").assertIsDisplayed()
        rule.onNodeWithText("Delete from the Pi").performScrollTo().performClick()
        rule.onNodeWithText("Delete this capture?").assertIsDisplayed()
    }

    @Test fun convert() {
        val hashes = "WPA*02*aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa*001122334455*0665eaa8c2a2*4578616d706c654e6574*...\nWPA*02*bbbb*001122334455*10ddb1a0c5b9*4578616d706c654e6574*..."
        val actions = Actions(facts = Sample.facts, convert = { ConvertResult.Ok(hashes, 2, false) })
        show("convert") { Root(connected, Sample.saved, Pairing.Closed, actions, Tab.CAPTURES) }
        rule.onNodeWithText("ExampleNet").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Convert").performScrollTo().performClick()
        rule.waitForIdle()
        shot("convert")
        rule.onNodeWithText("hashcat 22000").assertIsDisplayed()
        rule.onNodeWithText("Copy").assertIsDisplayed()
        rule.onNodeWithText("Ready to crack with hashcat: 2.").assertIsDisplayed()
    }

    @Test fun aps() {
        show("aps") { Root(connected, Sample.saved, Pairing.Closed, Sample.actions, Tab.CAPTURES) }
        rule.onNodeWithText("APs").performClick()
        rule.waitForIdle()
        shot("aps-list")
        rule.onNodeWithText("ExampleNet").performClick()
        rule.waitForIdle()
        shot("ap-detail")
        rule.onNodeWithText("Apple").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Clients").assertExists()
    }

    @Test fun notifications() {
        var seen = 0
        show("home-bell") { Root(connected.copy(events = Sample.events, unseen = 2), Sample.saved, Pairing.Closed, Actions(facts = Sample.facts, seen = { seen++ })) }
        rule.onNodeWithContentDescription("New notifications: 2").performClick()
        rule.waitForIdle()
        shot("notifications")
        assertEquals(1, seen)
        rule.onNodeWithText("New capture. Yum!").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("02:00:00:00:00:01").assertIsDisplayed()
    }

    @Test fun notificationsEmpty() {
        show("home") { Home() }
        rule.onNodeWithContentDescription("Notifications").performClick()
        rule.waitForIdle()
        shot("notifications-empty")
        rule.onNodeWithText("All quiet").assertIsDisplayed()
    }

    @Test fun captureFrench() {
        show("captures-fr", "fr-night") { Root(connected, Sample.saved, Pairing.Closed, Sample.actions, Tab.CAPTURES) }
        rule.onNodeWithText("ExampleNet").performClick()
        rule.waitForIdle()
        shot("capture-detail-fr")
    }

    @Test fun capturesOffline() = show("captures-offline") { Root(Live(running = true), Sample.saved, Pairing.Closed, Sample.actions, Tab.CAPTURES) }

    @Test fun rogueChosen() {
        show("rogue-chosen", "fr") {
            Root(connected.copy(rogue = RogueState(false, null, true, portalAvailable = true)), Sample.saved, Pairing.Closed, Sample.actions, Tab.ROGUE)
        }
        rule.onNodeWithText("TestLab").performClick()
        rule.waitForIdle()
        shot("rogue-chosen")
    }

    @Test fun plugins() {
        val plugins = listOf(Plugin("grid", true, true), Plugin("gps_listener", false, false))
        show("plugins") {
            io.github.gotchidock.ui.Plugins(connected, Sample.saved, Actions(facts = Sample.facts, listPlugins = { plugins })) {}
        }
        rule.waitForIdle()
        shot("plugins")
        rule.onNodeWithText("grid").assertIsDisplayed()
        rule.onNodeWithText("Running").assertIsDisplayed()
    }

    @Test fun lock() = show("lock") { io.github.gotchidock.ui.Lock {} }

    @Test fun logs() = show("logs") { Root(connected, Sample.saved, Pairing.Closed, Sample.actions, Tab.LOGS) }
    @Test fun logsDark() = show("logs-dark", "night") { Root(connected, Sample.saved, Pairing.Closed, Sample.actions, Tab.LOGS) }
    @Test fun settingsDevices() {
        show("settings-devices") { Root(connected, Sample.twoDevices, Pairing.Closed, Sample.actions, Tab.SETTINGS) }
        rule.onNodeWithText("192.0.2.7").assertIsDisplayed()
        rule.onNodeWithText("Add a device").performScrollTo().assertIsDisplayed()
    }

    @Test fun rogue() {
        var started = ""
        show("rogue") {
            Root(
                connected.copy(rogue = RogueState(false, null, true)),
                Sample.saved,
                Pairing.Closed,
                Actions(startRogue = { capture, _, _ -> started = capture.id; null }),
                Tab.ROGUE,
            )
        }
        rule.onNodeWithText("TestLab").performClick()
        rule.onNodeWithText("Start Rogue AP").performClick()
        rule.onNodeWithText("Start the Rogue AP?").assertIsDisplayed()
        assertEquals("", started)
        rule.onNodeWithText("Start the Rogue AP?").assertIsDisplayed()
    }

    @Test fun rogueActive() {
        show("rogue-active") {
            Root(
                connected.copy(rogue = RogueState(true, "0000000000000002", true)),
                Sample.saved, Pairing.Closed, Sample.actions, Tab.ROGUE,
            )
        }
        rule.onNodeWithText("Broadcasting TestLab").assertIsDisplayed()
        rule.onNodeWithText("Stop").assertIsDisplayed()
    }

    @Test fun rogueTwin() {
        show("rogue-twin") {
            Root(
                connected.copy(rogue = RogueState(
                    active = true, item = "0000000000000002", available = true,
                    portal = true, portalAvailable = true, twin = true,
                    clients = listOf(Station("a1b2c3d4e5f6a7b8", -42, "")),
                    leases = listOf(Lease("a1b2c3d4e5f6a7b8", "10.0.0.23", "Johns-iPhone")),
                    queries = listOf("captive.apple.com", "example.com"),
                    captured = listOf(Cred(0, "10.0.0.23", "lemon@lab", "hunter2")),
                )),
                Sample.saved, Pairing.Closed, Sample.actions, Tab.ROGUE,
            )
        }
        rule.onNodeWithText("Evil twin TestLab").assertIsDisplayed()
        rule.onNodeWithText("AP, DHCP and DNS up").assertIsDisplayed()
        rule.onNodeWithText("Associated", substring = true).assertIsDisplayed()
    }

    @Test fun rogueFrench() = show("rogue-fr", "fr") {
        Root(connected.copy(rogue = RogueState(false, null, true)), Sample.saved, Pairing.Closed, Sample.actions, Tab.ROGUE)
    }

    @Test fun settings() = show("settings") { Root(connected, Sample.saved, Pairing.Closed, Sample.actions, Tab.SETTINGS) }
    @Test fun theme() {
        var s = Settings()
        show("settings-theme", "night") { GotchiTheme(orange = true) { Root(connected, Sample.saved.copy(settings = Settings(orange = true)), Pairing.Closed, Actions(facts = Sample.facts, settings = { s = it(s) }), Tab.SETTINGS) } }
        rule.onNodeWithText("Gotchi Dock").performScrollTo().performClick()
        rule.onNodeWithText("Dark").performScrollTo().performClick()
        assertEquals(Settings(orange = true, shade = Shade.DARK), s)
        shot("settings-theme-low")
    }

    @Test fun settingsFrenchLarge() = show("settings-fr-font2", "fr", 2f) { Root(connected, Sample.saved, Pairing.Closed, Sample.actions, Tab.SETTINGS) }

    @Test fun setupWay() = show("setup-way") { Root(Live(), Saved(), Pairing.Closed, Sample.actions) }

    @Test fun setupConnect() {
        show("setup-connect") {
            Setup(Live(running = true), Saved(), Pairing.Closed, Actions(facts = { Facts(it, running = true) }), false, Page.CONNECT) {}
        }
        rule.onNodeWithText("Next").performScrollTo().assertIsNotEnabled()
    }

    @Test fun setupPlugin() = show("setup-plugin") { Setup(Live(running = true), Saved(), Pairing.Closed, Sample.actions, false, Page.PLUGIN) {} }

    @Test fun setupPair() {
        var typed = ""
        show("setup-pair") {
            Setup(Live(running = true), Saved(), Pairing.NeedsCode(120), Actions(facts = Sample.facts, submitCode = { typed = it }), false, Page.PAIR) {}
        }
        rule.onNodeWithText("Pair").assertIsNotEnabled()
        rule.onNodeWithText("Code").performTextInput("12a3456789")
        rule.onNodeWithText("Pair").assertIsEnabled().performScrollTo().performClick()
        assertEquals("123456", typed)
    }

    @Test fun setupPlainAsks() {
        var added = false
        show("setup-plain") {
            Setup(Live(running = true), Saved(), Pairing.Closed, Actions(facts = Sample.facts, addPlain = { _, _, _, _ -> added = true }), false, Page.PLAIN) {}
        }
        rule.onNodeWithText("Address or name of the Pi").performTextInput("192.0.2.7")
        rule.onNodeWithText("Use the web interface").performScrollTo().performClick()
        rule.onNodeWithText("Use an unencrypted link?").assertIsDisplayed()
        assertEquals(false, added)
        rule.onNodeWithText("Use it").performClick()
        assertEquals(true, added)
    }

    @Test fun diagnosis() = show("diagnosis") {
        Diagnosis(Live(running = true, usbPi = true), Sample.saved, Actions(facts = { Facts(it, running = true, usbPi = true, paired = true, gpsAllowed = true, gpsOn = true) }), Transport.USB, {}) {}
    }

    @Test fun diagnosisFrench() = show("diagnosis-fr", "fr-night") {
        Diagnosis(Live(running = true), Sample.saved, Actions(facts = { Facts(it, running = true, paired = true) }), Transport.USB, {}) {}
    }

    private val connected = Sample.connected
}

object Sample {
    private val now get() = android.os.SystemClock.elapsedRealtime()
    private const val DAY = 1_767_268_800L
    val facts: (Transport) -> Facts = { Facts(it, running = true, links = setOf(it), listening = true, connected = true, paired = true, gpsAllowed = true, gpsOn = true, piGps = "ok") }
    val actions = Actions(facts = facts)

    fun face(name: String) = FaceDecoder.decode(File(FakeGotchi.repo, "tools/fake-gotchi/faces/$name.png").readBytes())!!

    private val device = Device("0011223344556677", "testgotchi", tokenHash = "00", starts = listOf(128, 131, 140))
    val saved = Saved(listOf(device), Settings(enabled = true))
    val twoDevices = saved.copy(devices = listOf(device, Device("plain-192.0.2.7", "192.0.2.7", address = "192.0.2.7", web = true, pwnDroid = true)))

    val events = Live().note(EventKind.LOST, device.id, device.name, DAY * 1000).note(EventKind.CONNECTED, device.id, device.name, DAY * 1000 + 60_000)
        .note(EventKind.CAPTURE, device.id, "ExampleNet", DAY * 1000 + 120_000, "0000000000000001").events

    val status = PiStatus(
        "testgotchi", "(◕‿‿◕)", "Hi, I'm testgotchi.", "AUTO", "6", "12 (40)", "3 (27)", 27, 140, 47, 0.41, 750, "ok", "0.1.0",
    )
    val connected = Live(
        running = true,
        pis = mapOf(device.id to PiLive(Transport.USB, status = status, face = face("happy"), faceAt = DAY * 1000 + 52_320_000)),
        links = setOf(Transport.USB), listening = true, usbPi = true,
        fix = Fix(48.0, 2.0, 35.0, 4f, 0f, "2026-01-01T12:00:00Z", 0),
        captures = listOf(
            Capture("0000000000000001", "ExampleNet_020000000001", 48_200, DAY, 48.0, 2.0, kind = NetworkKind.SECURE),
            Capture("0000000000000002", "TestLab_020000000002", 9_100, DAY - 4000, 48.001, 2.002, kind = NetworkKind.OPEN),
            Capture("0000000000000003", "Guest5G_020000000003", 120_400, DAY - 90_000, kind = NetworkKind.HOTSPOT),
        ),
        capturesTotal = 3,
        convertAvailable = true,
        wifi = WifiScan(
            available = true, running = true, channels = emptyList(),
            aps = listOf(
                WifiAp(
                    "00000000000000a1", "ExampleNet", 6, -48, 2, true, true,
                    stations = listOf(Station("00000000000000b1", -58, "Apple"), Station("00000000000000b2", -74, "")),
                ),
                WifiAp("00000000000000a2", "FreeWifi", 11, -71, 0, false, false),
            ),
        ),
        logs = listOf(
            "[2026-01-01 12:00:01,120] [INFO] [MainThread] connecting to http://127.0.0.1:8081/api",
            "[2026-01-01 12:00:03,480] [DEBUG] [MainThread] loaded plugin gotchidock",
            "[2026-01-01 12:00:09,002] [INFO] [Thread-4] [epoch 12] duration=00:01:02 slept_for=00:00:30 blind=0 sad=0 bored=0",
            "[2026-01-01 12:00:11,300] [WARNING] [Thread-6] !!! captured new handshake on channel 6, -61 dBm: ExampleNet !!!",
            "[2026-01-01 12:00:15,010] [ERROR] [Thread-6] Error while fetching: timeout",
        ).mapIndexed { i, s -> LogBuffer.parse(i.toLong(), s) } + LogLine(9, "", "12 lines lost here", Level.NOTE),
    )
    private val progress = BootProgress(BootPhase.SERVICES, 61, 94, "bettercap.service", emptyList())
    private val bootLogs = listOf("systemd: Started Bluetooth service.", "systemd: Reached target Network.", "systemd: Starting bettercap api.rest service...")
        .mapIndexed { i, s -> LogLine(i.toLong(), "12:00:0$i", s, Level.INFO) }
    val booting = Live(
        running = true, usbPi = true, links = setOf(Transport.USB), logs = bootLogs,
        boot = Boot(now - 104_000, true, 131).reach(BootStage.PI, now - 30_000).reach(BootStage.LINK, now - 21_000)
            .progress(progress, now - 9_000),
    )
    val failed = booting.copy(boot = booting.boot!!.progress(progress.copy(phase = BootPhase.FAILED, failed = listOf("bettercap.service")), now))
}
