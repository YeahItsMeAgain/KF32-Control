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
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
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
 * was accepted are harmless (first valid port wins, latch is idempotent).
 */
object AdbMdnsDiscover {

  private const val TAG = "KF32Adb"

  const val TYPE_PAIRING = "_adb-tls-pairing._tcp"
  const val TYPE_CONNECT = "_adb-tls-connect._tcp"

  /** Returns the discovered port, or -1 when nothing answered in time. */
  fun discoverPort(context: Context, serviceType: String, timeoutMs: Long): Int =
    discoverInternal(context, serviceType, timeoutMs, pollLoopback = false, baseline = emptySet(),
      shouldStop = { false })

  /**
   * Pairing discovery with a loopback-open-port fallback. Some ROMs do not
   * deliver our own adbd's _adb-tls-pairing mDNS record to the NsdManager
   * listener, but the dialog still opens a fresh ephemeral listener port;
   * polling open loopback ports against a baseline finds it even then.
   */
  fun discoverPairingPort(
    context: Context,
    timeoutMs: Long,
    baseline: Set<Int>,
    shouldStop: () -> Boolean,
  ): Int =
    discoverInternal(context, TYPE_PAIRING, timeoutMs, pollLoopback = true, baseline = baseline,
      shouldStop = shouldStop)

  /**
   * Snapshot of TCP listeners on 127.0.0.1 in Android's ephemeral range
   * (32768..60999), scanned in parallel so a poll finishes in a fraction of
   * a second. Closed loopback ports fail immediately; sockets that accept
   * are the candidates.
   */
  fun openLoopbackPorts(skip: Set<Int> = emptySet()): Set<Int> {
    val open = Collections.synchronizedSet(mutableSetOf<Int>())
    val workers = try {
      Runtime.getRuntime().availableProcessors().coerceIn(4, 16)
    } catch (t: Throwable) {
      8
    }
    val pool = Executors.newFixedThreadPool(workers)
    try {
      val done = CountDownLatch(workers)
      for (i in 0 until workers) {
        try {
          pool.execute {
            try {
              var p = LOOPBACK_SCAN_START + i
              while (p <= LOOPBACK_SCAN_END && !Thread.currentThread().isInterrupted) {
                if (p !in skip) {
                  try {
                    Socket().use { sock ->
                      sock.connect(InetSocketAddress("127.0.0.1", p), 25)
                      open.add(p)
                    }
                  } catch (t: Throwable) {
                    // closed — the common case on loopback (RST is immediate)
                  }
                }
                p += workers
              }
            } catch (t: Throwable) {
              Log.w(TAG, "loopback scan worker failed: ${t.javaClass.simpleName}: ${t.message}")
            } finally {
              done.countDown()
            }
          }
        } catch (t: Throwable) {
          done.countDown()
        }
      }
      done.await(6, TimeUnit.SECONDS)
    } catch (t: Throwable) {
      Log.w(TAG, "loopback port scan failed: ${t.javaClass.simpleName}: ${t.message}")
    } finally {
      try { pool.shutdownNow() } catch (t: Throwable) { /* best effort */ }
    }
    return synchronized(open) { open.toSet() }
  }

  private const val LOOPBACK_SCAN_START = 32768
  private const val LOOPBACK_SCAN_END = 60999

  private fun discoverInternal(
    context: Context,
    serviceType: String,
    timeoutMs: Long,
    pollLoopback: Boolean,
    baseline: Set<Int>,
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
    val callbacks = Collections.synchronizedList(mutableListOf<NsdManager.ServiceInfoCallback>())
    val executor = Executors.newSingleThreadExecutor()

    val listener = object : NsdManager.DiscoveryListener {
      override fun onDiscoveryStarted(type: String?) {}
      override fun onDiscoveryStopped(type: String?) {}
      override fun onStartDiscoveryFailed(type: String?, errorCode: Int) {
        Log.w(TAG, "NSD start discovery failed code=$errorCode type=$type")
        latch.countDown()
      }
      override fun onStopDiscoveryFailed(type: String?, errorCode: Int) {}

      override fun onServiceFound(info: NsdServiceInfo) {
        if (port.get() > 0) return
        if (Build.VERSION.SDK_INT >= 31) {
          val cb = object : NsdManager.ServiceInfoCallback {
            override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) {
              Log.w(TAG, "NSD service-info registration failed code=$errorCode")
            }
            override fun onServiceInfoCallbackUnregistered() {}
            override fun onServiceLost() {}
            override fun onServiceUpdated(updated: NsdServiceInfo) {
              accept(updated)?.let { p ->
                if (port.compareAndSet(-1, p)) latch.countDown()
              }
            }
          }
          callbacks.add(cb)
          try {
            nsd.registerServiceInfoCallback(info, executor, cb)
          } catch (t: Throwable) {
            // Keep searching: another matched service may still resolve, and a
            // failed registration must not abort the whole discovery.
            Log.w(TAG, "registerServiceInfoCallback failed: ${t.javaClass.simpleName}: ${t.message}")
          }
        } else {
          @Suppress("DEPRECATION")
          try {
            nsd.resolveService(info, object : NsdManager.ResolveListener {
              override fun onResolveFailed(info: NsdServiceInfo?, code: Int) {
                Log.w(TAG, "NSD resolve failed code=$code")
              }
              override fun onServiceResolved(resolved: NsdServiceInfo) {
                accept(resolved)?.let { p ->
                  if (port.compareAndSet(-1, p)) latch.countDown()
                }
              }
            })
          } catch (t: Throwable) {
            Log.w(TAG, "resolveService failed: ${t.javaClass.simpleName}: ${t.message}")
          }
        }
      }

      override fun onServiceLost(info: NsdServiceInfo?) {}
    }

    try {
      nsd.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, listener)
      val deadline = System.currentTimeMillis() + timeoutMs
      if (!pollLoopback) {
        latch.await(timeoutMs, TimeUnit.MILLISECONDS)
      } else {
        while (port.get() <= 0 && !shouldStop() && System.currentTimeMillis() < deadline) {
          val left = deadline - System.currentTimeMillis()
          if (left <= 0) break
          val waitMs = minOf(left, 1200L)
          val started = System.currentTimeMillis()
          val signaled = latch.await(waitMs, TimeUnit.MILLISECONDS)
          if (port.get() > 0 || shouldStop()) break
          // The latch only counts down on success or start failure. On a
          // start failure it stays at zero, so sleep out the remainder of
          // the slice instead of spinning the loopback scan back-to-back.
          if (signaled && port.get() <= 0) {
            val remaining = waitMs - (System.currentTimeMillis() - started)
            if (remaining > 0) {
              try {
                Thread.sleep(remaining)
              } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                break
              }
            }
            if (port.get() > 0 || shouldStop()) break
          }
          val fresh = try {
            openLoopbackPorts(baseline) - baseline
          } catch (t: Throwable) {
            Log.w(TAG, "loopback fallback scan failed: ${t.javaClass.simpleName}: ${t.message}")
            emptySet<Int>()
          }
          if (fresh.isNotEmpty()) {
            val p = fresh.minOrNull() ?: continue
            Log.i(TAG, "loopback fallback found new listener on port $p")
            if (port.compareAndSet(-1, p)) break
          }
        }
      }
    } catch (e: InterruptedException) {
      Thread.currentThread().interrupt()
    } catch (t: Throwable) {
      Log.w(TAG, "discovery failed: ${t.javaClass.simpleName}: ${t.message}")
    } finally {
      try { nsd.stopServiceDiscovery(listener) } catch (t: Throwable) { /* already stopped */ }
      synchronized(callbacks) {
        for (cb in callbacks) {
          try { nsd.unregisterServiceInfoCallback(cb) } catch (t: Throwable) { /* best effort */ }
        }
      }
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
