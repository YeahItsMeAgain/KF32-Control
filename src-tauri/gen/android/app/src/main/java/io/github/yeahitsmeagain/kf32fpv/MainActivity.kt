package io.github.yeahitsmeagain.kf32fpv

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.webkit.WebView
import androidx.core.content.ContextCompat
import java.io.File

class MainActivity : TauriActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    mark("onCreate-enter")
    super.onCreate(savedInstanceState)
    mark("onCreate-super-done")
    // Immersive driving mode: hide the system bars so the black navigation
    // strip doesn't eat landscape screen during a drive; a swipe still
    // reveals them transiently. The CSS keeps safe-area padding, so content
    // stays clear of notches/gesture areas either way.
    try {
      hideSystemBars()
      // OEMs sometimes disable boot receivers; repair our own on launch.
      DualWifiBootReceiver.ensureEnabled(this)
      // Nearby-devices (Wi-Fi) runtime permission for specifier/mDNS flows.
      if (Build.VERSION.SDK_INT >= 33 &&
        checkSelfPermission(Manifest.permission.NEARBY_WIFI_DEVICES) !=
          PackageManager.PERMISSION_GRANTED
      ) {
        requestPermissions(arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES), 4213)
      }
      // Auto-run the dual-Wi-Fi routine on every launch once paired+granted
      // (mirrors adb-auto-enable enabling on every service start). The routine
      // is idempotent and restores Wireless Debugging to its prior state, so
      // launching also recovers a boot run the OS killed early.
      if (AdbSelfClient.pairedKeysExist(this) && AdbSelfClient.hasSecureSettings(this)) {
        ContextCompat.startForegroundService(
          this, Intent(this, DualWifiBootService::class.java),
        )
      }
    } catch (t: Throwable) {
      // Never let startup permission housekeeping take the app down — Throwable,
      // not just Exception, so a linkage failure in the ADB classes on some
      // ROM cannot crash every cold start either.
      android.util.Log.e("KF32FPV", "startup permission setup failed", t)
    }
    mark("onCreate-setup-done")
  }

  override fun onWebViewCreate(webView: WebView) {
    super.onWebViewCreate(webView)
    mark("webview-created")
  }

  /**
   * Request POST_NOTIFICATIONS through WryActivity's ActivityResultLauncher so
   * the pairing flow knows when the user answered (and can open Developer
   * options only after the prompt is dismissed). Never throws.
   */
  fun requestNotificationPermission(onResult: (Boolean) -> Unit) {
    try {
      requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS)) { granted ->
        onResult(granted == true)
      }
    } catch (t: Throwable) {
      android.util.Log.e("KF32FPV", "notification permission request failed", t)
      onResult(false)
    }
  }

  override fun onResume() {
    super.onResume()
    mark("onResume")
    hideSystemBars()
  }

  override fun onWindowFocusChanged(hasFocus: Boolean) {
    super.onWindowFocusChanged(hasFocus)
    if (hasFocus) hideSystemBars()
  }

  /** Append a launch-stage breadcrumb (files/startup.log) so a launch
   *  crash can be pinpointed later via adb run-as / file pull. */
  private fun mark(stage: String) {
    try {
      File(filesDir, "startup.log").appendText(
        "${SystemClock.elapsedRealtime()} $stage\n"
      )
    } catch (t: Throwable) {
      android.util.Log.e("KF32FPV", "startup mark failed: $stage", t)
    }
  }

  private fun hideSystemBars() {
    try {
    if (Build.VERSION.SDK_INT >= 30) {
      window.insetsController?.let { controller ->
        controller.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
        controller.systemBarsBehavior =
          WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
      }
    } else {
      @Suppress("DEPRECATION")
      window.decorView.systemUiVisibility =
        View.SYSTEM_UI_FLAG_FULLSCREEN or
          View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
          View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
          View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
          View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
          View.SYSTEM_UI_FLAG_LAYOUT_STABLE
    }
    } catch (t: Throwable) {
      android.util.Log.e("KF32FPV", "hideSystemBars failed", t)
    }
  }
}
