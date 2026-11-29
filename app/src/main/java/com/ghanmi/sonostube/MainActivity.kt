package com.ghanmi.sonostube

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import com.ghanmi.sonostube.playback.SonosControlService
import com.ghanmi.sonostube.ui.AppRoot
import com.ghanmi.sonostube.ui.theme.SonosTubeTheme

const val LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"

class MainActivity : ComponentActivity() {

    private val repo get() = SonosTubeApp.instance.sonos
    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        repo.refresh()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= 33) {
            val needed = (listOf(Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.NEARBY_WIFI_DEVICES) +
                if (Build.VERSION.SDK_INT >= 36) listOf(LOCAL_NETWORK) else emptyList())
                .filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
            if (needed.isNotEmpty()) permissions.launch(needed.toTypedArray())
        }
        setContent { SonosTubeTheme { AppRoot() } }
    }

    override fun onStart() {
        super.onStart()
        repo.startPolling()
        repo.refresh()
        // Media session + notification + lock-screen controls for the Sonos group.
        SonosControlService.start(this)
    }

    override fun onStop() {
        repo.stopPolling()
        super.onStop()
    }

    /** Hardware volume keys control the Sonos group volume while the app is open. */
    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (repo.selectedGroup() != null) {
            when (keyCode) {
                KeyEvent.KEYCODE_VOLUME_UP -> { repo.adjustVolume(+2); return true }
                KeyEvent.KEYCODE_VOLUME_DOWN -> { repo.adjustVolume(-2); return true }
            }
        }
        return super.onKeyDown(keyCode, event)
    }
}
