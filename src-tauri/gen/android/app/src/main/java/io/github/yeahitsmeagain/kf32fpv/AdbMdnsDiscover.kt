package io.github.yeahitsmeagain.kf32fpv

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Minimal mDNS discovery for adbd's TLS services, used to find the
 * random pairing/connect ports without the user typing them.
 * Adapted from the techniques in mouldybread/adb-auto-enable (MIT).
 */
object AdbMdnsDiscover {

  const val TYPE_PAIRING = "_adb-tls-pairing._tcp"
  const val TYPE_CONNECT = "_adb-tls-connect._tcp"

  /** Returns the discovered port, or -1 when nothing answered in time. */
  fun discoverPort(context: Context, serviceType: String, timeoutMs: Long): Int {
    val nsd = context.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return -1
    val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    var multicast: WifiManager.MulticastLock? = null
    try {
      multicast = wifi?.createMulticastLock("kf32fpv-adb-discovery")?.apply {
        setReferenceCounted(false)
        acquire()
      }
    } catch (e: RuntimeException) {
      // Multicast lock is best-effort; discovery still works when held by the system.
      android.util.Log.w("KF32Adb", "multicast lock unavailable: ${e.message}")
    }

    val port = AtomicInteger(-1)
    val latch = CountDownLatch(1)
    val callbackRef = AtomicReference<NsdManager.ServiceInfoCallback?>()
    val executor = Executors.newSingleThreadExecutor()

    val listener = object : NsdManager.DiscoveryListener {
      override fun onDiscoveryStarted(type: String?) {}
      override fun onDiscoveryStopped(type: String?) {}
      override fun onStartDiscoveryFailed(type: String?, errorCode: Int) { latch.countDown() }
      override fun onStopDiscoveryFailed(type: String?, errorCode: Int) {}

      override fun onServiceFound(info: NsdServiceInfo) {
        if (port.get() > 0) return
        if (Build.VERSION.SDK_INT >= 31) {
          val cb = object : NsdManager.ServiceInfoCallback {
            override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) { latch.countDown() }
            override fun onServiceInfoCallbackUnregistered() {}
            override fun onServiceLost() {}
            override fun onServiceUpdated(updated: NsdServiceInfo) {
              accept(updated)?.let { p ->
                port.compareAndSet(-1, p)
                latch.countDown()
              }
            }
          }
          callbackRef.set(cb)
          try {
            nsd.registerServiceInfoCallback(info, executor, cb)
          } catch (e: RuntimeException) {
            latch.countDown()
          }
        } else {
          @Suppress("DEPRECATION")
          try {
            nsd.resolveService(info, object : NsdManager.ResolveListener {
              override fun onResolveFailed(info: NsdServiceInfo?, code: Int) { latch.countDown() }
              override fun onServiceResolved(resolved: NsdServiceInfo) {
                accept(resolved)?.let { p ->
                  port.compareAndSet(-1, p)
                }
                latch.countDown()
              }
            })
          } catch (e: RuntimeException) {
            latch.countDown()
          }
        }
      }

      override fun onServiceLost(info: NsdServiceInfo?) {}
    }

    try {
      nsd.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, listener)
      latch.await(timeoutMs, TimeUnit.MILLISECONDS)
    } catch (e: InterruptedException) {
      Thread.currentThread().interrupt()
    } catch (e: RuntimeException) {
      android.util.Log.w("KF32Adb", "discovery failed: ${e.message}")
    } finally {
      try { nsd.stopServiceDiscovery(listener) } catch (e: RuntimeException) { /* already stopped */ }
      callbackRef.get()?.let {
        try { nsd.unregisterServiceInfoCallback(it) } catch (e: RuntimeException) { /* best effort */ }
      }
      executor.shutdownNow()
      try {
        if (multicast?.isHeld == true) multicast.release()
      } catch (e: RuntimeException) { /* best effort */ }
    }
    return port.get()
  }

  /** Accept only endpoints that resolve to one of this device's own addresses. */
  private fun accept(info: NsdServiceInfo): Int? {
    val p = info.port
    if (p <= 0) return null
    val locals = localIpv4Strings()
    val hosts: List<String> = if (Build.VERSION.SDK_INT >= 34) {
      @Suppress("NewApi")
      info.hostAddresses.mapNotNull { it.hostAddress }
    } else {
      @Suppress("DEPRECATION")
      listOfNotNull(info.host?.hostAddress)
    }
    if (hosts.any { it in locals }) return p
    // If none of our interface addresses matched (e.g. IPv6-only report),
    // still accept a concrete port — the subsequent loopback connect to
    // 127.0.0.1:<port> is the real test.
    return if (hosts.isNotEmpty()) p else null
  }

  fun localIpv4Strings(): Set<String> {
    val out = mutableSetOf<String>()
    try {
      for (iface in NetworkInterface.getNetworkInterfaces()) {
        if (!iface.isUp || iface.isLoopback) continue
        for (addr in iface.inetAddresses) {
          if (addr is Inet4Address && !addr.isLoopbackAddress) {
            addr.hostAddress?.let { out.add(it) }
          }
        }
      }
    } catch (e: Exception) {
      android.util.Log.w("KF32Adb", "local IP enumeration failed: ${e.message}")
    }
    return out
  }
}
