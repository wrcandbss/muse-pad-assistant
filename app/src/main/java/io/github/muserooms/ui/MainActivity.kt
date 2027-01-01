package io.github.muserooms.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.WindowInsets
import android.widget.FrameLayout
import io.github.muserooms.command.CommandPermissions
import io.github.muserooms.input.KeyBinding
import io.github.muserooms.screen.ScreenGeometry
import io.github.muserooms.screen.readScreenGeometry
import io.github.muserooms.service.MuseRoomsRuntime
import io.github.muserooms.service.MuseRoomsService
import io.github.muserooms.service.MuseRoomsUiState
import io.github.muserooms.service.OwnerPin
import io.github.muserooms.service.runtimeControls
import io.github.muserooms.ui.mark.MarkArt
import io.github.muserooms.ui.settings.OwnerGate
import io.github.muserooms.ui.settings.PinPad
import io.github.muserooms.ui.settings.SettingsHost
import io.github.muserooms.ui.settings.SettingsPickers
import io.github.muserooms.ui.settings.SettingsScreen
import io.github.muserooms.ui.settings.TokenDialog
import io.github.muserooms.ui.setup.SetupHost
import io.github.muserooms.ui.setup.SetupScreen
import io.github.muserooms.ui.status.ResultBanner
import io.github.muserooms.ui.status.VOLUME_HUD_W
import io.github.muserooms.ui.status.VolumeHud
import io.github.muserooms.ui.status.VolumeKeys
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Assistant configuration, pairing, permissions, and key-binding console styled in the
 * crisp warm-ivory ("素笺浅米") palette at native density without whole-view bitmap scaling.
 */
class MainActivity : Activity() {
    private val app by lazy { runtimeControls() }
    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var geo: ScreenGeometry

    private lateinit var rootFrame: FrameLayout
    private lateinit var setup: SetupScreen
    private lateinit var settingsOverlay: FrameLayout
    private lateinit var banner: ResultBanner
    private lateinit var volume: VolumeKeys

    private val markArt by lazy { MarkArt(this) }
    private val still = StillPicture(uiScope) { renderNow() }

    private val ownerPin by lazy { OwnerPin.of(this) }
    private val pinPad by lazy { PinPad(this, rootFrame, uiScope, {}) {} }
    private val owner by lazy {
        OwnerGate(this, ownerPin, pinPad, { app.state.value }) {
            settings.render(app.state.value, still.bitmap)
        }
    }
    private val pickers by lazy { SettingsPickers(this, uiScope, app) }
    private val tokenDialog by lazy { TokenDialog(this, app.pairing) }
    private val settings: SettingsScreen by lazy {
        SettingsScreen(this, uiScope, settingsHost, app, pickers, tokenDialog, owner, ownerPin)
    }

    private val settingsHost = object : SettingsHost {
        override fun touched() = Unit
        override fun close() { moveTaskToBack(true) }
        override fun message(text: String) = banner.show(text)
        override fun requestMicPermission() = requestRuntimePermissionsIfNeeded(force = true)
    }

    private val setupHost = object : SetupHost {
        override val pinIsSet get() = ownerPin.isSet
        override fun touched() = Unit
        override fun enterToken() = tokenDialog.show()
        override fun setNewPin(onSet: () -> Unit) = owner.setNewPin(onSet)
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(io.github.muserooms.admin.PreviewLocale.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        geo = readScreenGeometry(this)

        MuseRoomsRuntime.initialize(this)
        MuseRoomsService.start(this)

        buildLayout()
        applySystemBars()
        requestRuntimePermissionsIfNeeded()

        uiScope.launch {
            app.state.map { it.copy(micRms = 0, pttDurationMs = 0L) }.distinctUntilChanged().collect { st ->
                renderState(st)
            }
        }
    }

    private fun buildLayout() {
        rootFrame = FrameLayout(this).apply { setBackgroundColor(0xFFEAE4D8.toInt()) }
        setup = SetupScreen(this, still, setupHost, app.state, app.pairing)
        settingsOverlay = settings.build()

        // Settings and Setup render natively at device dp/sp so text and icons stay razor-sharp
        rootFrame.addView(settingsOverlay, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        rootFrame.addView(setup.view, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        val volumeHud = VolumeHud(this)
        volume = VolumeKeys(this, volumeHud)
        rootFrame.placeScaled(geo, volumeHud.view, (geo.designW - VOLUME_HUD_W) / 2, 20, VOLUME_HUD_W, 48)

        banner = ResultBanner(this)
        rootFrame.addView(banner.layer, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        setContentView(rootFrame)
    }

    override fun onResume() {
        super.onResume()
        volume.listen()
        MuseRoomsRuntime.refreshPermissions()
        renderNow()

        val permissions = MuseRoomsRuntime.commandPermissions
        permissions.openSettings = ::openCommandSettings
        val command = permissions.takeOnReturn() ?: return
        uiScope.launch {
            val message = withContext(Dispatchers.IO) {
                command.retry(SystemClock.elapsedRealtime(), this@MainActivity) { name, params, ownerKey ->
                    MuseRoomsRuntime.executeDeviceCommand(name, params, ownerKey)
                }
            }
            banner.show(message)
        }
    }

    override fun onPause() {
        KeyBinding.isCapturing = false
        KeyBinding.onCaptured = null
        volume.stopListening()
        MuseRoomsRuntime.commandPermissions.openSettings = null
        super.onPause()
    }

    override fun onDestroy() {
        KeyBinding.isCapturing = false
        KeyBinding.onCaptured = null
        pickers.dismiss()
        tokenDialog.dismiss()
        uiScope.cancel()
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        geo = readScreenGeometry(this)
        MuseRoomsRuntime.onConfigurationChanged()
    }

    @SuppressLint("GestureBackNavigation")
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (pinPad.isOpen) {
            pinPad.close()
            return
        }
        val st = app.state.value
        if (st.setupOverrideStep != null && st.hasSdkToken && st.isPaired) {
            app.pairing.openSetupStep(null)
            return
        }
        @Suppress("DEPRECATION")
        super.onBackPressed()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val code = event.keyCode
        if (KeyBinding.isCapturing && (code != KeyEvent.KEYCODE_UNKNOWN || event.scanCode > 0)) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                KeyBinding.isCapturing = false
                val trigger = KeyBinding.setFromEvent(this, event)
                val cb = KeyBinding.onCaptured
                KeyBinding.onCaptured = null
                cb?.invoke(trigger) ?: run {
                    banner.show("已绑定: ${trigger.label()}")
                    renderNow()
                }
            }
            return true
        }
        val up = code == KeyEvent.KEYCODE_VOLUME_UP
        if (up || code == KeyEvent.KEYCODE_VOLUME_DOWN) {
            if (event.action == KeyEvent.ACTION_DOWN) volume.press(up)
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun renderNow() = renderState(app.state.value)

    private fun renderState(st: MuseRoomsUiState) {
        if (isDestroyed) return
        val inSetup = st.setupOverrideStep != null || !st.hasSdkToken || !st.isPaired
        still.follow(st.avatarAssets)
        if (inSetup) {
            settingsOverlay.visibility = View.GONE
            setup.view.visibility = View.VISIBLE
            setup.render(st)
        } else {
            setup.view.visibility = View.GONE
            settingsOverlay.visibility = View.VISIBLE
            settings.render(st, still.bitmap)
        }
    }

    private fun openCommandSettings(command: CommandPermissions.Pending): Boolean {
        if (!command.brightness) return false
        return try {
            startActivity(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:$packageName")))
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    private fun requestRuntimePermissionsIfNeeded(force: Boolean = false) {
        val needed = mutableListOf<String>()
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            needed += Manifest.permission.RECORD_AUDIO
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (checkSelfPermission(Manifest.permission.BLUETOOTH_ADVERTISE) != PackageManager.PERMISSION_GRANTED) {
                needed += Manifest.permission.BLUETOOTH_ADVERTISE
            }
            if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
                needed += Manifest.permission.BLUETOOTH_CONNECT
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            needed += Manifest.permission.POST_NOTIFICATIONS
        }
        if (needed.isNotEmpty() && (force || needed.isNotEmpty())) {
            requestPermissions(needed.toTypedArray(), REQ_PERMISSIONS)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        MuseRoomsRuntime.refreshPermissions()
        renderNow()
    }

    private fun applySystemBars() {
        @Suppress("DEPRECATION")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.insetsController?.show(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
        }
    }

    private companion object {
        const val REQ_PERMISSIONS = 2001
    }
}
