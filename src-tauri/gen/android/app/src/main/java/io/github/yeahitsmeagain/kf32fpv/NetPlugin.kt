package io.github.yeahitsmeagain.kf32fpv

import android.Manifest
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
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
      activity.runOnUiThread { invoke.resolve(obj) }
    } catch (e: Exception) {
      Log.e("KF32Net", "resolve failed", e)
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

  @Command
  fun discoverPairingPort(invoke: Invoke) {
    // The pairing notification (RemoteInput) is what lets the user type the
    // code from the Settings pairing dialog without leaving that dialog, so
    // on Android 13+ ask for POST_NOTIFICATIONS up front. Discovery runs
    // meanwhile and the grant is re-checked before posting, so a grant given
    // during the wait still counts; a denial still returns the port (the
    // in-app code field remains the fallback path).
    if (Build.VERSION.SDK_INT >= 33 &&
      activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
        PackageManager.PERMISSION_GRANTED
    ) {
      try {
        activity.runOnUiThread {
          activity.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 4216)
        }
      } catch (e: Exception) {
        Log.w("KF32Net", "POST_NOTIFICATIONS request failed: ${e.message}")
      }
    }
    executor.execute {
      val port = AdbMdnsDiscover.discoverPort(
        activity.applicationContext, AdbMdnsDiscover.TYPE_PAIRING, 20_000,
      )
      var notificationPosted = false
      var blockedByPermission = false
      if (port > 0) {
        // Hand the port to PairCodeReceiver before posting (static + prefs,
        // so it survives even if this process is recreated by the broadcast).
        PairingNotifications.storePort(activity.applicationContext, port)
        blockedByPermission = !PairingNotifications.notificationsGranted(activity.applicationContext)
        if (!blockedByPermission) {
          notificationPosted = PairingNotifications.postPairingPrompt(activity.applicationContext, port)
        }
      }
      val o = JSObject()
      o.put("port", port)
      o.put("notificationPosted", notificationPosted)
      o.put(
        "detail",
        when {
          port <= 0 -> "No pairing service found in 20s. Enable Wireless Debugging and keep the pairing dialog open, then retry."
          notificationPosted -> "Pairing port $port found. Open \"Pair device with pairing code\" in Settings, then pull down the notification shade and type its 6-digit code into the \"KF32 FPV pairing\" notification - you never leave the Settings dialog. The in-app code field below still works as a fallback."
          blockedByPermission -> "Pairing port $port found, but the notification permission is needed to enter the code from the notification without leaving Settings. Grant Notifications for KF32 FPV, then tap Find pairing port again - or keep the Settings dialog open and enter its code below."
          else -> "Pairing port $port found, but the pairing notification could not be posted. Enter the code below while the Settings pairing dialog stays open (split-screen if needed)."
        },
      )
      resolveOnUi(invoke, o)
    }
  }

  @Command
  fun pairAdb(invoke: Invoke) {
    val args = try {
      invoke.parseArgs(PairAdbArgs::class.java)
    } catch (e: Exception) {
      invoke.reject("Invalid pair arguments: ${e.message}")
      return
    }
    executor.execute {
      val (paired, granted) = AdbSelfClient.pairAndSelfGrant(
        activity.applicationContext, "127.0.0.1", args.port, args.code,
      )
      val o = JSObject()
      o.put("paired", paired)
      o.put("granted", granted)
      o.put(
        "detail",
        when {
          !paired -> "Pairing failed. Check the code, keep the Settings dialog open, connected to a trusted Wi-Fi, then retry."
          granted -> "Paired and WRITE_SECURE_SETTINGS self-granted. Dual Wi-Fi can now be enabled after reboot automatically."
          else -> "Paired, but the secure-settings self-grant was refused. On HyperOS enable " +
            "\"USB debugging (Security settings)\" in Developer options, then pair again / use Enable now."
        },
      )
      resolveOnUi(invoke, o)
    }
  }

  @Command
  fun enableDualWifiNow(invoke: Invoke) {
    executor.execute {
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
    val ctx = activity.applicationContext
    val o = JSObject()
    o.put("pairedKeys", AdbSelfClient.pairedKeysExist(ctx))
    o.put("secureSettingsGranted", AdbSelfClient.hasSecureSettings(ctx))
    o.put("wirelessDebuggingOn", AdbSelfClient.wirelessDebuggingOn(ctx))
    o.put("detail", "ready")
    invoke.resolve(o)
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
      activity.startActivity(Intent.createChooser(intent, "Share recording"))
      val o = JSObject()
      o.put("ok", true)
      invoke.resolve(o)
    } catch (e: Exception) {
      invoke.reject("Share failed: ${e.message}")
    }
  }

  @Command
  fun openWirelessDebuggingSettings(invoke: Invoke) {
    try {
      val intent = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).apply {
        putExtra(":settings:fragment_args_key", "toggle_adb_wireless")
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      }
      activity.startActivity(intent)
    } catch (e: Exception) {
      try {
        activity.startActivity(
          Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
      } catch (e2: Exception) {
        invoke.reject("Could not open Developer options: ${e2.message}")
        return
      }
    }
    val o = JSObject()
    o.put("opened", true)
    invoke.resolve(o)
  }
}

/**
 * The Shizuku-style pairing notification: a low-importance notification with a
 * RemoteInput action, so the 6-digit code shown by the Settings pairing dialog
 * can be typed into the notification shade while that dialog stays in the
 * foreground (switching to KF32 FPV would dismiss it and kill the code).
 * PairCodeReceiver picks the code up and pairs in the background.
 */
object PairingNotifications {
  private const val TAG = "KF32Net"
  const val CHANNEL_ID = "kf32-pairing"
  const val NOTIFICATION_ID = 4215
  const val ACTION_PAIR_CODE = "io.github.yeahitsmeagain.kf32fpv.PAIR_CODE"
  const val KEY_CODE = "pair_code"
  private const val PREFS_NAME = "kf32-pairing-prefs"
  private const val KEY_PORT = "pairing_port"

  @Volatile private var pendingPort: Int = -1

  fun notificationsGranted(context: Context): Boolean =
    Build.VERSION.SDK_INT < 33 ||
      context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
        PackageManager.PERMISSION_GRANTED

  /** Port handoff for PairCodeReceiver: static field first, prefs as the durable copy. */
  fun storePort(context: Context, port: Int) {
    pendingPort = port
    try {
      context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        .edit().putInt(KEY_PORT, port).commit()
    } catch (e: Exception) {
      Log.w(TAG, "storing pairing port failed: ${e.message}")
    }
  }

  fun storedPort(context: Context): Int {
    if (pendingPort > 0) return pendingPort
    val port = try {
      context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getInt(KEY_PORT, -1)
    } catch (e: Exception) {
      Log.w(TAG, "reading pairing port failed: ${e.message}")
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
        NotificationChannel(CHANNEL_ID, "Pairing", NotificationManager.IMPORTANCE_LOW).apply {
          description = "Enter the wireless-debugging pairing code without leaving Settings"
        },
      )
    } catch (e: Exception) {
      Log.w(TAG, "pairing channel creation failed: ${e.message}")
    }
  }

  /** Posts the prompt (storing the port first). Returns false when posting failed. */
  fun postPairingPrompt(context: Context, port: Int): Boolean {
    storePort(context, port)
    return try {
      ensureChannel(context)
      val remoteInput = RemoteInput.Builder(KEY_CODE)
        .setLabel("Enter pairing code")
        .build()
      val intent = Intent(context, PairCodeReceiver::class.java).setAction(ACTION_PAIR_CODE)
      // RemoteInput fill-in needs a mutable PendingIntent on Android 12+.
      val flags = if (Build.VERSION.SDK_INT >= 31) {
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
      } else {
        PendingIntent.FLAG_UPDATE_CURRENT
      }
      val pending = PendingIntent.getBroadcast(context.applicationContext, 0, intent, flags)
      val action = Notification.Action.Builder(
        android.graphics.drawable.Icon.createWithResource(
          context.applicationContext, android.R.drawable.ic_menu_edit,
        ),
        "Enter pairing code", pending,
      ).addRemoteInput(remoteInput).build()
      val notif = Notification.Builder(context, CHANNEL_ID)
        .setContentTitle("KF32 FPV pairing")
        .setContentText("Pairing port $port found - enter the code shown in the Wireless Debugging pairing dialog")
        .setSmallIcon(android.R.drawable.ic_menu_edit)
        .setVisibility(Notification.VISIBILITY_PRIVATE)
        .addAction(action)
        .build()
      val nm = context.getSystemService(NotificationManager::class.java)
      nm?.notify(NOTIFICATION_ID, notif)
      nm != null
    } catch (e: Exception) {
      Log.e(TAG, "posting pairing notification failed", e)
      false
    }
  }

  /** Replaces the prompt (same notification id) with the pairing outcome. */
  fun postOutcome(context: Context, text: String) {
    try {
      ensureChannel(context)
      val notif = Notification.Builder(context, CHANNEL_ID)
        .setContentTitle("KF32 FPV pairing")
        .setContentText(text)
        .setStyle(Notification.BigTextStyle().bigText(text))
        .setSmallIcon(android.R.drawable.ic_menu_edit)
        .setVisibility(Notification.VISIBILITY_PRIVATE)
        .build()
      context.getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, notif)
    } catch (e: Exception) {
      Log.w(TAG, "posting pairing outcome failed: ${e.message}")
    }
  }
}

/**
 * Receives the code typed into the pairing notification's RemoteInput action
 * (explicit intent from our own PendingIntent only; exported=false) and pairs
 * via AdbSelfClient on a background thread, then reports back into the same
 * notification.
 */
class PairCodeReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    if (intent.action != null && intent.action != PairingNotifications.ACTION_PAIR_CODE) return
    val ctx = context.applicationContext
    val raw = try {
      RemoteInput.getResultsFromIntent(intent)
        ?.getCharSequence(PairingNotifications.KEY_CODE)?.toString()
    } catch (e: Exception) {
      Log.w("KF32Net", "extracting pairing code failed: ${e.message}")
      null
    }
    // Tolerate spaces/dashes from on-screen entry; adbd wants the bare digits.
    val code = raw.orEmpty().filter { it.isDigit() }
    if (code.isEmpty()) {
      PairingNotifications.postOutcome(
        ctx,
        "No pairing code was entered. Type the 6-digit code from the Settings pairing dialog into the KF32 FPV pairing notification, or use the in-app code field in Diagnostics.",
      )
      return
    }
    val port = PairingNotifications.storedPort(ctx)
    if (port <= 0) {
      PairingNotifications.postOutcome(
        ctx,
        "Pairing port unknown - open KF32 FPV Diagnostics and tap Find pairing port again, then enter the fresh code here.",
      )
      return
    }
    // Replace the input action right away so the code can't be submitted twice.
    PairingNotifications.postOutcome(ctx, "Pairing with the entered code on port $port...")
    val pending = goAsync()
    Thread {
      try {
        val (paired, granted) = AdbSelfClient.pairAndSelfGrant(ctx, "127.0.0.1", port, code)
        Log.i("KF32Net", "notification pairing paired=$paired granted=$granted port=$port")
        PairingNotifications.postOutcome(
          ctx,
          when {
            !paired -> "Pairing failed. Check the code, keep the Settings pairing dialog open, stay connected to a trusted Wi-Fi network, then tap Find pairing port in KF32 FPV again for a fresh code."
            granted -> "Paired and WRITE_SECURE_SETTINGS self-granted. Dual Wi-Fi can now be enabled after reboot automatically."
            else -> "Paired, but the secure-settings self-grant was refused. On HyperOS enable \"USB debugging (Security settings)\" in Developer options, then pair again or use Enable dual Wi-Fi now."
          },
        )
      } catch (e: Exception) {
        Log.e("KF32Net", "notification pairing crashed", e)
        PairingNotifications.postOutcome(
          ctx,
          "Pairing failed: ${e.message}. Tap Find pairing port in KF32 FPV again and retry.",
        )
      } finally {
        pending.finish()
      }
    }.start()
  }
}
