package io.github.yeahitsmeagain.kf32fpv

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.app.NotificationCompat
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * After reboot: enable dual Wi-Fi via self-ADB, then stop.
 * Boot sequencing adapted from mouldybread/adb-auto-enable (MIT):
 * receiver starts the foreground service immediately, the service
 * writes adb_wifi_enabled first (when granted), waits for Wi-Fi,
 * discovers adbd's random port, connects over loopback.
 */
class DualWifiBootService : Service() {

  companion object {
    private const val CHANNEL_ID = "kf32-dualwifi"
    private const val NOTIFICATION_ID = 1
    private const val MAX_ATTEMPTS = 3
    private const val RETRY_DELAY_MS = 10_000L

    // The service is started from both BOOT_COMPLETED and every app launch;
    // overlapping routines would race on the persisted ADB keys and double
    // the shell commands, so only one may run at a time.
    private val running = AtomicBoolean(false)
  }

  override fun onCreate() {
    super.onCreate()
    // Same self-repair as on app launch (adb-auto-enable does it on every
    // service start): some OEMs disable the boot receiver behind our back.
    DualWifiBootReceiver.ensureEnabled(this)
  }

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    startForegroundCompat("Waiting for Wi-Fi…")
    if (!running.compareAndSet(false, true)) {
      Log.i("KF32Boot", "dual-Wi-Fi routine already running; ignoring duplicate start")
      return START_NOT_STICKY
    }
    try {
    Thread {
      val logFile = File(filesDir, "dualwifi-boot.log")
      val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
      fun log(msg: String) {
        val line = "[${stamp.format(Date())}] $msg"
        Log.i("KF32Boot", msg)
        try {
          logFile.appendText(line + "\n")
        } catch (t: Throwable) {
          Log.w("KF32Boot", "boot log append failed: ${t.javaClass.simpleName}: ${t.message}")
        }
      }
      // Stage updates follow the routine's own log lines, same notification id.
      fun stageFor(msg: String) {
        when {
          msg.contains("wifi wait timed out") ||
            msg.contains("mDNS connect port") ||
            msg.contains("port sweep") -> updateNotification("Discovering ADB port…")
          msg.contains("connected to adbd") ||
            msg.contains("overlay cmd") ||
            msg.contains("overlay applied") -> updateNotification("Enabling dual Wi-Fi…")
        }
      }
      try {
        log("boot routine starting")
        var succeeded = false
        var determinate = false
        var lastResult: AdbSelfClient.EnableResult? = null
        var attempt = 0
        while (attempt < MAX_ATTEMPTS && !succeeded && !determinate) {
          attempt++
          log("boot routine attempt $attempt/$MAX_ATTEMPTS starting")
          updateNotification("Waiting for Wi-Fi…")
          val result: AdbSelfClient.EnableResult? = try {
            AdbSelfClient.runEnableDualWifi(applicationContext) { msg ->
              log(msg)
              stageFor(msg)
            }
          } catch (t: Throwable) {
            if (t is InterruptedException) Thread.currentThread().interrupt()
            Log.e("KF32Boot", "boot routine attempt $attempt crashed", t)
            log("boot routine attempt $attempt crashed: ${t.javaClass.simpleName}: ${t.message}")
            null
          }
          if (result != null) {
            lastResult = result
            log("attempt $attempt result overlayApplied=${result.overlayApplied} paired=${result.paired} granted=${result.secureSettingsGranted} detail=${result.detail}")
            if (result.overlayApplied) {
              succeeded = true
              break
            }
            if (isDeterminateFailure(result)) {
              determinate = true
              log("attempt $attempt failed determinately; not retrying")
              break
            }
          }
          if (attempt >= MAX_ATTEMPTS) break
          log("attempt $attempt failed; retrying in ${RETRY_DELAY_MS / 1000}s")
          updateNotification("Attempt $attempt failed - retrying in ${RETRY_DELAY_MS / 1000}s…")
          try {
            Thread.sleep(RETRY_DELAY_MS)
          } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            log("retry wait interrupted")
            break
          }
        }
        updateNotification(
          when {
            succeeded -> "Dual Wi-Fi enabled"
            determinate -> "Dual Wi-Fi setup failed: ${lastResult?.detail ?: "see dualwifi-boot.log"}"
            else -> "Dual Wi-Fi enable failed after $MAX_ATTEMPTS attempts - see dualwifi-boot.log"
          },
        )
        log("boot routine finished success=$succeeded determinate=$determinate attempts=$attempt")
      } catch (t: Throwable) {
        Log.e("KF32Boot", "boot routine crashed", t)
        log("boot routine crashed: ${t.javaClass.simpleName}: ${t.message}")
        updateNotification("Dual Wi-Fi setup failed - see dualwifi-boot.log")
      } finally {
        running.set(false)
        stopSelf()
      }
    }.start()
    } catch (t: Throwable) {
      running.set(false)
      Log.e("KF32Boot", "failed to start dual-Wi-Fi routine thread", t)
      stopSelf()
    }
    return START_NOT_STICKY
  }

  /**
   * Failures no retry can fix (mirrors adb-auto-enable's stop policy): not
   * paired yet, or WRITE_SECURE_SETTINGS missing while Wireless Debugging is
   * off, so the routine could not even turn adbd on. Detected from the
   * EnableResult fields/detail rather than retrying blindly.
   */
  private fun isDeterminateFailure(result: AdbSelfClient.EnableResult): Boolean {
    if (result.overlayApplied) return false
    if (!result.paired) return true
    if (result.detail.contains("WRITE_SECURE_SETTINGS not granted and Wireless Debugging is off")) {
      return true
    }
    return !result.secureSettingsGranted && !AdbSelfClient.wirelessDebuggingOn(applicationContext)
  }

  private fun buildNotification(text: String): Notification {
    val nm = getSystemService(NotificationManager::class.java)
    if (Build.VERSION.SDK_INT >= 26) {
      nm?.createNotificationChannel(
        NotificationChannel(CHANNEL_ID, "Dual Wi-Fi setup", NotificationManager.IMPORTANCE_LOW)
      )
    }
    // NotificationCompat: the framework Builder(String channelId) constructor
    // does not exist below API 26 and would throw NoSuchMethodError there.
    return NotificationCompat.Builder(this, CHANNEL_ID)
      .setContentTitle("KF32 FPV")
      .setContentText(text)
      .setSmallIcon(android.R.drawable.ic_menu_preferences)
      .build()
  }

  private fun updateNotification(text: String) {
    try {
      getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, buildNotification(text))
    } catch (t: Throwable) {
      Log.w("KF32Boot", "notification update failed: ${t.javaClass.simpleName}: ${t.message}")
    }
  }

  private fun startForegroundCompat(text: String) {
    try {
      val notif = buildNotification(text)
      if (Build.VERSION.SDK_INT >= 30) {
        startForeground(NOTIFICATION_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
      } else {
        startForeground(NOTIFICATION_ID, notif)
      }
    } catch (t: Throwable) {
      // e.g. a ROM rejecting the connectedDevice type: retry plain rather
      // than dying before the routine (and its diagnosable log) ever starts.
      Log.e("KF32Boot", "startForeground with type failed; retrying plain", t)
      try {
        startForeground(NOTIFICATION_ID, buildNotification(text))
      } catch (t2: Throwable) {
        Log.e("KF32Boot", "startForeground failed", t2)
      }
    }
  }
}

class DualWifiBootReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
    try {
      // Quiet no-op until the user has paired once: starting the service (and
      // its notification) on every boot of an unpaired install is pure spam,
      // and the routine cannot do anything without keys anyway.
      if (!AdbSelfClient.pairedKeysExist(context.applicationContext)) {
        Log.i("KF32Boot", "BOOT_COMPLETED but not paired yet; skipping dual-Wi-Fi routine")
        return
      }
      Log.i("KF32Boot", "BOOT_COMPLETED received, starting dual-Wi-Fi service")
      val svc = Intent(context, DualWifiBootService::class.java)
      ContextCompat.startForegroundService(context, svc)
    } catch (t: Throwable) {
      // Foreground-service start restrictions can reject a background start on
      // some builds; the next app launch retries the same routine. A boot
      // receiver must never crash boot itself, whatever the ROM throws.
      Log.e("KF32Boot", "starting dual-Wi-Fi service failed", t)
    }
  }

  companion object {
    /** Some OEMs disable boot receivers behind the app's back; repair on launch. */
    fun ensureEnabled(context: Context) {
      try {
        val pm = context.packageManager
        val cn = ComponentName(context, DualWifiBootReceiver::class.java)
        val state = pm.getComponentEnabledSetting(cn)
        if (state != PackageManager.COMPONENT_ENABLED_STATE_ENABLED &&
          state != PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
        ) {
          pm.setComponentEnabledSetting(
            cn,
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
            PackageManager.DONT_KILL_APP,
          )
        }
      } catch (t: Throwable) {
        Log.w("KF32Boot", "ensureEnabled failed: ${t.javaClass.simpleName}: ${t.message}")
      }
    }
  }
}
