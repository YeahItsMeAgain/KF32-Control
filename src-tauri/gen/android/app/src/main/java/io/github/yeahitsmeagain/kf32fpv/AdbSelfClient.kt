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

  fun installSecurityProviders() {
    if (providersReady) return
    synchronized(this) {
      if (providersReady) return
      try {
        Security.removeProvider("BC")
        Security.insertProviderAt(BouncyCastleProvider(), 1)
        Security.insertProviderAt(Conscrypt.newProvider(), 2)
      } catch (e: Exception) {
        Log.e(TAG, "security provider setup failed", e)
      }
      providersReady = true
    }
  }

  fun pairedKeysExist(context: Context): Boolean =
    keyFiles(context).all { it.exists() }

  private fun keyFiles(context: Context): List<File> =
    listOf(
      File(context.filesDir, "adb_key"),
      File(context.filesDir, "adb_key.pub"),
      File(context.filesDir, "adb_cert"),
    )

  fun hasSecureSettings(context: Context): Boolean =
    context.checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS") ==
      PackageManager.PERMISSION_GRANTED

  fun wirelessDebuggingOn(context: Context): Boolean =
    try {
      Settings.Global.getInt(context.contentResolver, "adb_wifi_enabled", 0) == 1
    } catch (e: Exception) {
      false
    }

  /** Pair with this device's adbd (user supplies the 6-digit code), then self-grant. */
  fun pairAndSelfGrant(context: Context, host: String, port: Int, code: String): Pair<Boolean, Boolean> {
    installSecurityProviders()
    var manager: SimpleAdbManager? = null
    return try {
      manager = SimpleAdbManager(context)
      manager.pair(host, port, code)
      Log.i(TAG, "pairing succeeded")
      val granted = trySelfGrant(context, host, port)
      Pair(true, granted)
    } catch (e: Exception) {
      Log.e(TAG, "pairing failed", e)
      Pair(false, false)
    } finally {
      try { manager?.close() } catch (e: Exception) { /* best effort */ }
    }
  }

  private fun trySelfGrant(context: Context, host: String, port: Int): Boolean {
    if (hasSecureSettings(context)) return true
    var manager: SimpleAdbManager? = null
    return try {
      manager = SimpleAdbManager(context)
      manager.setTimeout(10, TimeUnit.SECONDS)
      if (!manager.connect(host, port)) return false
      execShell(manager, "pm grant ${context.packageName} android.permission.WRITE_SECURE_SETTINGS")
      Thread.sleep(1000)
      hasSecureSettings(context)
    } catch (e: Exception) {
      Log.e(TAG, "self-grant failed", e)
      false
    } finally {
      try { manager?.close() } catch (e: Exception) { /* best effort */ }
    }
  }

  private fun execShell(manager: SimpleAdbManager, command: String): String {
    val out = StringBuilder()
    manager.openStream("shell:$command").use { stream ->
      val input = stream.openInputStream()
      val buf = ByteArray(1024)
      try {
        while (true) {
          val n = input.read(buf)
          if (n == -1) break
          out.append(String(buf, 0, n, Charsets.UTF_8))
        }
      } catch (e: Exception) {
        if (e.message != "Stream closed.") throw e
      }
    }
    return out.toString()
  }

  private fun waitForWifi(context: Context, timeoutSec: Int): Boolean {
    val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    val deadline = System.currentTimeMillis() + timeoutSec * 1000L
    while (System.currentTimeMillis() < deadline) {
      try {
        val net = cm.activeNetwork
        val caps = if (net != null) cm.getNetworkCapabilities(net) else null
        val lp = if (net != null) cm.getLinkProperties(net) else null
        val hasIpv4 = lp?.linkAddresses?.any { it.address is Inet4Address && !it.address.isLoopbackAddress } == true
        if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && hasIpv4) return true
      } catch (e: Exception) {
        Log.w(TAG, "wifi poll failed: ${e.message}")
      }
      Thread.sleep(1000)
    }
    return false
  }

  private fun sweepOpenLoopbackPorts(): List<Int> {
    val open = mutableListOf<Int>()
    for (port in 32768..60999) {
      try {
        Socket().use { s ->
          s.connect(InetSocketAddress("127.0.0.1", port), 40)
          open.add(port)
        }
      } catch (e: Exception) {
        // closed — the common case on loopback (RST is immediate)
      }
      if (open.size >= 8) break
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
    try {
      if (granted) {
        try {
          Settings.Global.putInt(context.contentResolver, "adb_wifi_enabled", 1)
          Settings.Global.putLong(context.contentResolver, "adb_allowed_connection_time", 0L)
          log("wireless debugging enabled via WRITE_SECURE_SETTINGS")
        } catch (e: Exception) {
          log("failed to enable wireless debugging: ${e.message}")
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

      // Find adbd: mDNS first, loopback port sweep as fallback.
      val mdnsPort = AdbMdnsDiscover.discoverPort(context, AdbMdnsDiscover.TYPE_CONNECT, 12_000)
      log("mDNS connect port=$mdnsPort")
      val candidates = mutableListOf<Int>()
      if (mdnsPort > 0) candidates.add(mdnsPort)
      if (candidates.isEmpty()) {
        val swept = sweepOpenLoopbackPorts()
        log("port sweep open=$swept")
        candidates.addAll(swept)
      }

      var manager: SimpleAdbManager? = null
      var connected = false
      var usedPort = -1
      for (port in candidates) {
        var m: SimpleAdbManager? = null
        try {
          m = SimpleAdbManager(context)
          m.setTimeout(8, TimeUnit.SECONDS)
          if (m.connect("127.0.0.1", port)) {
            manager = m
            connected = true
            usedPort = port
            break
          }
        } catch (e: Exception) {
          log("connect 127.0.0.1:$port failed: ${e.message}")
        }
        try { m?.close() } catch (e: Exception) { /* best effort */ }
      }
      if (!connected || manager == null) {
        return EnableResult(paired, granted, false,
          "Could not connect to this device's adbd over loopback (ports tried: $candidates). " +
          "Is Wireless Debugging on and this network trusted (Always allow)?")
      }
      log("connected to adbd on 127.0.0.1:$usedPort")

      try {
        if (!granted) {
          execShell(manager, "pm grant ${context.packageName} android.permission.WRITE_SECURE_SETTINGS")
          Thread.sleep(800)
          granted = hasSecureSettings(context)
          log("self-grant retry granted=$granted")
        }
        val out = execShell(manager, OVERLAY_COMMAND)
        log("overlay cmd output: ${out.trim().ifEmpty { "<empty>" }}")
        val verify = execShell(manager, "cmd wifi get-overlay-config-values")
        val applied = verify.contains(OVERLAY_VERIFY_MARKER)
        log("overlay applied=$applied")

        if (granted && !wirelessBefore) {
          try {
            execShell(manager, "settings put global adb_wifi_enabled 0")
            log("wireless debugging turned back off")
          } catch (e: Exception) {
            log("failed to turn wireless debugging off: ${e.message}")
          }
        }
        return EnableResult(paired, granted, applied,
          if (applied) "Dual Wi-Fi enabled: the car hotspot will now land on a secondary interface while home Wi-Fi stays default."
          else "Overlay command ran but verification did not see the value true. See the boot log.")
      } finally {
        try { manager.close() } catch (e: Exception) { /* best effort */ }
      }
    } catch (e: Exception) {
      Log.e(TAG, "runEnableDualWifi failed", e)
      return EnableResult(paired, granted, false, "Failed: ${e.message}")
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
        } catch (e: Exception) {
          Log.e(TAG, "loading persisted keys failed, regenerating", e)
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

    private fun persist() {
      keyFile.writeBytes(privateKey.encoded)
      pubKeyFile.writeBytes(publicKey.encoded)
      certFile.writeBytes(certificate.encoded)
    }

    private fun generateKeyPair(): KeyPair =
      KeyPairGenerator.getInstance("RSA").generateKeyPair()

    private fun generateSelfSignedCertificate(keyPair: KeyPair): X509Certificate {
      val issuer = X500Name("CN=KF32FPV")
      val serial = BigInteger.valueOf(System.currentTimeMillis())
      val dayMs = 24 * 60 * 60 * 1000L
      val notBefore = Date(System.currentTimeMillis() - dayMs)
      val notAfter = Date(System.currentTimeMillis() + 3650L * dayMs)
      val pubInfo = SubjectPublicKeyInfo.getInstance(keyPair.public.encoded)
      val builder = X509v3CertificateBuilder(issuer, serial, notBefore, notAfter, issuer, pubInfo)
      val signer = JcaContentSignerBuilder("SHA256withRSA").setProvider("BC").build(keyPair.private)
      val holder: X509CertificateHolder = builder.build(signer)
      return JcaX509CertificateConverter().setProvider("BC").getCertificate(holder)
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
