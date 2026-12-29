package expo.modules.standaloneruntime

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.provider.Settings
import com.flyfishxu.kadb.Kadb
import com.flyfishxu.kadb.shell.AdbShellStream
import com.flyfishxu.kadb.cert.KadbCert
import org.json.JSONObject
import java.io.File
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

object AdbShellManager : DeviceShell {
  private const val SERVICE_PAIR = "_adb-tls-pairing._tcp."
  private const val SERVICE_CONNECT = "_adb-tls-connect._tcp."

  @Volatile private var appContext: Context? = null
  @Volatile private var nsdManager: NsdManager? = null
  @Volatile private var discoveryRunning = false
  @Volatile private var notificationPairingActive = false
  @Volatile private var pairListener: NsdManager.DiscoveryListener? = null
  @Volatile private var connectListener: NsdManager.DiscoveryListener? = null

  private val pairEndpoints = ConcurrentHashMap<String, Map<String, Any>>()
  private val connectEndpoints = ConcurrentHashMap<String, Map<String, Any>>()

  @Volatile private var kadb: Kadb? = null
  @Volatile private var connectedHost: String? = null
  @Volatile private var connectedPort: Int? = null
  @Volatile private var lastHost: String? = null
  @Volatile private var lastPort: Int? = null
  @Volatile private var cachedUid: String? = null
  @Volatile private var lastError: String? = null

  private val lock = Any()
  private val execPool = Executors.newCachedThreadPool()
  private val reconnectLock = Any()
  @Volatile private var lastLookupAt = 0L
  private const val LOOKUP_TIMEOUT_MS = 4_000L
  private const val LOOKUP_COOLDOWN_MS = 15_000L

  fun ensureCertLoaded(context: Context) {
    synchronized(lock) {
      val dir = File(context.applicationContext.filesDir, "adb_keys").apply { mkdirs() }
      val certFile = File(dir, "adb_cert.pem")
      val keyFile = File(dir, "adb_key.pem")
      if (certFile.exists() && keyFile.exists()) {
        val loaded = runCatching {
          KadbCert.set(certFile.readBytes(), keyFile.readBytes())
          true
        }.getOrDefault(false)
        if (loaded) return
      }
      val (cert, key) = KadbCert.get()
      runCatching {
        certFile.writeBytes(cert)
        keyFile.writeBytes(key)
      }
    }
  }

  fun startDiscovery(context: Context, withNotification: Boolean = false): Boolean {
    appContext = context.applicationContext
    ensureCertLoaded(context)
    if (withNotification) {
      notificationPairingActive = true
    }
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
      lastError = "Wireless Debugging mDNS discovery requires Android 11+"
      return false
    }
    synchronized(lock) {
      if (discoveryRunning) {
        if (withNotification) {
          AdbPairingNotification.showPrompt(context.applicationContext)
        }
        return true
      }
      val mgr = context.applicationContext.getSystemService(NsdManager::class.java)
      nsdManager = mgr
      pairEndpoints.clear()
      connectEndpoints.clear()

      val pListener = createListener(mgr, pairEndpoints, "pair")
      val cListener = createListener(mgr, connectEndpoints, "connect")
      pairListener = pListener
      connectListener = cListener

      mgr.discoverServices(SERVICE_PAIR, NsdManager.PROTOCOL_DNS_SD, pListener)
      mgr.discoverServices(SERVICE_CONNECT, NsdManager.PROTOCOL_DNS_SD, cListener)
      discoveryRunning = true
      if (withNotification) {
        AdbPairingNotification.showPrompt(context.applicationContext)
      }
      return true
    }
  }

  private fun createListener(
    mgr: NsdManager,
    target: ConcurrentHashMap<String, Map<String, Any>>,
    type: String
  ): NsdManager.DiscoveryListener {
    return object : NsdManager.DiscoveryListener {
      override fun onDiscoveryStarted(regType: String) {}
      override fun onDiscoveryStopped(serviceType: String) {}
      override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
        runCatching { mgr.stopServiceDiscovery(this) }
      }
      override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
        runCatching { mgr.stopServiceDiscovery(this) }
      }
      override fun onServiceLost(serviceInfo: NsdServiceInfo) {
        target.remove(serviceInfo.serviceName)
      }
      @Suppress("DEPRECATION")
      override fun onServiceFound(serviceInfo: NsdServiceInfo) {
        mgr.resolveService(serviceInfo, object : NsdManager.ResolveListener {
          override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {}
          override fun onServiceResolved(info: NsdServiceInfo) {
            val host = info.host?.hostAddress ?: return
            if (info.port <= 0) return
            // mDNS also reports other phones on the same Wi-Fi; only this one is ours.
            if (!isOwnAddress(host)) return
            target[info.serviceName] = mapOf(
              "name" to info.serviceName,
              "host" to host,
              "port" to info.port,
              "type" to type
            )
            if (type == "pair" && notificationPairingActive) {
              appContext?.let { AdbPairingNotification.showPrompt(it) }
            }
          }
        })
      }
    }
  }

  private fun isOwnAddress(host: String): Boolean = runCatching {
    val address = InetAddress.getByName(host.substringBefore('%'))
    address.isLoopbackAddress || NetworkInterface.getByInetAddress(address) != null
  }.getOrDefault(false)

  /** Remember the app context and get phone access going again if the user had it on. */
  fun init(context: Context, bridgeToken: String? = null) {
    appContext = context.applicationContext
    if (bridgeToken != null) token = bridgeToken
    if (pairedMarker(context).exists() && !offMarker(context).exists()) execPool.execute { runCatching { ensureConnected() } }
  }

  private fun pairedMarker(context: Context) = File(context.applicationContext.filesDir, "adb_keys/paired")
  /** The user switched phone access off. Without this the next tool call would switch it back on. */
  private fun offMarker(context: Context) = File(context.applicationContext.filesDir, "adb_keys/off")
  private fun switchedOff() = appContext?.let { offMarker(it).exists() } == true

  // --- Shell helper ---

  @Volatile private var token: String? = null
  @Volatile private var helper: JSONObject? = null
  @Volatile private var helperCheckedAt = 0L
  private val launchLock = Any()

  /** The running helper, checked at most every two seconds. */
  private fun helper(maxAgeMs: Long = 2_000): JSONObject? {
    val key = token ?: return null
    if (System.currentTimeMillis() - helperCheckedAt > maxAgeMs) {
      helper = ShellHelper.ping(key)
      helperCheckedAt = System.currentTimeMillis()
    }
    return helper
  }

  /**
   * Move the phone tools into the helper, if adb is up and the helper is
   * missing or from an older version of the app. Falls back to serving them
   * from the app when it can't be started.
   */
  fun startHelper() {
    val ctx = appContext ?: return
    val key = token ?: return
    synchronized(launchLock) {
      val pkg = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
      val version = "${pkg.versionName}-${pkg.lastUpdateTime}"
      val running = helper(0)
      if (running?.optString("version") == version || !adbConnected()) return
      runCatching { adbExec(ShellHelper.launchCommand(ctx.applicationInfo.sourceDir, ctx.packageName, key, version), 15) }
        .onFailure { OpenCodeServerService.appendLog("[phone] Could not start the helper: ${it.message}") }
      // Starting a runtime takes a second on a fast phone and many on a slow one.
      val deadline = System.currentTimeMillis() + 60_000
      while (System.currentTimeMillis() < deadline) {
        if (helper(0)?.optString("version") == version) {
          OpenCodeServerService.appendLog("[phone] Tools run in their own process, so they keep working while you use other apps")
          allowBackground(ctx)
          return
        }
        Thread.sleep(500)
      }
      val why = runCatching { adbExec("tail -n 12 ${ShellHelper.LOG}", 10).let { DeviceTools.formatResult(it).trim() } }.getOrNull().orEmpty()
      OpenCodeServerService.appendLog("[phone] The helper did not start; tools stay inside the app, and phone control is unavailable. $why")
    }
  }

  /** Ask Android, as the shell user, not to restrict this app in the background. Affects only this app. */
  private fun allowBackground(ctx: Context) {
    val pkg = ctx.packageName
    runCatching {
      exec(
        "dumpsys deviceidle whitelist +$pkg; cmd appops set $pkg RUN_IN_BACKGROUND allow; " +
          "cmd appops set $pkg RUN_ANY_IN_BACKGROUND allow; am set-standby-bucket $pkg active",
        20,
      )
    }
  }

  fun enableUsbDebugging(): Map<String, Any?> {
    val res = exec("settings put global adb_enabled 1", 15)
    check(res.exitCode == 0) { DeviceTools.formatResult(res).ifBlank { "Android refused" } }
    return getStatus()
  }

  /** Switch phone access on again after [disconnect], if this phone is still paired. */
  fun turnOn(): Map<String, Any?> {
    appContext?.let { offMarker(it).delete() }
    lastLookupAt = 0
    ensureConnected()
    return getStatus()
  }

  fun stopDiscovery(): Boolean {
    synchronized(lock) {
      notificationPairingActive = false
      val mgr = nsdManager
      pairListener?.let { runCatching { mgr?.stopServiceDiscovery(it) } }
      connectListener?.let { runCatching { mgr?.stopServiceDiscovery(it) } }
      pairListener = null
      connectListener = null
      discoveryRunning = false
      return true
    }
  }

  fun getDiscoveryState(): Map<String, Any> {
    return mapOf(
      "running" to discoveryRunning,
      "pairDevices" to pairEndpoints.values.toList(),
      "connectDevices" to connectEndpoints.values.toList()
    )
  }

  suspend fun pair(host: String, port: Int, pairingCode: String): Boolean {
    appContext?.let { ensureCertLoaded(it) }
    return try {
      lastError = null
      Kadb.pair(host.trim(), port, pairingCode.trim())
      true
    } catch (t: Throwable) {
      lastError = t.message ?: t.javaClass.simpleName
      throw t
    }
  }

  fun connect(host: String, port: Int): Map<String, Any?> {
    appContext?.let { ensureCertLoaded(it) }
    synchronized(lock) {
      try {
        lastError = null
        kadb?.close()
        val client = Kadb.create(host.trim(), port)
        val idRes = client.shell("id")
        if (idRes.exitCode != 0 && idRes.output.isBlank()) {
          client.close()
          throw IllegalStateException("ADB shell handshake failed: ${idRes.errorOutput}")
        }
        kadb = client
        connectedHost = host.trim()
        connectedPort = port
        lastHost = connectedHost
        lastPort = connectedPort
        cachedUid = idRes.output.trim().ifBlank { "uid=2000(shell)" }
        appContext?.let { ctx ->
          runCatching { pairedMarker(ctx).createNewFile() }
          offMarker(ctx).delete()
        }
        execPool.execute { runCatching { startHelper() } }
      } catch (t: Throwable) {
        kadb = null
        connectedHost = null
        connectedPort = null
        cachedUid = null
        lastError = t.message ?: t.javaClass.simpleName
      }
      return getStatus()
    }
  }

  fun disconnect(): Boolean {
    appContext?.let { ctx -> runCatching { offMarker(ctx).apply { parentFile?.mkdirs() }.createNewFile() } }
    token?.let { key ->
      ShellHelper.shutdown(key)
      helper = null
      // The tools still need to answer, if only to say that phone access is off.
      execPool.execute { Thread.sleep(500); AdbShellBridgeServer.start(key) }
    }
    synchronized(lock) {
      runCatching { kadb?.close() }
      kadb = null
      connectedHost = null
      connectedPort = null
      cachedUid = null
      return true
    }
  }

  override fun ensureConnected(): Boolean = helper() != null || ensureAdb()

  /** A live adb connection, which only starting the helper and the phone terminal need. */
  private fun ensureAdb(): Boolean {
    if (adbConnected()) return true
    if (switchedOff()) {
      lastError = "Phone access is switched off in Settings."
      return false
    }
    synchronized(reconnectLock) {
      if (adbConnected()) return true
      val h = lastHost
      val p = lastPort
      if (h != null && p != null && connect(h, p)["connected"] == true) return true
      if (connectDiscovered()) return true
      // Wireless debugging picks a new port every time it is switched on, so
      // after a restart the only way back in is to look it up again.
      val ctx = appContext ?: return false
      if (!pairedMarker(ctx).exists() || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
      if (System.currentTimeMillis() - lastLookupAt < LOOKUP_COOLDOWN_MS) return false
      lastLookupAt = System.currentTimeMillis()
      val startedHere = !discoveryRunning
      if (startedHere) startDiscovery(ctx)
      try {
        val deadline = System.currentTimeMillis() + LOOKUP_TIMEOUT_MS
        while (System.currentTimeMillis() < deadline) {
          if (connectDiscovered()) return true
          Thread.sleep(150)
        }
      } finally {
        if (startedHere && !notificationPairingActive) stopDiscovery()
      }
      lastError = "Wireless debugging looks switched off. Turn it on in Developer options."
      return false
    }
  }

  private fun connectDiscovered(): Boolean {
    for (endpoint in connectEndpoints.values) {
      val host = endpoint["host"] as? String ?: continue
      val port = endpoint["port"] as? Int ?: continue
      if (connect(host, port)["connected"] == true) return true
    }
    return false
  }

  fun isConnected(): Boolean = helper() != null || adbConnected()

  private fun adbConnected(): Boolean {
    val client = kadb ?: return false
    return runCatching { client.connectionCheck() }.getOrDefault(false)
  }

  fun getStatus(): Map<String, Any?> {
    val running = helper()
    val adb = adbConnected()
    if (!adb && kadb != null) {
      synchronized(lock) {
        runCatching { kadb?.close() }
        kadb = null
        cachedUid = null
      }
    }
    return mapOf(
      "connected" to (adb || running != null),
      "host" to if (adb) connectedHost else null,
      "port" to if (adb) connectedPort else null,
      "uid" to (running?.optString("uid") ?: if (adb) cachedUid else null),
      // Tools survive the app being paused only when this is true.
      "background" to (running != null),
      // With USB debugging also on, Android keeps the debug service (and the helper) running when Wi-Fi drops.
      "usbDebugging" to (appContext?.let { Settings.Global.getInt(it.contentResolver, Settings.Global.ADB_ENABLED, 0) == 1 } == true),
      "paired" to (appContext?.let { pairedMarker(it).exists() } == true),
      "lastError" to if (adb || running != null) null else lastError
    )
  }

  fun openShellStream(): AdbShellStream {
    if (!ensureAdb()) {
      throw IllegalStateException("Phone access is not connected")
    }
    val client = kadb ?: throw IllegalStateException("Phone access is not connected")
    return client.openShell()
  }

  override fun status(): Map<String, Any?> = getStatus()

  /**
   * Runs [command] with a hard limit. `timeout` kills it on the phone, so a
   * stray `logcat` can't run forever; the future is the backstop for a
   * connection that died mid-command.
   */
  override fun exec(command: String, timeoutSec: Int): ShellResult {
    val key = token
    return if (key != null && helper() != null) ShellHelper.exec(key, command, timeoutSec) else adbExec(command, timeoutSec)
  }

  private fun adbExec(command: String, timeoutSec: Int): ShellResult {
    val client = kadb ?: throw IllegalStateException("Phone access is not connected")
    val wrapped = "timeout -k 2 $timeoutSec sh -c ${DeviceTools.quote(command)}"
    val started = System.nanoTime()
    val future = execPool.submit(Callable { client.shell(wrapped) })
    val res = try {
      future.get(timeoutSec + 10L, TimeUnit.SECONDS)
    } catch (t: TimeoutException) {
      future.cancel(true)
      return ShellResult(124, "", "The device shell stopped responding")
    } catch (t: java.util.concurrent.ExecutionException) {
      throw t.cause ?: t
    }
    val elapsed = TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - started)
    // toybox versions disagree on the exit status of a timed-out command.
    val killed = elapsed >= timeoutSec && res.exitCode in setOf(124, 137, 143)
    return ShellResult(if (killed) 124 else res.exitCode, res.output, res.errorOutput)
  }

  override fun push(bytes: ByteArray, remotePath: String) {
    val key = token
    if (key != null && helper() != null) {
      ShellHelper.writeText(key, remotePath, bytes.toString(Charsets.UTF_8))
      return
    }
    val client = kadb ?: throw IllegalStateException("Phone access is not connected")
    client.push(okio.Buffer().write(bytes), remotePath, 420 /* 0644 */, System.currentTimeMillis())
  }

  fun pushFile(localPath: String, remotePath: String): Boolean {
    val client = kadb ?: throw IllegalStateException("Phone access is not connected")
    client.push(File(localPath), remotePath)
    return true
  }

  fun pullFile(remotePath: String, localPath: String): Boolean {
    val client = kadb ?: throw IllegalStateException("Phone access is not connected")
    val outFile = File(localPath)
    outFile.parentFile?.mkdirs()
    client.pull(outFile, remotePath)
    return true
  }
}
