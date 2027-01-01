package io.github.gotchidock

import android.Manifest
import android.app.UiModeManager
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Intent
import android.hardware.biometrics.BiometricPrompt
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.PersistableBundle
import android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS
import android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS
import android.provider.Settings.ACTION_SETTINGS
import android.provider.Settings.ACTION_WIRELESS_SETTINGS
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import io.github.gotchidock.link.Capture
import io.github.gotchidock.ui.Actions
import io.github.gotchidock.ui.GotchiTheme
import io.github.gotchidock.ui.Root
import io.github.gotchidock.ui.LOCK_AUTHENTICATORS
import io.github.gotchidock.ui.Lock
import io.github.gotchidock.widget.FaceWidget
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.OutputStream

class MainActivity : ComponentActivity() {
    private var toWrite: (suspend (OutputStream) -> Boolean)? = null

    /** The app lock: true hides everything until the user passes a biometric or device credential. */
    private val locked = MutableStateFlow(false)
    private var authing = false

    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { answer ->
        if (answer.values.none { it } && answer.keys.none(::shouldShowRequestPermissionRationale)) openAppSettings()
        if (dock.store.saved.value.settings.enabled) DockService.start(this)
    }

    private val createFile = registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val write = toWrite ?: return@registerForActivityResult
        toWrite = null
        if (uri != null) lifecycleScope.launch { export(uri, write) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        locked.value = dock.store.saved.value.settings.biometricLock
        lifecycleScope.launch {
            combine(dock.live, dock.store.saved) { live, saved -> live.boot != null && live.boot.end == null && saved.settings.keepAwake }
                .distinctUntilChanged()
                .collect { awake ->
                    if (awake) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
        }
        lifecycleScope.launch {
            dock.store.saved.collect { saved ->
                val hide = saved.settings.hideContent
                if (Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(!hide)
                else if (hide) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }
        }
        lifecycleScope.launch {
            // Android remembers this for the app, and uses it from the first frame.
            dock.store.saved.map { it.settings.shade }.distinctUntilChanged().collect { shade ->
                getSystemService(UiModeManager::class.java).setApplicationNightMode(
                    when (shade) {
                        Shade.AUTO -> UiModeManager.MODE_NIGHT_AUTO
                        Shade.LIGHT -> UiModeManager.MODE_NIGHT_NO
                        Shade.DARK -> UiModeManager.MODE_NIGHT_YES
                    },
                )
            }
        }
        lifecycleScope.launch {
            dock.store.saved.map { it.settings.orange }.distinctUntilChanged().drop(1).collect { FaceWidget.refresh(applicationContext) }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                if (dock.store.saved.value.settings.enabled) DockService.start(this@MainActivity)
            }
        }
        setContent {
            val live by dock.live.collectAsStateWithLifecycle()
            val saved by dock.store.saved.collectAsStateWithLifecycle()
            val pairing by dock.pairing.collectAsStateWithLifecycle()
            val shut by locked.collectAsStateWithLifecycle()
            GotchiTheme(orange = saved.settings.orange) {
                if (shut) Lock(::authenticate) else Root(live, saved, pairing, actions)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        if (dock.store.saved.value.settings.biometricLock && locked.value) authenticate()
    }

    override fun onStop() {
        super.onStop()
        // Re-arm the lock for the next time the app comes forward.
        if (dock.store.saved.value.settings.biometricLock) locked.value = true
    }

    /** Ask for a biometric or the device credential, keeping the app shut until it succeeds. */
    private fun authenticate() {
        if (authing) return
        authing = true
        BiometricPrompt.Builder(this)
            .setTitle(getString(R.string.lock_title))
            .setAllowedAuthenticators(LOCK_AUTHENTICATORS)
            .build()
            .authenticate(CancellationSignal(), mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    authing = false
                    locked.value = false
                }

                override fun onAuthenticationError(code: Int, message: CharSequence) {
                    authing = false
                }
            })
    }

    private suspend fun export(uri: Uri, write: suspend (OutputStream) -> Boolean) {
        val ok = withContext(Dispatchers.IO) {
            try {
                contentResolver.openOutputStream(uri, "wt")?.use { write(it) } == true
            } catch (_: IOException) {
                false
            }
        }
        toast(if (ok) R.string.exported else R.string.export_failed)
    }

    private fun toast(text: Int) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    private fun save(name: String, write: suspend (OutputStream) -> Boolean) {
        toWrite = write
        try {
            createFile.launch(name)
        } catch (_: ActivityNotFoundException) {
            toWrite = null
            toast(R.string.no_file_picker)
        }
    }

    private fun open(vararg intents: Intent) {
        for (intent in intents) {
            try {
                return startActivity(intent)
            } catch (_: ActivityNotFoundException) {
            } catch (_: SecurityException) {
            }
        }
        toast(R.string.no_settings_screen)
    }

    private fun openAppSettings() = open(Intent(ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))

    private val actions = Actions(
        start = {
            DockService.start(this)
            if (Build.VERSION.SDK_INT >= 33) permissions.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
        },
        stop = { DockService.stop(this) },
        allowNetwork = { permissions.launch(arrayOf(Dock.LOCAL_NETWORK)) },
        allowLocation = {
            permissions.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
        },
        openSharing = {
            // Neither screen is part of the public API, so each one may be missing.
            open(
                Intent().setClassName("com.android.settings", "com.android.settings.TetherSettings"),
                Intent("android.settings.TETHER_SETTINGS"),
                Intent(ACTION_WIRELESS_SETTINGS),
                Intent(ACTION_SETTINGS),
            )
        },
        openLocation = { open(Intent(ACTION_LOCATION_SOURCE_SETTINGS), Intent(ACTION_SETTINGS)) },
        openAppSettings = ::openAppSettings,
        openLink = { open(Intent(Intent.ACTION_VIEW, it.toUri())) },
        copy = { text, sensitive ->
            val clip = ClipData.newPlainText("", text)
            if (sensitive && Build.VERSION.SDK_INT >= 33) {
                clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
            }
            getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
            // Android 13 and later show their own confirmation.
            if (Build.VERSION.SDK_INT < 33) toast(R.string.copied)
        },
        plugged = { dock.plugged() },
        seen = { dock.seen() },
        clearEvents = { dock.clearEvents() },
        cancelBoot = { dock.cancelBoot() },
        openPairing = { dock.openPairing() },
        closePairing = { dock.closePairing() },
        submitCode = { dock.submitCode(it) },
        setPairingAddress = { dock.pairingAddress = it },
        settings = { change -> dock.store.settings(change) },
        select = { dock.select(it) },
        removeDevice = { dock.remove(it) },
        findWeb = { dock.findWeb() },
        addPlain = { address, user, password, pwnDroid -> dock.addPlain(address, user, password, pwnDroid) },
        command = { name -> lifecycleScope.launch { toast(if (dock.command(name)) R.string.command_sent else R.string.command_failed) } },
        watchLogs = { dock.watchLogs(it) },
        exportText = { name, text -> save(name) { out -> out.write(text.toByteArray()); true } },
        loadCaptures = { more -> dock.loadCaptures(more) },
        exportCapture = { c: Capture, name -> save(name) { dock.saveCapture(c, it) } },
        deleteCapture = { c -> lifecycleScope.launch { if (!dock.deleteCapture(c)) toast(R.string.delete_failed) } },
        convert = { c -> dock.convertCapture(c) },
        refreshRogue = { item -> dock.refreshRogue(item) },
        startRogue = { c, encrypted, portal -> dock.startRogue(c, encrypted, portal) },
        stopRogue = { dock.stopRogue() },
        attackRogue = { c, action -> dock.attackRogue(c, action) },
        scanWifi = { dock.scanWifi() },
        setWifiChannel = { channel -> dock.setWifiChannel(channel) },
        listPlugins = { dock.listPlugins() },
        togglePlugin = { name, enabled -> dock.togglePlugin(name, enabled) },
        facts = { dock.facts(it) },
        phone = { "${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (${Build.VERSION.SDK_INT})" },
    )
}
