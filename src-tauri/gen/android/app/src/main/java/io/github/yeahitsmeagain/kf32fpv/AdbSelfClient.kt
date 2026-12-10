package io.github.yeahitsmeagain.kf32fpv

import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.provider.Settings
import android.util.Log
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo
import org.bouncycastle.cert.X509CertificateHolder
import org.bouncycastle.cert.X509v3CertificateBuilder
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import org.conscrypt.Conscrypt
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.Socket
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.PublicKey
import java.security.Security
import java.security.cert.Certificate
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.math.BigInteger
import java.util.Date
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Self-ADB client: pair once with this device's own adbd, then run shell
 * commands (uid 2000) with no PC — notably the dual-Wi-Fi overlay command.
 *
 * Adapted from mouldybread/adb-auto-enable (MIT) — see THIRD_PARTY_NOTICES.md.
 * ADB wire protocol by MuntashirAkon/libadb-android (Apache-2.0 grant).
 */
object AdbSelfClient {
  private const val TAG = "KF32Adb"
  const val OVERLAY_COMMAND =
    "cmd wifi force-overlay-config-value bool config_wifiMultiStaLocalOnlyConcurrencyEnabled enabled true"
  const val OVERLAY_VERIFY_MARKER =
    "config_wifiMultiStaLocalOnlyConcurrencyEnabled, value: true"

  @Volatile private var providersReady = false

  data class EnableResult(
    val paired: Boolean,
    val secureSettingsGranted: Boolean,
    val overlayApplied: Boolean,
    val detail: String,
  )

  /** Pairing outcome with a user-visible explanation (never carries the code). */
  data class PairOutcome(
    val paired: Boolean,
    val granted: Boolean,
    val detail: String,
  )

  /**
   * Catch Throwable, not just Exception: loading Conscrypt/libadb can fail
   * with Errors (UnsatisfiedLinkError, NoClassDefFoundError) on ROMs where
   * the bundled native TLS exporter does not load. Those must degrade to a
   * logged failure here, never kill the process while the plugin calls in.
   */
  fun installSecurityProviders() {
    if (providersReady) return
    synchronized(this) {
      if (providersReady) return
      try {
        Security.removeProvider("BC")
        Security.insertProviderAt(BouncyCastleProvider(), 1)
        Security.insertProviderAt(Conscrypt.newProvider(), 2)
        providersReady = true
      } catch (t: Throwable) {
        Log.e(TAG, "security provider setup failed; continuing without them", t)
      }
    }
  }

  fun pairedKeysExist(context: Context): Boolean =
    try {
      keyFiles(context).all { it.exists() }
    } catch (t: Throwable) {
      Log.w(TAG, "pairedKeysExist failed: ${t.javaClass.simpleName}: ${t.message}")
      false
    }

  private fun keyFiles(context: Context): List<File> =
    listOf(
      File(context.filesDir, "adb_key"),
      File(context.filesDir, "adb_key.pub"),
      File(context.filesDir, "adb_cert"),
    )

  fun hasSecureSettings(context: Context): Boolean =
    try {
      context.checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS") ==
        PackageManager.PERMISSION_GRANTED
    } catch (t: Throwable) {
      Log.w(TAG, "hasSecureSettings failed: ${t.javaClass.simpleName}: ${t.message}")
      false
    }

  fun wirelessDebuggingOn(context: Context): Boolean =
    try {
      Settings.Global.getInt(context.contentResolver, "adb_wifi_enabled", 0) == 1
    } catch (t: Throwable) {
      false
    }

  /**
   * Pair with this device's adbd (user supplies the 6-digit code), then
   * self-grant. Never throws: every failure becomes a PairOutcome whose
   * detail the UI can show verbatim (plugin callers also guard Throwable).
   */
  fun pairAndSelfGrant(context: Context, host: String, port: Int, code: String): PairOutcome {
    installSecurityProviders()
    val digits = code.filter { it.isDigit() }
    if (Build.VERSION.SDK_INT < 30) {
      val detail =
        "Wireless debugging pairing needs Android 11 (API 30) or newer; this device " +
          "is API ${Build.VERSION.SDK_INT}. Use the manual PC adb one-liner from the " +
          "guidance above instead."
      Log.w(TAG, detail)
      return PairOutcome(false, false, detail)
    }
    if (port !in 1..65535) {
      return PairOutcome(false, false, "Invalid pairing port $port. Tap Find pairing port again.")
    }
    if (digits.length != 6) {
      return PairOutcome(false, false, "Pairing code must be exactly 6 digits.")
    }
    var manager: SimpleAdbManager? = null
    return try {
      manager = SimpleAdbManager(context)
      // Bound the handshake: without a timeout a stale/wrong port whose peer
      // accepts TCP but never speaks ADB would hang the single plugin thread.
      manager.setTimeout(15, TimeUnit.SECONDS)
      if (!manager.pair(host, port, digits)) {
        Log.e(TAG, "pairing rejected by adbd on $host:$port")
        return PairOutcome(
          false, false,
          "adbd rejected the pairing (wrong or expired code/port, or the pairing " +
            "dialog was closed). Keep the Settings pairing dialog open and retry " +
            "with a fresh code.",
        )
      }
      Log.i(TAG, "pairing succeeded")
      val (granted, grantDetail) = trySelfGrant(context, host, port)
      PairOutcome(
        true, granted,
        if (granted) {
          "Paired and WRITE_SECURE_SETTINGS self-granted. Dual Wi-Fi can now be enabled after reboot automatically."
        } else {
          "Paired, but the secure-settings self-grant was refused ($grantDetail). " +
            "On HyperOS enable \"USB debugging (Security settings)\" in Developer " +
            "options, then pair again / use Enable now."
        },
      )
    } catch (t: Throwable) {
      if (t is InterruptedException) Thread.currentThread().interrupt()
      Log.e(TAG, "pairing failed", t)
      PairOutcome(
        false, false,
        "Pairing failed (${t.javaClass.simpleName}: ${t.message}). Keep the Settings " +
          "pairing dialog open, stay on a trusted Wi-Fi network, then retry.",
      )
    } finally {
      try { manager?.close() } catch (t: Throwable) { /* best effort */ }
    }
  }

  /** Returns (granted, diagnosable detail from the shell command or the failure). */
  private fun trySelfGrant(context: Context, host: String, port: Int): Pair<Boolean, String> {
    if (hasSecureSettings(context)) return Pair(true, "already granted")
    var manager: SimpleAdbManager? = null
    return try {
      manager = SimpleAdbManager(context)
      manager.setTimeout(10, TimeUnit.SECONDS)
      if (!manager.connect(host, port)) {
        return Pair(false, "could not connect to adbd on $host:$port for the self-grant")
      }
      val out = execShell(
        manager, "pm grant ${context.packageName} android.permission.WRITE_SECURE_SETTINGS",
      ).trim()
      Thread.sleep(1000)
      val granted = hasSecureSettings(context)
      Pair(
        granted,
        if (granted) {
          "granted"
        } else {
          out.ifEmpty { "pm grant produced no output and the permission is still missing" }
        },
      )
    } catch (t: Throwable) {
      if (t is InterruptedException) Thread.currentThread().interrupt()
      Log.e(TAG, "self-grant failed", t)
      Pair(false, "${t.javaClass.simpleName}: ${t.message}")
    } finally {
      try { manager?.close() } catch (t: Throwable) { /* best effort */ }
    }
  }

  private fun execShell(manager: SimpleAdbManager, command: String, timeoutMs: Long = 20_000): String {
    val out = StringBuilder()
    val stream = manager.openStream("shell:$command")
    // libadb's stream read waits without any timeout of its own, so a watchdog
    // closes the stream at the deadline (closing wakes the blocked reader with
    // "Stream closed."); the flag distinguishes that from a clean EOF.
    val timedOut = AtomicBoolean(false)
    val watchdog = Thread {
      try {
        Thread.sleep(timeoutMs)
      } catch (e: InterruptedException) {
        return@Thread
      }
      timedOut.set(true)
      try { stream.close() } catch (t: Throwable) { /* best effort */ }
    }
    watchdog.isDaemon = true
    watchdog.start()
    try {
      stream.use { s ->
        val input = s.openInputStream()
        val buf = ByteArray(1024)
        try {
          while (true) {
            val n = input.read(buf)
            if (n == -1) break
            out.append(String(buf, 0, n, Charsets.UTF_8))
            if (out.length > 65_536) break
          }
        } catch (t: Throwable) {
          if (timedOut.get()) throw IOException("timed out after ${timeoutMs}ms")
          val msg = t.message ?: ""
          if (!msg.contains("Stream closed", ignoreCase = true)) throw t
        }
      }
    } finally {
      watchdog.interrupt()
      try { stream.close() } catch (t: Throwable) { /* best effort */ }
    }
    if (timedOut.get()) throw IOException("timed out after ${timeoutMs}ms")
    return out.toString()
  }

  private fun waitForWifi(context: Context, timeoutSec: Int): Boolean {
    val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
      ?: run {
        Log.w(TAG, "no ConnectivityManager; cannot wait for Wi-Fi")
        return false
      }
    val deadline = System.currentTimeMillis() + timeoutSec * 1000L
    while (System.currentTimeMillis() < deadline) {
      try {
        val net = cm.activeNetwork
        val caps = if (net != null) cm.getNetworkCapabilities(net) else null
        val lp = if (net != null) cm.getLinkProperties(net) else null
        val hasIpv4 = lp?.linkAddresses?.any { it.address is Inet4Address && !it.address.isLoopbackAddress } == true
        if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && hasIpv4) return true
      } catch (t: Throwable) {
        Log.w(TAG, "wifi poll failed: ${t.javaClass.simpleName}: ${t.message}")
      }
      try {
        Thread.sleep(1000)
      } catch (e: InterruptedException) {
        Thread.currentThread().interrupt()
        return false
      }
    }
    return false
  }

  private fun sweepOpenLoopbackPorts(): List<Int> {
    val open = mutableListOf<Int>()
    fun tryPort(port: Int) {
      try {
        Socket().use { s ->
          s.connect(InetSocketAddress("127.0.0.1", port), 40)
          open.add(port)
        }
      } catch (t: Throwable) {
        // closed — the common case on loopback (RST is immediate)
      }
    }
    for (port in 32768..60999) {
      tryPort(port)
      if (open.size >= 8) break
    }
    // Some ROMs draw ephemeral ports from the IANA range above Android's.
    if (open.isEmpty()) {
      for (port in 61000..65535) {
        tryPort(port)
        if (open.size >= 8) break
      }
    }
    return open
  }

  /**
   * The whole after-reboot routine: enable Wireless Debugging (when the
   * secure-settings grant allows), find adbd's random port, connect over
   * loopback, run the overlay command, verify, restore the toggle.
   */
  fun runEnableDualWifi(context: Context, log: (String) -> Unit): EnableResult {
    installSecurityProviders()
    var granted = hasSecureSettings(context)
    val paired = pairedKeysExist(context)
    val wirelessBefore = wirelessDebuggingOn(context)
    log("start paired=$paired granted=$granted wirelessBefore=$wirelessBefore")

    if (!paired) {
      return EnableResult(false, granted, false,
        "Not paired yet. Use Pair in Diagnostics once (split-screen with the Settings pairing dialog).")
    }
    if (Build.VERSION.SDK_INT < 30) {
      val detail =
        "Wireless Debugging needs Android 11 (API 30) or newer; this device is API " +
          "${Build.VERSION.SDK_INT}. Use the manual PC adb one-liner from the guidance above instead."
      log("unsupported sdk: $detail")
      return EnableResult(paired, granted, false, detail)
    }
    try {
      if (granted) {
        try {
          Settings.Global.putInt(context.contentResolver, "adb_wifi_enabled", 1)
          Settings.Global.putLong(context.contentResolver, "adb_allowed_connection_time", 0L)
          log("wireless debugging enabled via WRITE_SECURE_SETTINGS")
        } catch (t: Throwable) {
          log("failed to enable wireless debugging: ${t.javaClass.simpleName}: ${t.message}")
        }
      } else {
        log("no WRITE_SECURE_SETTINGS grant; continuing only if wireless debugging is already on")
      }
      if (!granted && !wirelessDebuggingOn(context)) {
        return EnableResult(paired, granted, false,
          "WRITE_SECURE_SETTINGS not granted and Wireless Debugging is off. " +
          "Pair in Diagnostics (which self-grants), or run the ADB one-liner from a PC once.")
      }

      if (!waitForWifi(context, 60)) {
        log("wifi wait timed out; continuing anyway")
      }
      Thread.sleep(3000)

      // Find adbd: mDNS first; if that port does not connect (stale callback,
      // another device's service, dialog closed) fall back to a loopback sweep
      // instead of giving up on the first answer.
      val mdnsPort = AdbMdnsDiscover.discoverPort(context, AdbMdnsDiscover.TYPE_CONNECT, 12_000)
      log("mDNS connect port=$mdnsPort")

      var manager: SimpleAdbManager? = null
      var usedPort = -1
      val tried = mutableListOf<Int>()
      fun tryConnect(ports: List<Int>): Boolean {
        for (port in ports) {
          if (port in tried) continue
          tried.add(port)
          var m: SimpleAdbManager? = null
          try {
            m = SimpleAdbManager(context)
            m.setTimeout(8, TimeUnit.SECONDS)
            if (m.connect("127.0.0.1", port)) {
              manager = m
              usedPort = port
              return true
            }
            log("connect 127.0.0.1:$port not accepted by adbd")
          } catch (t: Throwable) {
            log("connect 127.0.0.1:$port failed: ${t.javaClass.simpleName}: ${t.message}")
          }
          try { m?.close() } catch (t: Throwable) { /* best effort */ }
        }
        return false
      }

      var connected = if (mdnsPort > 0) tryConnect(listOf(mdnsPort)) else false
      if (!connected) {
        val swept = sweepOpenLoopbackPorts()
        log("port sweep open=$swept")
        connected = tryConnect(swept)
      }
      if (!connected) {
        return EnableResult(paired, granted, false,
          "Could not connect to this device's adbd over loopback (ports tried: $tried). " +
          "Is Wireless Debugging on and this network trusted (Always allow)?")
      }
      val mgr = manager ?: return EnableResult(paired, granted, false,
        "Could not connect to this device's adbd over loopback (ports tried: $tried). " +
        "Is Wireless Debugging on and this network trusted (Always allow)?")
      log("connected to adbd on 127.0.0.1:$usedPort")

      try {
        if (!granted) {
          val grantOut = execShell(
            mgr, "pm grant ${context.packageName} android.permission.WRITE_SECURE_SETTINGS",
          ).trim()
          Thread.sleep(800)
          granted = hasSecureSettings(context)
          log("self-grant retry granted=$granted output=${grantOut.ifEmpty { "<empty>" }}")
        }
        val out = execShell(mgr, OVERLAY_COMMAND)
        log("overlay cmd output: ${out.trim().ifEmpty { "<empty>" }}")
        val verify = execShell(mgr, "cmd wifi get-overlay-config-values")
        val applied = verify.contains(OVERLAY_VERIFY_MARKER)
        log("overlay applied=$applied")

        if (granted && !wirelessBefore) {
          try {
            val offOut = execShell(mgr, "settings put global adb_wifi_enabled 0").trim()
            log("wireless debugging turned back off output=${offOut.ifEmpty { "<empty>" }}")
          } catch (t: Throwable) {
            log("failed to turn wireless debugging off: ${t.javaClass.simpleName}: ${t.message}")
          }
        }
        val verifyLine = verify.lineSequence().firstOrNull { it.contains("LocalOnly") }
          ?: verify.trim().take(200).ifEmpty { "<empty>" }
        return EnableResult(paired, granted, applied,
          if (applied) "Dual Wi-Fi enabled: the car hotspot will now land on a secondary interface while home Wi-Fi stays default."
          else "Overlay command ran but verification did not see the value true. " +
            "Command output: ${out.trim().take(200).ifEmpty { "<empty>" }} | " +
            "Verify line: $verifyLine. This device's Wi-Fi service may not expose " +
            "the overlay; see logcat tag KF32Adb / dualwifi-boot.log for the full trace.")
      } finally {
        try { mgr.close() } catch (t: Throwable) { /* best effort */ }
      }
    } catch (t: Throwable) {
      if (t is InterruptedException) Thread.currentThread().interrupt()
      Log.e(TAG, "runEnableDualWifi failed", t)
      log("runEnableDualWifi failed: ${t.javaClass.simpleName}: ${t.message}")
      return EnableResult(paired, granted, false,
        "Failed (${t.javaClass.simpleName}: ${t.message}). See logcat tag KF32Adb / dualwifi-boot.log.")
    }
  }

  /** libadb connection manager with persisted key/cert (adapted from adb-auto-enable, MIT). */
  class SimpleAdbManager(context: Context) : AbsAdbConnectionManager() {
    private var privateKey: PrivateKey
    private var publicKey: PublicKey
    private var certificate: X509Certificate
    private val keyFile = File(context.filesDir, "adb_key")
    private val pubKeyFile = File(context.filesDir, "adb_key.pub")
    private val certFile = File(context.filesDir, "adb_cert")

    init {
      setApi(Build.VERSION.SDK_INT)
      if (keyFile.exists() && pubKeyFile.exists() && certFile.exists()) {
        try {
          val kf = KeyFactory.getInstance("RSA")
          privateKey = kf.generatePrivate(PKCS8EncodedKeySpec(keyFile.readBytes()))
          publicKey = kf.generatePublic(X509EncodedKeySpec(pubKeyFile.readBytes()))
          certificate = CertificateFactory.getInstance("X.509")
            .generateCertificate(ByteArrayInputStream(certFile.readBytes())) as X509Certificate
        } catch (t: Throwable) {
          Log.e(TAG, "loading persisted keys failed, regenerating", t)
          val kp = generateKeyPair()
          privateKey = kp.private
          publicKey = kp.public
          certificate = generateSelfSignedCertificate(kp)
          persist()
        }
      } else {
        val kp = generateKeyPair()
        privateKey = kp.private
        publicKey = kp.public
        certificate = generateSelfSignedCertificate(kp)
        persist()
      }
    }

    /**
     * Persist best-effort: a storage failure (full disk, SELinux) must not
     * abort pairing — the in-memory key still works for this session, and a
     * later load regenerates cleanly instead of crash-looping on a corrupt
     * half-written file (writes go through a temp file + rename).
     */
    private fun persist() {
      try {
        writeAtomically(keyFile, privateKey.encoded)
        writeAtomically(pubKeyFile, publicKey.encoded)
        writeAtomically(certFile, certificate.encoded)
      } catch (t: Throwable) {
        Log.e(TAG, "persisting ADB keys failed; keeping them in memory only", t)
      }
    }

    private fun writeAtomically(dest: File, bytes: ByteArray) {
      val tmp = File(dest.parentFile, dest.name + ".tmp")
      tmp.writeBytes(bytes)
      if (!tmp.renameTo(dest)) {
        dest.writeBytes(bytes)
        tmp.delete()
      }
    }

    private fun generateKeyPair(): KeyPair {
      val gen = KeyPairGenerator.getInstance("RSA")
      // Pin 2048: provider defaults vary by ROM and adbd expects a 2048-bit key.
      gen.initialize(2048)
      return gen.generateKeyPair()
    }

    private fun generateSelfSignedCertificate(keyPair: KeyPair): X509Certificate {
      val issuer = X500Name("CN=KF32FPV")
      val serial = BigInteger.valueOf(System.currentTimeMillis())
      val dayMs = 24 * 60 * 60 * 1000L
      val notBefore = Date(System.currentTimeMillis() - dayMs)
      val notAfter = Date(System.currentTimeMillis() + 3650L * dayMs)
      val pubInfo = SubjectPublicKeyInfo.getInstance(keyPair.public.encoded)
      val builder = X509v3CertificateBuilder(issuer, serial, notBefore, notAfter, issuer, pubInfo)
      return try {
        val signer = JcaContentSignerBuilder("SHA256withRSA").setProvider("BC").build(keyPair.private)
        val holder: X509CertificateHolder = builder.build(signer)
        JcaX509CertificateConverter().setProvider("BC").getCertificate(holder)
      } catch (t: Throwable) {
        // The bundled BC provider failed to install on this ROM; the platform
        // provider can still sign the self-signed cert.
        Log.w(TAG, "BC cert signing failed (${t.message}); retrying with the platform provider")
        val signer = JcaContentSignerBuilder("SHA256withRSA").build(keyPair.private)
        val holder: X509CertificateHolder = builder.build(signer)
        JcaX509CertificateConverter().getCertificate(holder)
      }
    }

    // Referenced to keep the FileInputStream import path honest for lint;
    // actual reads use File.readBytes() above.
    @Suppress("unused")
    private fun readViaStream(f: File): ByteArray = FileInputStream(f).use { it.readBytes() }

    override fun getPrivateKey(): PrivateKey = privateKey
    override fun getCertificate(): Certificate = certificate
    override fun getDeviceName(): String = "KF32FPV"
  }
}
