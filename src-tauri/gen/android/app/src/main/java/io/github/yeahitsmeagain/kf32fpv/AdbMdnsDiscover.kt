package io.github.yeahitsmeagain.kf32fpv

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.util.Log
import java.net.Inet6Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Minimal mDNS discovery for adbd's TLS services, used to find the
 * random pairing/connect ports without the user typing them.
 * Adapted from the techniques in mouldybread/adb-auto-enable (MIT).
 *
 * Never throws: NSD calls fail differently across OEMs (missing methods,
 * RejectedExecutionException after teardown, IllegalArgumentException from
 * double registration), and a failure here must surface as "no port found"
 * in the UI, not as a dead process. Late/duplicate callbacks after a result
 * was accepted are harmless (first valid port wins).
 */
object AdbMdnsDiscover {

  private const val TAG = "KF32Adb"

  const val TYPE_PAIRING = "_adb-tls-pairing._tcp"
  const val TYPE_CONNECT = "_adb-tls-connect._tcp"

  /** Returns the discovered port, or -1 when nothing answered in time. */
  fun discoverPort(context: Context, serviceType: String, timeoutMs: Long): Int =
    discoverInternal(context, serviceType, timeoutMs, verifyLoopback = false, shouldStop = { false })

  /**
   * Pairing discovery that only accepts a port actually reachable on
   * 127.0.0.1. A closed/stale mDNS record (e.g. from a previous pairing
   * dialog) is ignored so discovery keeps listening for the live dialog.
   */
  fun discoverPairingPort(
    context: Context,
    timeoutMs: Long,
    shouldStop: () -> Boolean = { false },
  ): Int =
    discoverInternal(context, TYPE_PAIRING, timeoutMs, verifyLoopback = true, shouldStop = shouldStop)

  /**
   * True when a TCP listener answers on 127.0.0.1:<port>. We connect and
   * close immediately; the pairing dialog's TLS server accepts multiple
   * connections and this is the same address the pairing client uses.
   */
  private fun isLoopbackPortOpen(port: Int): Boolean =
    try {
      Socket().use { sock ->
        sock.connect(InetSocketAddress("127.0.0.1", port), 300)
        true
      }
    } catch (t: Throwable) {
      false
    }

  private fun discoverInternal(
    context: Context,
    serviceType: String,
    timeoutMs: Long,
    verifyLoopback: Boolean,
    shouldStop: () -> Boolean,
  ): Int {
    val nsd = try {
      context.getSystemService(Context.NSD_SERVICE) as? NsdManager
    } catch (t: Throwable) {
      Log.w(TAG, "NsdManager unavailable: ${t.javaClass.simpleName}: ${t.message}")
      null
    } ?: return -1
    val wifi = try {
      context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    } catch (t: Throwable) {
      null
    }
    var multicast: WifiManager.MulticastLock? = null
    try {
      multicast = wifi?.createMulticastLock("kf32fpv-adb-discovery")?.apply {
        setReferenceCounted(false)
        acquire()
      }
    } catch (t: Throwable) {
      // Multicast lock is best-effort; discovery still works when held by the system.
      Log.w(TAG, "multicast lock unavailable: ${t.javaClass.simpleName}: ${t.message}")
    }

    val port = AtomicInteger(-1)
    val latch = CountDownLatch(1)
    val restartRequested = AtomicBoolean(false)
    val discoveryActive = AtomicBoolean(false)
    // Verification (TCP probe) runs here so NSD callback threads are never
    // blocked; resolveService also runs serialized because concurrent NSD
    // resolves fail with FAILED_ALREADY_ACTIVE on some Android versions.
    val executor = Executors.newSingleThreadExecutor()
    val resolveLock = Any()
    val resolveQueue = ArrayDeque<NsdServiceInfo>()
    var resolving = false

    fun requestRestart(reason: String) {
      if (port.get() > 0) return
      Log.w(TAG, "mDNS $serviceType: $reason; restarting discovery")
      restartRequested.set(true)
    }

    fun handleResolved(resolved: NsdServiceInfo) {
      if (port.get() > 0) return
      val p = accept(resolved) ?: run {
        requestRestart("resolved service was not this device")
        return
      }
      if (verifyLoopback && !isLoopbackPortOpen(p)) {
        requestRestart("127.0.0.1:$p refused connection (stale/closed service)")
        return
      }
      if (port.compareAndSet(-1, p)) latch.countDown()
    }

    lateinit var listener: NsdManager.DiscoveryListener

    lateinit var finishResolve: () -> Unit
    lateinit var resolveNext: (NsdServiceInfo) -> Unit
    finishResolve = {
      val next: NsdServiceInfo? = synchronized(resolveLock) {
        if (resolveQueue.isEmpty()) {
          resolving = false
          null
        } else {
          resolveQueue.removeFirst()
        }
      }
      if (next != null) resolveNext(next)
    }
    resolveNext = { info ->
      @Suppress("DEPRECATION")
      try {
        nsd.resolveService(info, object : NsdManager.ResolveListener {
          override fun onResolveFailed(failed: NsdServiceInfo?, code: Int) {
            Log.w(TAG, "NSD resolve failed code=$code")
            finishResolve()
            requestRestart("resolve failed code=$code")
          }

          override fun onServiceResolved(resolved: NsdServiceInfo) {
            finishResolve()
            executor.execute {
              try {
                handleResolved(resolved)
              } catch (t: Throwable) {
                Log.w(TAG, "resolved handling failed: ${t.javaClass.simpleName}: ${t.message}")
              }
            }
          }
        })
      } catch (t: Throwable) {
        Log.w(TAG, "resolveService failed: ${t.javaClass.simpleName}: ${t.message}")
        finishResolve()
        requestRestart("resolveService threw")
      }
    }

    fun enqueueResolve(info: NsdServiceInfo) {
      val start: Boolean
      synchronized(resolveLock) {
        if (resolving) {
          resolveQueue.addLast(info)
          start = false
        } else {
          resolving = true
          start = true
        }
      }
      if (start) resolveNext(info)
    }

    listener = object : NsdManager.DiscoveryListener {
      override fun onDiscoveryStarted(type: String?) {
        discoveryActive.set(true)
      }

      override fun onDiscoveryStopped(type: String?) {
        discoveryActive.set(false)
      }

      override fun onStartDiscoveryFailed(type: String?, errorCode: Int) {
        discoveryActive.set(false)
        Log.w(TAG, "NSD start discovery failed code=$errorCode type=$type")
        requestRestart("start discovery failed code=$errorCode")
      }

      override fun onStopDiscoveryFailed(type: String?, errorCode: Int) {
        discoveryActive.set(false)
        Log.w(TAG, "NSD stop discovery failed code=$errorCode type=$type")
      }

      override fun onServiceFound(info: NsdServiceInfo) {
        if (port.get() > 0) return
        enqueueResolve(info)
      }

      override fun onServiceLost(info: NsdServiceInfo?) {}
    }

    fun startDiscovery() {
      try {
        nsd.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, listener)
        discoveryActive.set(true)
      } catch (t: Throwable) {
        discoveryActive.set(false)
        Log.w(TAG, "discovery start failed: ${t.javaClass.simpleName}: ${t.message}")
        requestRestart("discovery start threw")
      }
    }

    try {
      startDiscovery()
      val deadline = System.currentTimeMillis() + timeoutMs
      var lastRestartAt = 0L
      while (port.get() <= 0 && !shouldStop()) {
        val left = deadline - System.currentTimeMillis()
        if (left <= 0) break
        if (latch.await(minOf(left, 100L), TimeUnit.MILLISECONDS)) break
        if (port.get() > 0) break
        if (restartRequested.getAndSet(false)) {
          val now = System.currentTimeMillis()
          if (now - lastRestartAt < 600L) {
            restartRequested.set(true)
          } else {
            lastRestartAt = now
            try {
              if (discoveryActive.get()) nsd.stopServiceDiscovery(listener)
            } catch (t: Throwable) { /* already stopped */ }
            discoveryActive.set(false)
            try {
              Thread.sleep(80)
            } catch (e: InterruptedException) {
              Thread.currentThread().interrupt()
              break
            }
            if (port.get() <= 0 && !shouldStop()) startDiscovery()
          }
        }
      }
    } catch (e: InterruptedException) {
      Thread.currentThread().interrupt()
    } catch (t: Throwable) {
      Log.w(TAG, "discovery failed: ${t.javaClass.simpleName}: ${t.message}")
    } finally {
      try { nsd.stopServiceDiscovery(listener) } catch (t: Throwable) { /* already stopped */ }
      try { executor.shutdownNow() } catch (t: Throwable) { /* best effort */ }
      try {
        if (multicast?.isHeld == true) multicast.release()
      } catch (t: Throwable) { /* best effort */ }
    }
    val found = port.get()
    if (found > 0) Log.i(TAG, "mDNS $serviceType -> port $found")
    else Log.w(TAG, "mDNS $serviceType -> nothing in ${timeoutMs}ms (wireless debugging on? dialog open?)")
    return found
  }

  /**
   * Accept only endpoints that resolve to one of this device's own addresses.
   * The previous "accept any concrete port" fallback let a neighbouring
   * phone's adbd win the race on shared Wi-Fi; its port then failed the
   * loopback connect while the real (later) service was never resolved.
   * Hosts are compared normalized (IPv6 zone ids stripped) and loopback
   * counts as ours (some ROMs advertise 127.0.0.1 for the device's own adbd).
   */
  private fun accept(info: NsdServiceInfo): Int? {
    val p = try {
      info.port
    } catch (t: Throwable) {
      return null
    }
    if (p <= 0) return null
    val hosts: List<String> = try {
      if (Build.VERSION.SDK_INT >= 34) {
        @Suppress("NewApi")
        info.hostAddresses.mapNotNull { it.hostAddress }
      } else {
        @Suppress("DEPRECATION")
        listOfNotNull(info.host?.hostAddress)
      }
    } catch (t: Throwable) {
      Log.w(TAG, "reading mDNS hosts failed: ${t.javaClass.simpleName}: ${t.message}")
      emptyList()
    }
    if (hosts.isEmpty()) {
      Log.w(TAG, "mDNS service port=$p resolved without any host address; ignoring")
      return null
    }
    val locals = localAddressStrings()
    val matched = hosts.any { normalize(it) in locals }
    if (matched || locals.isEmpty()) return p
    Log.w(TAG, "ignoring mDNS port $p: hosts=$hosts match none of local addresses $locals")
    return null
  }

  private fun normalize(address: String): String =
    address.trim().lowercase().substringBefore('%').trim('[', ']')

  fun localAddressStrings(): Set<String> {
    val out = mutableSetOf<String>()
    // adbd on some ROMs advertises a loopback address for its own service.
    out.add("127.0.0.1")
    out.add("::1")
    try {
      for (iface in NetworkInterface.getNetworkInterfaces()) {
        if (!iface.isUp || iface.isLoopback) continue
        for (addr in iface.inetAddresses) {
          // Include IPv6: on IPv6-preferring networks the mDNS answer carries
          // only v6 addresses, which an IPv4-only filter would never match.
          if (addr is Inet6Address || addr.hostAddress != null) {
            addr.hostAddress?.let { out.add(normalize(it)) }
          }
        }
      }
    } catch (t: Throwable) {
      Log.w(TAG, "local IP enumeration failed: ${t.javaClass.simpleName}: ${t.message}")
    }
    return out
  }
}
