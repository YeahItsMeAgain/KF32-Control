package io.github.yeahitsmeagain.kf32fpv

import android.Manifest
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PatternMatcher
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.app.NotificationCompat
import android.util.Log
import app.tauri.annotation.Command
import app.tauri.annotation.InvokeArg
import app.tauri.annotation.TauriPlugin
import app.tauri.plugin.Invoke
import app.tauri.plugin.JSObject
import app.tauri.plugin.Plugin
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.Inet4Address
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@InvokeArg
class ConnectCarArgs {
  var ssid: String = ""
  var password: String = ""
  var usePrefix: Boolean = false
  var prefix: String = ""
}

@InvokeArg
class PairAdbArgs {
  var port: Int = 0
  var code: String = ""
}

@InvokeArg
class ShareFileArgs {
  var path: String = ""
  var mime: String = ""
}

@InvokeArg
class ConvertArgs {
  var aviPath: String = ""
  var mp4Path: String = ""
}

@InvokeArg
class ThumbnailArgs {
  var path: String = ""
  var thumbPath: String = ""
}

/**
 * Android network bridge for KF32 FPV.
 *
 * connectCar requests the car hotspot as a local-only Wi-Fi network and,
 * on success, binds THIS PROCESS to that network (`bindProcessToNetwork`)
 * so the Rust UDP/RTSP sockets reach the car while every other app keeps
 * using the system default (home Wi-Fi when dual mode is enabled, cellular
 * otherwise). Disconnect restores the default by binding to null.
 *
 * The ADB commands back the self-ADB dual-Wi-Fi enablement flow
 * (see AdbSelfClient / DualWifiBootService).
 */
@TauriPlugin
class NetPlugin(private val activity: Activity) : Plugin(activity) {
  private val executor = Executors.newSingleThreadExecutor()
  private var carCallback: ConnectivityManager.NetworkCallback? = null
  private var carNetwork: Network? = null

  private fun resolveOnUi(invoke: Invoke, obj: JSObject) {
    try {
      // Guard inside the lambda too: runOnUiThread only protects the posting,
      // and a resolve after the Activity/WebView is gone must not crash main.
      activity.runOnUiThread {
        try {
          invoke.resolve(obj)
        } catch (t: Throwable) {
          Log.e("KF32Net", "resolve failed", t)
        }
      }
    } catch (t: Throwable) {
      Log.e("KF32Net", "resolveOnUi failed", t)
    }
  }

  private fun rejectOnUi(invoke: Invoke, message: String) {
    try {
      activity.runOnUiThread {
        try {
          invoke.reject(message)
        } catch (t: Throwable) {
          Log.e("KF32Net", "reject failed", t)
        }
      }
    } catch (t: Throwable) {
      Log.e("KF32Net", "rejectOnUi failed", t)
    }
  }

  /**
   * Run an ADB command on the plugin executor with a hard safety net: any
   * Throwable escaping the task (including linkage Errors from libadb /
   * Conscrypt on ROMs without them — an uncaught exception in this thread
   * kills the process and the invoke would never settle) becomes an
   * invoke.reject the Rust side surfaces as a "plugin error" detail.
   */
  private fun executeAdb(invoke: Invoke, label: String, task: () -> Unit) {
    try {
      executor.execute {
        try {
          task()
        } catch (t: Throwable) {
          if (t is InterruptedException) Thread.currentThread().interrupt()
          Log.e("KF32Adb", "$label failed", t)
          rejectOnUi(invoke, "$label failed: ${t.javaClass.simpleName}: ${t.message}")
        }
      }
    } catch (t: Throwable) {
      Log.e("KF32Adb", "$label could not be queued", t)
      rejectOnUi(invoke, "$label failed: ${t.javaClass.simpleName}: ${t.message}")
    }
  }

  private fun statusObject(
    connected: Boolean,
    dualWifi: Boolean?,
    preserved: Boolean?,
    detail: String,
    iface: String? = null,
    localAddress: String? = null,
  ): JSObject {
    val o = JSObject()
    o.put("connected", connected)
    o.put("androidPlugin", true)
    if (dualWifi == null) o.put("dualWifi", JSONObject.NULL) else o.put("dualWifi", dualWifi)
    if (preserved == null) o.put("defaultPreserved", JSONObject.NULL) else o.put("defaultPreserved", preserved)
    o.put("moduleId", JSONObject.NULL)
    o.put("platform", "android")
    o.put("detail", detail)
    if (iface != null) o.put("interfaceName", iface)
    if (localAddress != null) o.put("localAddress", localAddress)
    return o
  }

  private fun nearbyWifiGranted(): Boolean =
    Build.VERSION.SDK_INT < 33 ||
      activity.checkSelfPermission(Manifest.permission.NEARBY_WIFI_DEVICES) ==
        PackageManager.PERMISSION_GRANTED

  @Command
  fun connectCar(invoke: Invoke) {
    val args = try {
      invoke.parseArgs(ConnectCarArgs::class.java)
    } catch (e: Exception) {
      invoke.reject("Invalid connect arguments: ${e.message}")
      return
    }
    // Android 13+ needs the Nearby devices runtime permission before a
    // WifiNetworkSpecifier request can show its dialog; ask first instead
    // of firing requestNetwork blindly (which fails silently).
    if (Build.VERSION.SDK_INT >= 33 && !nearbyWifiGranted()) {
      activity.runOnUiThread {
        activity.requestPermissions(
          arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES), 4214,
        )
      }
      resolveOnUi(
        invoke,
        statusObject(
          false, null, null,
          "Grant Nearby devices permission, then tap Connect again",
        ),
      )
      return
    }
    executor.execute {
      val result = doConnect(args.ssid, args.password, args.usePrefix, args.prefix)
      resolveOnUi(invoke, result)
    }
  }

  private fun doConnect(ssid: String, password: String, usePrefix: Boolean, prefix: String): JSObject {
    val cm = activity.applicationContext
      .getSystemService(android.content.Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    disconnectCarInternal(cm)
    val before = cm.activeNetwork
    val latch = CountDownLatch(1)
    val networkRef = AtomicReference<Network?>()
    val errorRef = AtomicReference<String?>()

    val specBuilder = WifiNetworkSpecifier.Builder()
    val effectivePrefix = prefix.ifBlank { "WIFI-UFO-" }
    if (usePrefix) {
      // Auto-discovery: the system dialog lists every AP matching the
      // prefix; the user picks the car. No scan permission needed.
      specBuilder.setSsidPattern(PatternMatcher(effectivePrefix, PatternMatcher.PATTERN_PREFIX))
    } else {
      specBuilder.setSsid(ssid)
    }
    if (password.isNotEmpty()) specBuilder.setWpa2Passphrase(password)
    val targetLabel = if (usePrefix) "APs starting with $effectivePrefix" else ssid
    val request = NetworkRequest.Builder()
      .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
      .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
      .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED)
      .setNetworkSpecifier(specBuilder.build())
      .build()

    val callback = object : ConnectivityManager.NetworkCallback() {
      override fun onAvailable(network: Network) {
        networkRef.set(network)
        latch.countDown()
      }

      override fun onUnavailable() {
        // Separate hints by permission state at failure time.
        val hint = if (!nearbyWifiGranted()) {
          "Nearby devices permission is missing — grant it (Settings → Apps → " +
            "KF32 FPV → Nearby devices), then tap Connect again"
        } else {
          "no dialog appeared or it was dismissed/timed out — is the car on " +
            "and in range (its hotspot starts with WIFI-UFO-)? Then tap Connect again"
        }
        errorRef.set("Network unavailable for $targetLabel: $hint")
        latch.countDown()
      }
    }
    carCallback = callback
    try {
      cm.requestNetwork(request, callback, Handler(Looper.getMainLooper()))
    } catch (e: Exception) {
      return statusObject(false, null, null, "requestNetwork failed: ${e.message}")
    }

    val ok = try {
      latch.await(45, TimeUnit.SECONDS)
    } catch (e: InterruptedException) {
      Thread.currentThread().interrupt()
      false
    }
    val network = networkRef.get()
    if (!ok || network == null) {
      try { cm.unregisterNetworkCallback(callback) } catch (e: Exception) { /* best effort */ }
      carCallback = null
      return statusObject(
        false, null, null,
        errorRef.get() ?: "Timed out waiting for the Wi-Fi dialog. Did you accept the system prompt for $targetLabel?",
      )
    }

    carNetwork = network
    // Pin this process to the car network so unbound Rust sockets reach it.
    cm.bindProcessToNetwork(network)
    // Let the default settle, then judge dual-Wi-Fi empirically: the public
    // concurrency API stays cached-false even when overlay forcing works.
    try { Thread.sleep(700) } catch (e: InterruptedException) { Thread.currentThread().interrupt() }
    val after = cm.activeNetwork
    val preserved = before != null && after == before && after != network
    val lp = cm.getLinkProperties(network)
    val localAddr = lp?.linkAddresses
      ?.firstOrNull { it.address is Inet4Address }
      ?.address?.hostAddress
    val detail = if (preserved) {
      "Connected on ${lp?.interfaceName ?: "secondary Wi-Fi"} while the previous default network stayed up (dual Wi-Fi)."
    } else {
      "Connected on ${lp?.interfaceName ?: "Wi-Fi"}. The previous default network was replaced " +
        "(no dual Wi-Fi on this device right now); other apps will use cellular if available. " +
        "See Diagnostics to enable dual Wi-Fi."
    }
    return statusObject(true, preserved, preserved, detail, lp?.interfaceName, localAddr)
  }

  private fun disconnectCarInternal(cm: ConnectivityManager) {
    carCallback?.let {
      try { cm.unregisterNetworkCallback(it) } catch (e: Exception) { /* best effort */ }
    }
    carCallback = null
    carNetwork = null
    try { cm.bindProcessToNetwork(null) } catch (e: Exception) { /* best effort */ }
  }

  @Command
  fun disconnectCar(invoke: Invoke) {
    executor.execute {
      val cm = activity.applicationContext
        .getSystemService(android.content.Context.CONNECTIVITY_SERVICE) as ConnectivityManager
      disconnectCarInternal(cm)
      resolveOnUi(invoke, statusObject(false, null, null, "Disconnected; default network restored."))
    }
  }

  /** Best-effort scan for known car-AP SSID prefixes; strongest match wins. */
  @Command
  fun scanForCar(invoke: Invoke) {
    executor.execute {
      val wm = activity.applicationContext
        .getSystemService(android.content.Context.WIFI_SERVICE) as android.net.wifi.WifiManager
      var started = false
      try {
        started = wm.startScan()
      } catch (e: Exception) {
        Log.w("KF32Net", "startScan failed: ${e.message}")
      }
      try { Thread.sleep(1800) } catch (e: InterruptedException) { Thread.currentThread().interrupt() }
      val prefixes = listOf("WIFI-UFO-", "WIFI_UFO", "RC-CAR-", "RC_CAR_", "HD-720P-", "HD-FPV-", "HD720-", "FHD-")
      var best: android.net.wifi.ScanResult? = null
      var total = 0
      var detail = "No car Wi-Fi found. Is the car on? (scanStarted=$started)"
      try {
        val results = wm.scanResults
        total = results.size
        for (r in results) {
          val s = r.SSID ?: ""
          if (prefixes.any { s.startsWith(it, ignoreCase = true) }) {
            if (best == null || r.level > best!!.level) best = r
          }
        }
        if (best != null) detail = "Found ${best!!.SSID} (${best!!.level} dBm)"
      } catch (e: Exception) {
        detail = "Scan unavailable (${e.message}). Connect uses the prefix dialog instead."
      }
      val o = JSObject()
      o.put("found", best != null)
      o.put("ssid", best?.SSID ?: "")
      o.put("bssid", best?.BSSID ?: "")
      o.put("level", best?.level ?: 0)
      o.put("frequency", best?.frequency ?: 0)
      o.put("capabilities", best?.capabilities ?: "")
      o.put("totalResults", total)
      o.put("detail", detail)
      resolveOnUi(invoke, o)
    }
  }

  /** Open Developer options (Wireless debugging section when the OEM honours the hint). */
  private fun openDeveloperOptionsInternal(): String? {
    try {
      val intent = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).apply {
        putExtra(":settings:fragment_args_key", "toggle_adb_wireless")
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      }
      activity.startActivity(intent)
      return null
    } catch (t: Throwable) {
      try {
        activity.startActivity(
          Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        return null
      } catch (t2: Throwable) {
        Log.e("KF32Adb", "could not open Developer options", t2)
        return "Could not open Developer options: ${t2.javaClass.simpleName}: ${t2.message}"
      }
    }
  }

  private fun resolveDiscoveryBlocked(invoke: Invoke, detail: String) {
    val o = JSObject()
    o.put("port", -1)
    o.put("notificationPosted", false)
    o.put("notificationsBlocked", true)
    o.put("detail", detail)
    resolveOnUi(invoke, o)
  }

  private fun startPairingDiscovery(invoke: Invoke) {
    val ctx = activity.applicationContext
    PairingNotifications.ensureChannel(ctx)
    val preBlock = PairingNotifications.notificationsBlockReason(ctx)
    if (preBlock != null) {
      resolveDiscoveryBlocked(
        invoke,
        "Pairing notifications are blocked ($preBlock). Tap Allow notifications for KF32 FPV, then tap Find pairing port again - or use split-screen and enter the port and code below.",
      )
      return
    }
    // Open Developer options and start mDNS discovery. The pairing dialog is
    // only advertised while open, so discovery must already be running when
    // the user opens it; opening Settings automatically removes the race
    // with the 90s window.
    executeAdb(invoke, "discoverPairingPort") {
      if (Build.VERSION.SDK_INT < 30) {
        val o = JSObject()
        o.put("port", -1)
        o.put("notificationPosted", false)
        o.put("notificationsBlocked", false)
        o.put(
          "detail",
          "Wireless debugging pairing needs Android 11 (API 30) or newer; this device " +
            "is API ${Build.VERSION.SDK_INT}. Use the manual PC adb one-liner from the " +
            "guidance above instead.",
        )
        resolveOnUi(invoke, o)
        return@executeAdb
      }
      // Post the guidance notification before leaving the app: the pairing
      // service only exists while "Pair device with pairing code" is open.
      // Its RemoteInput action already accepts both port and code, so the
      // user can pair immediately without waiting for discovery; discovery
      // still replaces the text with the found port when mDNS answers.
      PairingNotifications.beginDiscovery(ctx)
      PairingNotifications.postWaitingPrompt(ctx)
      // Bring up Developer options while discovery is starting so the user
      // lands straight on the Settings flow instead of watching "Finding..."
      // in the app and racing the 90s window.
      try {
        activity.runOnUiThread {
          val err = openDeveloperOptionsInternal()
          if (err != null) Log.w("KF32Net", err)
        }
      } catch (t: Throwable) {
        Log.w("KF32Net", "auto-opening Developer options failed: ${t.javaClass.simpleName}: ${t.message}")
      }
      // 90s: enough to open Wireless debugging and the pairing dialog.
      // mDNS only: a loopback-port sweep picked unrelated fresh listeners and
      // handed out the wrong port, so pairing then hit ECONNREFUSED. Stop
      // early if the user already submitted port+code from the notification
      // so discovery cannot overwrite that attempt/outcome.
      val port = AdbMdnsDiscover.discoverPairingPort(ctx, 90_000) {
        PairingNotifications.pairingSubmitted()
      }
      if (PairingNotifications.pairingSubmitted()) {
        val o = JSObject()
        o.put("port", -1)
        o.put("notificationPosted", true)
        o.put("notificationsBlocked", false)
        o.put(
          "detail",
          "Pairing was submitted from the notification, so auto-discovery stopped. Check the \"KF32 FPV pairing\" notification for the result.",
        )
        resolveOnUi(invoke, o)
        return@executeAdb
      }
      var notificationPosted = false
      var blockReason: String? = null
      if (port > 0) {
        // Hand the port to PairCodeReceiver before posting (static + prefs,
        // so it survives even if this process is recreated by the broadcast).
        PairingNotifications.storePort(ctx, port)
        PairingNotifications.ensureChannel(ctx)
        blockReason = PairingNotifications.notificationsBlockReason(ctx)
        if (blockReason == null) {
          notificationPosted = PairingNotifications.postPairingPrompt(ctx, port)
          if (!notificationPosted) blockReason = "the pairing notification could not be posted"
        }
      } else {
        // Replace the waiting notification so it doesn't stay stuck forever.
        PairingNotifications.postOutcome(
          ctx,
          "No pairing service found in 90s. Open KF32 FPV Diagnostics, tap Find pairing port again, then tap \"Pair device with pairing code\" in Wireless debugging.",
        )
      }
      val o = JSObject()
      o.put("port", port)
      o.put("notificationPosted", notificationPosted)
      o.put("notificationsBlocked", blockReason != null)
      o.put(
        "detail",
        when {
          port <= 0 -> "No pairing service found in 90s. Tap Find pairing port again (it opens Developer options), then open Wireless debugging -> Pair device with pairing code and keep that dialog open."
          notificationPosted -> "Pairing port $port found and the KF32 FPV pairing notification is posted. In Settings open Wireless debugging -> Pair device with pairing code, pull down the notification shade and tap Enter port & code to type the port and 6-digit code without leaving Settings."
          blockReason != null -> "Pairing port $port found, but $blockReason. Allow notifications for KF32 FPV (tap Allow notifications), then tap Find pairing port again - or use split-screen and enter the port and code below."
          else -> "Pairing port $port found, but the pairing notification could not be posted. Enter the port and code below while the Settings pairing dialog stays open (split-screen if needed)."
        },
      )
      resolveOnUi(invoke, o)
    }
  }

  @Command
  fun discoverPairingPort(invoke: Invoke) {
    // The pairing notification (RemoteInput) is what lets the user type the
    // code from the Settings pairing dialog without leaving that dialog, so
    // on Android 13+ ask for POST_NOTIFICATIONS first, wait for the answer,
    // then start discovery and open Developer options.
    val needsPermission = Build.VERSION.SDK_INT >= 33 &&
      activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
        PackageManager.PERMISSION_GRANTED
    if (!needsPermission) {
      startPairingDiscovery(invoke)
      return
    }
    try {
      activity.runOnUiThread {
        val main = activity as? MainActivity
        if (main != null) {
          main.requestNotificationPermission { granted ->
            if (granted) {
              startPairingDiscovery(invoke)
            } else {
              resolveDiscoveryBlocked(
                invoke,
                "Notification permission was denied. Tap Allow notifications for KF32 FPV, then tap Find pairing port again - or use split-screen and enter the port and code below.",
              )
            }
          }
        } else {
          try {
            activity.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 4216)
          } catch (t: Throwable) {
            Log.w("KF32Net", "POST_NOTIFICATIONS request failed: ${t.javaClass.simpleName}: ${t.message}")
          }
          startPairingDiscovery(invoke)
        }
      }
    } catch (t: Throwable) {
      Log.w("KF32Net", "POST_NOTIFICATIONS request failed: ${t.javaClass.simpleName}: ${t.message}")
      startPairingDiscovery(invoke)
    }
  }

  @Command
  fun pairAdb(invoke: Invoke) {
    val args = try {
      invoke.parseArgs(PairAdbArgs::class.java)
    } catch (t: Throwable) {
      rejectOnUi(invoke, "Invalid pair arguments: ${t.javaClass.simpleName}: ${t.message}")
      return
    }
    // Validate before touching the network stack: a bogus port/code can only
    // produce a confusing failure deep inside libadb.
    val codeDigits = args.code.filter { it.isDigit() }
    if (args.port !in 1..65535 || codeDigits.length != 6) {
      val o = JSObject()
      o.put("paired", false)
      o.put("granted", false)
      o.put(
        "detail",
        if (args.port !in 1..65535) {
          "Invalid pairing port ${args.port}. Tap Find pairing port again."
        } else {
          "Pairing code must be exactly 6 digits."
        },
      )
      resolveOnUi(invoke, o)
      return
    }
    executeAdb(invoke, "pairAdb") {
      val outcome = AdbSelfClient.pairAndSelfGrant(
        activity.applicationContext, "127.0.0.1", args.port, codeDigits,
      )
      val o = JSObject()
      o.put("paired", outcome.paired)
      o.put("granted", outcome.granted)
      o.put(
        "detail",
        if (outcome.paired) {
          outcome.detail
        } else {
          "${outcome.detail} Tap Find pairing port again for a fresh port and code " +
            "(pairing ports expire)."
        },
      )
      resolveOnUi(invoke, o)
    }
  }

  @Command
  fun enableDualWifiNow(invoke: Invoke) {
    executeAdb(invoke, "enableDualWifiNow") {
      val result = AdbSelfClient.runEnableDualWifi(activity.applicationContext) { msg ->
        Log.i("KF32Adb", msg)
      }
      val o = JSObject()
      o.put("overlayApplied", result.overlayApplied)
      o.put("paired", result.paired)
      o.put("secureSettingsGranted", result.secureSettingsGranted)
      o.put("detail", result.detail)
      resolveOnUi(invoke, o)
    }
  }

  @Command
  fun adbStatus(invoke: Invoke) {
    // Runs before anything is guarded by the executor, so wrap it all: this
    // is the first ADB entry point on Diagnostics open, and loading
    // AdbSelfClient itself must not be able to take the process down.
    val o = JSObject()
    try {
      val ctx = activity.applicationContext
      o.put("pairedKeys", AdbSelfClient.pairedKeysExist(ctx))
      o.put("secureSettingsGranted", AdbSelfClient.hasSecureSettings(ctx))
      o.put("wirelessDebuggingOn", AdbSelfClient.wirelessDebuggingOn(ctx))
      o.put("detail", "ready")
    } catch (t: Throwable) {
      Log.e("KF32Adb", "adbStatus failed", t)
      try {
        o.put("pairedKeys", false)
        o.put("secureSettingsGranted", false)
        o.put("wirelessDebuggingOn", false)
      } catch (t2: Throwable) { /* best effort */ }
      o.put("detail", "plugin error: ${t.javaClass.simpleName}: ${t.message}")
    }
    try {
      invoke.resolve(o)
    } catch (t: Throwable) {
      Log.e("KF32Net", "adbStatus resolve failed", t)
    }
  }

  @Command
  fun convertAviToMp4(invoke: Invoke) {
    val args = try {
      invoke.parseArgs(ConvertArgs::class.java)
    } catch (e: Exception) {
      invoke.reject("Invalid convert arguments: ${e.message}")
      return
    }
    executor.execute {
      try {
        val bytes = Transcoder.convertAviToMp4(File(args.aviPath), File(args.mp4Path))
        val o = JSObject()
        o.put("ok", true)
        o.put("bytes", bytes)
        resolveOnUi(invoke, o)
      } catch (e: Exception) {
        Log.e("KF32Net", "MP4 conversion failed", e)
        activity.runOnUiThread { invoke.reject("MP4 conversion failed: ${e.message}") }
      }
    }
  }

  @Command
  fun getVideoThumbnail(invoke: Invoke) {
    val args = try {
      invoke.parseArgs(ThumbnailArgs::class.java)
    } catch (e: Exception) {
      invoke.reject("Invalid thumbnail arguments: ${e.message}")
      return
    }
    executor.execute {
      try {
        val retriever = MediaMetadataRetriever()
        var bitmap: Bitmap? = null
        try {
          retriever.setDataSource(args.path)
          bitmap =
            retriever.getFrameAtTime(1_000_000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
              ?: retriever.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
        } finally {
          retriever.release()
        }
        val frame = bitmap ?: throw RuntimeException("no frame decoded")
        FileOutputStream(File(args.thumbPath)).use { out ->
          frame.compress(Bitmap.CompressFormat.JPEG, 85, out)
        }
        frame.recycle()
        val o = JSObject()
        o.put("ok", true)
        o.put("bytes", File(args.thumbPath).length())
        resolveOnUi(invoke, o)
      } catch (e: Exception) {
        Log.e("KF32Net", "video thumbnail failed", e)
        activity.runOnUiThread { invoke.reject("Video thumbnail failed: ${e.message}") }
      }
    }
  }

  @Command
  fun shareFile(invoke: Invoke) {
    val args = try {
      invoke.parseArgs(ShareFileArgs::class.java)
    } catch (e: Exception) {
      invoke.reject("Invalid share arguments: ${e.message}")
      return
    }
    val file = File(args.path)
    if (!file.exists()) {
      invoke.reject("File not found: ${args.path}")
      return
    }
    try {
      val uri = FileProvider.getUriForFile(
        activity,
        activity.packageName + ".fileprovider",
        file,
      )
      val intent = Intent(Intent.ACTION_SEND).apply {
        type = args.mime.ifEmpty { "application/octet-stream" }
        putExtra(Intent.EXTRA_STREAM, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
      }
      activity.startActivity(Intent.createChooser(intent, "Share"))
      val o = JSObject()
      o.put("ok", true)
      invoke.resolve(o)
    } catch (e: Throwable) {
      invoke.reject("Share failed: ${e.javaClass.simpleName}: ${e.message}")
    }
  }

  @Command
  fun openNotificationSettings(invoke: Invoke) {
    try {
      val intent = if (Build.VERSION.SDK_INT >= 26) {
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
          putExtra(Settings.EXTRA_APP_PACKAGE, activity.packageName)
        }
      } else {
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
          data = android.net.Uri.parse("package:${activity.packageName}")
        }
      }
      intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      activity.startActivity(intent)
    } catch (t: Throwable) {
      try {
        activity.startActivity(
          Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = android.net.Uri.parse("package:${activity.packageName}")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
          }
        )
      } catch (t2: Throwable) {
        Log.e("KF32Net", "could not open notification settings", t2)
        rejectOnUi(
          invoke,
          "Could not open notification settings: ${t2.javaClass.simpleName}: ${t2.message}",
        )
        return
      }
    }
    val o = JSObject()
    o.put("opened", true)
    try {
      invoke.resolve(o)
    } catch (t: Throwable) {
      Log.e("KF32Net", "openNotificationSettings resolve failed", t)
    }
  }

  @Command
  fun openWirelessDebuggingSettings(invoke: Invoke) {
    val err = openDeveloperOptionsInternal()
    if (err != null) {
      rejectOnUi(invoke, err)
      return
    }
    val o = JSObject()
    o.put("opened", true)
    try {
      invoke.resolve(o)
    } catch (t: Throwable) {
      Log.e("KF32Net", "openWirelessDebuggingSettings resolve failed", t)
    }
  }
}

/**
 * The Shizuku-style pairing notification: a high-importance notification
 * with a RemoteInput action, so the pairing port and 6-digit code shown by
 * the Settings pairing dialog can be typed into the notification shade while
 * that dialog stays in the foreground (switching to KF32 FPV would dismiss
 * it and kill the code). PairCodeReceiver picks them up and pairs in the
 * background. The initial guidance prompt posted before auto-discovery has
 * the same action, so pairing can proceed immediately without waiting for
 * mDNS to find the port.
 */
object PairingNotifications {
  private const val TAG = "KF32Net"
  // v2: IMPORTANCE_HIGH so the prompt actually appears (heads-up/at least in
  // the normal notification list, not collapsed under "Silent"). Android
  // channel importance is immutable once created, so the old low channel id
  // must not be reused.
  const val CHANNEL_ID = "kf32-pairing-v2"
  private const val LEGACY_CHANNEL_ID = "kf32-pairing"
  const val NOTIFICATION_ID = 4215
  const val ACTION_PAIR_CODE = "io.github.yeahitsmeagain.kf32fpv.PAIR_CODE"
  const val KEY_INPUT = "pair_input"
  // Legacy two-field keys from earlier builds; still accepted by the receiver.
  const val KEY_PORT = "pair_port"
  const val KEY_CODE = "pair_code"
  private const val PREFS_NAME = "kf32-pairing-prefs"
  private const val KEY_PORT_PREF = "pairing_port"

  @Volatile private var pendingPort: Int = -1
  @Volatile private var pairingAttempted: Boolean = false

  fun notificationsGranted(context: Context): Boolean =
    try {
      (Build.VERSION.SDK_INT < 33 ||
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
          PackageManager.PERMISSION_GRANTED) &&
        (context.getSystemService(NotificationManager::class.java)?.areNotificationsEnabled() ?: false)
    } catch (t: Throwable) {
      Log.w(TAG, "notificationsGranted failed: ${t.javaClass.simpleName}: ${t.message}")
      false
    }

  /** Human-readable reason when pairing notifications cannot be displayed. */
  fun notificationsBlockReason(context: Context): String? {
    try {
      if (Build.VERSION.SDK_INT >= 33 &&
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
          PackageManager.PERMISSION_GRANTED
      ) {
        return "the notification permission is not granted"
      }
      val nm = context.getSystemService(NotificationManager::class.java)
        ?: return "the system notification service is unavailable"
      if (!nm.areNotificationsEnabled()) {
        return "notifications are turned off for KF32 FPV in system settings"
      }
      if (Build.VERSION.SDK_INT >= 26) {
        val channel = nm.getNotificationChannel(CHANNEL_ID)
        if (channel != null && channel.importance == NotificationManager.IMPORTANCE_NONE) {
          return "the KF32 FPV pairing notification channel is blocked"
        }
      }
    } catch (t: Throwable) {
      Log.w(TAG, "notificationsBlockReason failed: ${t.javaClass.simpleName}: ${t.message}")
      return "the notification state could not be checked"
    }
    return null
  }

  /** Called when a new discovery run starts: forget stale port/attempt state. */
  fun beginDiscovery(context: Context) {
    pairingAttempted = false
    pendingPort = -1
    try {
      context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        .edit().remove(KEY_PORT_PREF).commit()
    } catch (t: Throwable) {
      Log.w(TAG, "clearing pairing port failed: ${t.javaClass.simpleName}: ${t.message}")
    }
  }

  /** True once the user submitted a valid port+code from the notification. */
  fun pairingSubmitted(): Boolean = pairingAttempted

  /** Lets discovery stop instead of overwriting the notification outcome. */
  fun markPairingSubmitted() {
    pairingAttempted = true
  }

  /** Port handoff for PairCodeReceiver: static field first, prefs as the durable copy. */
  fun storePort(context: Context, port: Int) {
    pendingPort = port
    try {
      context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        .edit().putInt(KEY_PORT_PREF, port).commit()
    } catch (t: Throwable) {
      Log.w(TAG, "storing pairing port failed: ${t.javaClass.simpleName}: ${t.message}")
    }
  }

  fun storedPort(context: Context): Int {
    if (pendingPort > 0) return pendingPort
    val port = try {
      context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        .getInt(KEY_PORT_PREF, -1)
    } catch (t: Throwable) {
      Log.w(TAG, "reading pairing port failed: ${t.javaClass.simpleName}: ${t.message}")
      -1
    }
    if (port > 0) pendingPort = port
    return port
  }

  fun ensureChannel(context: Context) {
    if (Build.VERSION.SDK_INT < 26) return
    try {
      val nm = context.getSystemService(NotificationManager::class.java) ?: return
      nm.createNotificationChannel(
        NotificationChannel(CHANNEL_ID, "Pairing", NotificationManager.IMPORTANCE_HIGH).apply {
          description = "Enter the wireless-debugging pairing code without leaving Settings"
          lockscreenVisibility = Notification.VISIBILITY_PUBLIC
          enableVibration(true)
          setShowBadge(true)
        },
      )
      try {
        nm.deleteNotificationChannel(LEGACY_CHANNEL_ID)
      } catch (t: Throwable) {
        Log.w(TAG, "deleting legacy pairing channel failed: ${t.javaClass.simpleName}: ${t.message}")
      }
    } catch (t: Throwable) {
      Log.w(TAG, "pairing channel creation failed: ${t.javaClass.simpleName}: ${t.message}")
    }
  }

  /**
   * One "Enter port & code" action with a single free-form RemoteInput.
   * Some OEM shades (HyperOS/MIUI) render only one inline field per action,
   * so the port and code share one field ("38287 646596") instead of two.
   */
  private fun buildPairAction(context: Context, inputLabel: String): NotificationCompat.Action {
    val input = androidx.core.app.RemoteInput.Builder(KEY_INPUT)
      .setLabel(inputLabel)
      .setAllowFreeFormInput(true)
      .build()
    val intent = Intent(context, PairCodeReceiver::class.java).setAction(ACTION_PAIR_CODE)
    // RemoteInput fill-in needs a mutable PendingIntent on Android 12+.
    // The receiver stays explicit + exported=false; only this app can send it.
    val flags = if (Build.VERSION.SDK_INT >= 31) {
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
    } else {
      PendingIntent.FLAG_UPDATE_CURRENT
    }
    val pending = PendingIntent.getBroadcast(context.applicationContext, 0, intent, flags)
    return NotificationCompat.Action.Builder(
      android.R.drawable.ic_menu_edit, "Enter port & code", pending,
    )
      .addRemoteInput(input)
      .build()
  }

  private fun contentPendingIntent(context: Context): PendingIntent {
    val contentIntent = Intent(context, MainActivity::class.java).apply {
      addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
    }
    val contentFlags = if (Build.VERSION.SDK_INT >= 31) {
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    } else {
      PendingIntent.FLAG_UPDATE_CURRENT
    }
    return PendingIntent.getActivity(
      context.applicationContext, 1, contentIntent, contentFlags,
    )
  }

  /**
   * Immediate notification shown when discovery starts, before the pairing
   * port exists. It already carries the port+code RemoteInput action so the
   * user can pair right away with the values in the Settings pairing dialog,
   * and it is replaced in place once discovery finds the port. Returns false
   * when posting failed.
   */
  fun postWaitingPrompt(context: Context): Boolean {
    return try {
      ensureChannel(context)
      val blockReason = notificationsBlockReason(context)
      if (blockReason != null) {
        Log.w(TAG, "not posting waiting pairing prompt: $blockReason")
        return false
      }
      val action = buildPairAction(context, "Port + 6-digit code (e.g. 38287 646596)")
      val notif = NotificationCompat.Builder(context, CHANNEL_ID)
        .setContentTitle("KF32 FPV pairing")
        .setContentText("Tap Enter port & code and enter the port and 6-digit code, e.g. 38287 646596")
        .setStyle(
          NotificationCompat.BigTextStyle().bigText(
            "In Wireless debugging tap \"Pair device with pairing code\" and keep that dialog open. " +
              "Tap Enter port & code below and type the port number from \"IP address & Port\" followed " +
              "by the 6-digit \"Wi-Fi pairing code\" (e.g. 38287 646596). If auto-discovery already " +
              "found the port, enter just the 6-digit code.",
          )
        )
        .setSmallIcon(android.R.drawable.ic_menu_edit)
        .setPriority(NotificationCompat.PRIORITY_HIGH)
        .setCategory(NotificationCompat.CATEGORY_REMINDER)
        .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
        .setOngoing(true)
        .setAutoCancel(false)
        .setContentIntent(contentPendingIntent(context))
        .addAction(action)
        .build()
      val nm = context.getSystemService(NotificationManager::class.java) ?: return false
      nm.notify(NOTIFICATION_ID, notif)
      true
    } catch (t: Throwable) {
      Log.e(TAG, "posting waiting pairing notification failed", t)
      false
    }
  }

  /** Posts the prompt (storing the port first). Returns false when posting failed. */
  fun postPairingPrompt(context: Context, port: Int): Boolean {
    storePort(context, port)
    return try {
      ensureChannel(context)
      val blockReason = notificationsBlockReason(context)
      if (blockReason != null) {
        Log.w(TAG, "not posting pairing prompt: $blockReason")
        return false
      }
      val action = buildPairAction(context, "6-digit code or port + code (e.g. $port 646596)")
      // NotificationCompat: the framework Builder(String channelId) constructor
      // does not exist below API 26 and would throw NoSuchMethodError there.
      val notif = NotificationCompat.Builder(context, CHANNEL_ID)
        .setContentTitle("KF32 FPV pairing")
        .setContentText("Pairing port $port found - tap Enter port & code and type the 6-digit code")
        .setStyle(
          NotificationCompat.BigTextStyle().bigText(
            "Pairing port $port found. Tap Enter port & code below and type the 6-digit code shown " +
              "in the Wireless Debugging pairing dialog, or type the port from \"IP address & Port\" " +
              "followed by the 6-digit code (e.g. $port 646596). You stay in Settings.",
          )
        )
        .setSmallIcon(android.R.drawable.ic_menu_edit)
        .setPriority(NotificationCompat.PRIORITY_HIGH)
        .setCategory(NotificationCompat.CATEGORY_REMINDER)
        .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
        .setOngoing(true)
        .setAutoCancel(false)
        .setContentIntent(contentPendingIntent(context))
        .addAction(action)
        .build()
      val nm = context.getSystemService(NotificationManager::class.java) ?: return false
      nm.notify(NOTIFICATION_ID, notif)
      true
    } catch (t: Throwable) {
      Log.e(TAG, "posting pairing notification failed", t)
      false
    }
  }

  /** Replaces the prompt (same notification id) with the pairing outcome. */
  fun postOutcome(context: Context, text: String) {
    try {
      ensureChannel(context)
      val notif = NotificationCompat.Builder(context, CHANNEL_ID)
        .setContentTitle("KF32 FPV pairing")
        .setContentText(text)
        .setStyle(NotificationCompat.BigTextStyle().bigText(text))
        .setSmallIcon(android.R.drawable.ic_menu_edit)
        .setPriority(NotificationCompat.PRIORITY_HIGH)
        .setCategory(NotificationCompat.CATEGORY_REMINDER)
        .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
        .setAutoCancel(true)
        .build()
      context.getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, notif)
    } catch (t: Throwable) {
      Log.w(TAG, "posting pairing outcome failed: ${t.javaClass.simpleName}: ${t.message}")
    }
  }
}

/**
 * Receives the port and code typed into the pairing notification's
 * RemoteInput action (explicit intent from our own PendingIntent only;
 * exported=false) and pairs via AdbSelfClient on a background thread, then
 * reports back into the same notification. The single input accepts
 * "38287 646596", a pasted "192.168.31.80:38287 646596", or just the
 * 6-digit code when the port was auto-discovered.
 */
class PairCodeReceiver : BroadcastReceiver() {
  private val ipPortPrefix = Regex("""\b\d{1,3}(?:\.\d{1,3}){3}\s*:\s*""")

  override fun onReceive(context: Context, intent: Intent) {
    if (intent.action != null && intent.action != PairingNotifications.ACTION_PAIR_CODE) return
    val ctx = context.applicationContext
    val results = try {
      androidx.core.app.RemoteInput.getResultsFromIntent(intent)
    } catch (t: Throwable) {
      Log.w("KF32Net", "extracting pairing input failed: ${t.javaClass.simpleName}: ${t.message}")
      null
    }
    val combined = results?.getCharSequence(PairingNotifications.KEY_INPUT)?.toString()
    val raw = if (!combined.isNullOrBlank()) {
      combined
    } else {
      // Compatibility with notifications posted by the earlier two-field build.
      val legacyPort = results?.getCharSequence(PairingNotifications.KEY_PORT)?.toString().orEmpty()
      val legacyCode = results?.getCharSequence(PairingNotifications.KEY_CODE)?.toString().orEmpty()
      listOf(legacyPort, legacyCode).filter { it.isNotBlank() }.joinToString(" ")
    }
    // Drop any pasted IPv4: prefix so only the port and code digits remain;
    // tolerate spaces/dashes from on-screen entry (adbd wants bare digits).
    val digits = raw.replace(ipPortPrefix, " ").filter { it.isDigit() }
    val code: String
    val enteredPort: Int?
    when {
      digits.length == 6 -> {
        code = digits
        enteredPort = null
      }
      digits.length in 7..11 -> {
        code = digits.takeLast(6)
        enteredPort = digits.dropLast(6).toIntOrNull()?.takeIf { it in 1..65535 }
        if (enteredPort == null) {
          PairingNotifications.postOutcome(
            ctx,
            "Invalid pairing port. Enter the port from \"IP address & Port\" followed by the 6-digit code, e.g. 38287 646596. To use the auto-discovered port, enter just the 6-digit code.",
          )
          return
        }
      }
      else -> {
        PairingNotifications.postOutcome(
          ctx,
          "Enter the pairing port from \"IP address & Port\" followed by the 6-digit pairing code, e.g. 38287 646596. To use the auto-discovered port, enter just the 6-digit code.",
        )
        return
      }
    }
    val port = enteredPort ?: run {
      val stored = PairingNotifications.storedPort(ctx)
      if (stored !in 1..65535) {
        PairingNotifications.postOutcome(
          ctx,
          "Pairing port is missing. Enter the port from \"IP address & Port\" followed by the 6-digit code, e.g. 38287 646596.",
        )
        return
      }
      stored
    }
    // Valid port+code submitted: stop discovery and prevent it from
    // overwriting the pairing status/outcome notification.
    PairingNotifications.markPairingSubmitted()
    // Replace the input action right away so the code can't be submitted twice.
    PairingNotifications.postOutcome(ctx, "Pairing with the entered code on port $port...")
    val pending = try {
      goAsync()
    } catch (t: Throwable) {
      Log.e("KF32Net", "goAsync failed", t)
      PairingNotifications.postOutcome(
        ctx,
        "Pairing failed (${t.javaClass.simpleName}: ${t.message}). Use the in-app code field in KF32 FPV Diagnostics instead.",
      )
      return
    }
    try {
      Thread {
        try {
          val outcome = AdbSelfClient.pairAndSelfGrant(ctx, "127.0.0.1", port, code)
          Log.i(
            "KF32Net",
            "notification pairing paired=${outcome.paired} granted=${outcome.granted} port=$port",
          )
          PairingNotifications.postOutcome(
            ctx,
            if (outcome.paired) {
              outcome.detail
            } else {
              "${outcome.detail} Tap Find pairing port in KF32 FPV again for a fresh port and code."
            },
          )
        } catch (t: Throwable) {
          Log.e("KF32Net", "notification pairing crashed", t)
          PairingNotifications.postOutcome(
            ctx,
            "Pairing failed (${t.javaClass.simpleName}: ${t.message}). Tap Find pairing port in KF32 FPV again and retry.",
          )
        } finally {
          pending.finish()
        }
      }.start()
    } catch (t: Throwable) {
      Log.e("KF32Net", "notification pairing thread start failed", t)
      pending.finish()
      PairingNotifications.postOutcome(
        ctx,
        "Pairing failed (${t.javaClass.simpleName}: ${t.message}). Use the in-app code field in KF32 FPV Diagnostics instead.",
      )
    }
  }
}
