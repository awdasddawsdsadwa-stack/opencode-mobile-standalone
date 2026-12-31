package expo.modules.standaloneruntime

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.system.Os
import java.io.File
import org.json.JSONObject
import java.util.ArrayDeque
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/** Keeps `opencode serve` running on 127.0.0.1 as a foreground service. */
class OpenCodeServerService : Service() {

  companion object {
    const val ACTION_START = "expo.modules.standaloneruntime.START"
    const val ACTION_STOP = "expo.modules.standaloneruntime.STOP"
    const val EXTRA_PORT = "port"
    const val EXTRA_WORKDIR = "workDir"
    const val EXTRA_PROXY = "proxyUrl"
    const val EXTRA_USE_ADB = "useAdbShell"
    const val EXTRA_SERVER_PASSWORD = "serverPassword"

    // Must stay in step with AdbShellBridgeServer.BRIDGE_PORT.
    private const val BRIDGE_MCP_URL = "http://127.0.0.1:4097/mcp"
    private const val PHONE_MCP_URL = "http://127.0.0.1:4097/phone"
    private const val ADB_HOME = "/data/local/tmp/opencode-home"
    private const val CHANNEL_ID = "opencode_local_server"
    private const val NOTIFICATION_ID = 40961
    private const val MAX_LOG_LINES = 500
    private const val MAX_RESTARTS = 5
    private const val RESTART_WINDOW_MS = 10 * 60_000L
    // Upper bound for one uninterrupted agent run with the screen off.
    private const val WAKE_LOCK_MS = 60 * 60_000L

    private val lock = Any()
    private val logs = ArrayDeque<String>(MAX_LOG_LINES)
    private val executor = Executors.newCachedThreadPool()

    @Volatile private var process: Process? = null
    @Volatile private var running = false
    @Volatile private var currentPort = 4096
    @Volatile private var currentWorkDir = ""
    @Volatile private var currentProxy: String? = null
    @Volatile private var currentPid: Int? = null
    @Volatile private var startedAt: Long? = null
    @Volatile private var lastError: String? = null
    @Volatile private var runningViaAdb = false
    @Volatile private var restarting = false
    private var wakeLock: PowerManager.WakeLock? = null
    // The service instance that launched the current server; see onDestroy.
    @Volatile private var owner: OpenCodeServerService? = null

    fun findBinary(context: Context): File? {
      val candidates = listOf(
        File(context.applicationInfo.nativeLibraryDir, "libopencode.so"),
        File(context.filesDir, "bin/opencode"),
      )
      return candidates.firstOrNull { it.exists() && (it.canExecute() || it.setExecutable(true, false)) && it.canExecute() }
    }

    fun homeDir(context: Context): File = File(context.filesDir, "home").apply { mkdirs() }
    fun configDir(context: Context): File = File(homeDir(context), ".config/opencode").apply { mkdirs() }

    fun defaultWorkDir(context: Context): String =
      File(context.filesDir, "workspace").apply { mkdirs() }.absolutePath

    private fun tokenFile(context: Context) = File(homeDir(context), ".bridge-token")

    fun bridgeToken(context: Context): String = AgentEnvironment.loadOrCreateToken(tokenFile(context))

    /** Environment for anything we launch in the app sandbox: server, terminal, one-off commands. */
    fun sandboxEnv(context: Context): Map<String, String> = AgentEnvironment.environment(
      home = homeDir(context),
      nativeLibDir = context.applicationInfo.nativeLibraryDir,
      tmp = File(context.cacheDir, "tmp").apply { mkdirs() },
      tokenFile = tokenFile(context),
    )

    fun appendLog(line: String) {
      synchronized(logs) {
        if (logs.size >= MAX_LOG_LINES) logs.removeFirst()
        logs.addLast(line)
      }
    }

    fun getLogs(limit: Int): List<String> =
      synchronized(logs) { logs.toList().takeLast(limit.coerceIn(1, MAX_LOG_LINES)) }

    fun getStatus(): Map<String, Any?> {
      val alive = running && if (runningViaAdb) AdbShellManager.isConnected() else process?.isAlive == true
      return mapOf(
        "running" to alive,
        "port" to currentPort,
        "pid" to if (alive) currentPid else null,
        "workDir" to currentWorkDir,
        "proxyUrl" to currentProxy,
        "url" to if (alive) "http://127.0.0.1:$currentPort" else null,
        "startedAt" to if (alive) startedAt else null,
        "viaDeviceShell" to runningViaAdb,
        "restarting" to restarting,
        "lastError" to lastError,
      )
    }

    /** A new start is on its way, so the last failure no longer describes it. */
    fun clearError() {
      lastError = null
    }

    fun stopServer(context: Context) {
      killServer()
      setAgentBusy(context, false)
      runCatching { context.stopService(Intent(context, OpenCodeServerService::class.java)) }
    }

    private fun killServer() {
      synchronized(lock) {
        val old = process
        // Cleared first, so the exit watcher treats this as intentional and doesn't restart it.
        process = null
        running = false
        currentPid = null
        startedAt = null
        if (runningViaAdb && AdbShellManager.isConnected()) {
          // The bracket keeps pkill from matching its own command line.
          runCatching { AdbShellManager.exec("pkill -f '[l]ibopencode.so serve'", 10) }
        }
        runningViaAdb = false
        if (old != null) {
          old.destroy()
          // The port is only free once the process is gone.
          if (!old.waitFor(3, TimeUnit.SECONDS)) old.destroyForcibly().waitFor(2, TimeUnit.SECONDS)
        }
      }
    }

    /** Hold the CPU only while the agent works: with the screen off, Android would otherwise stall it. */
    @Synchronized
    fun setAgentBusy(context: Context, busy: Boolean) {
      if (busy) {
        val held = wakeLock ?: (context.applicationContext.getSystemService(Context.POWER_SERVICE) as PowerManager)
          .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "opencode:agent-run")
          .apply { setReferenceCounted(false) }
          .also { wakeLock = it }
        held.acquire(WAKE_LOCK_MS)
      } else {
        wakeLock?.let { if (it.isHeld) it.release() }
      }
    }
  }

  private data class Launch(
    val port: Int,
    val workDir: String,
    val proxyUrl: String?,
    val useAdb: Boolean,
    val password: String,
  )

  @Volatile private var destroyed = false
  private var watchdog: ScheduledExecutorService? = null
  private val restarts = ArrayDeque<Long>()

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    val port = intent?.getIntExtra(EXTRA_PORT, 4096) ?: 4096
    // Must happen for every start, including ones we are about to refuse.
    startInForeground(port)
    if (intent == null || intent.action == ACTION_STOP) {
      stopSelf()
      return START_NOT_STICKY
    }

    val bridgeToken = AgentEnvironment.loadOrCreateToken(tokenFile(this))
    AdbShellManager.init(this, bridgeToken)
    val app = applicationContext
    AdbShellBridgeServer.onAlert = { AgentAlerts.post(app, it) }
    // Both talk to the helper over a socket, which Android forbids on the main thread.
    executor.execute {
      AdbShellBridgeServer.start(bridgeToken)
      AdbShellManager.startHelper()
    }
    keepBridgeUp(bridgeToken)

    val password = intent.getStringExtra(EXTRA_SERVER_PASSWORD)?.takeIf { it.isNotBlank() }
    if (password == null) {
      // Any app on the phone can reach this port; never open it unprotected.
      lastError = "Refusing to start the server without a password"
      appendLog("[error] $lastError")
      stopSelf()
      return START_NOT_STICKY
    }
    val launch = Launch(
      port = port,
      workDir = intent.getStringExtra(EXTRA_WORKDIR)?.takeIf { it.isNotBlank() } ?: defaultWorkDir(this),
      proxyUrl = intent.getStringExtra(EXTRA_PROXY)?.takeIf { it.isNotBlank() },
      useAdb = intent.getBooleanExtra(EXTRA_USE_ADB, false),
      password = password,
    )
    // The assistant panel starts the engine by itself when the app isn't running.
    AssistantConfig.update(this) {
      it.put("port", port).put("password", password).put("workDir", launch.workDir).put("proxy", launch.proxyUrl.orEmpty()).put("useAdb", launch.useAdb)
    }
    executor.execute { start(launch) }
    // Redeliver, not sticky: a sticky restart arrives without the password and settings.
    return START_REDELIVER_INTENT
  }

  /** If the helper goes away (it ends when the phone restarts, or is killed), serve the tools from here again. */
  private fun keepBridgeUp(bridgeToken: String) {
    if (watchdog != null) return
    watchdog = Executors.newSingleThreadScheduledExecutor().apply {
      scheduleWithFixedDelay({ runCatching { AdbShellBridgeServer.start(bridgeToken) } }, 30, 30, TimeUnit.SECONDS)
      // A helper that restarted no longer knows where the engine is.
      scheduleWithFixedDelay({ runCatching { followEngine() } }, 5, 20, TimeUnit.SECONDS)
      scheduleWithFixedDelay({ runCatching { reconnectMcps() } }, 15, 10, TimeUnit.SECONDS)
    }
  }

  private var mcpClient: Pair<String, AssistantClient>? = null

  /** Another app's MCP server is only there while that app is open, and the engine gives up on it after one try. */
  private fun reconnectMcps() {
    val config = AssistantConfig.read(this)
    val password = config.optString("password")
    if (!running || password.isEmpty()) return
    val file = File(configDir(this), "opencode.json")
    val local = AgentEnvironment.localMcps(if (file.isFile) file.readText() else null) - "android_device" - "phone"
    if (local.isEmpty()) return
    val directory = config.optString("directory")
    val key = "${config.optInt("port", 4096)} $password $directory"
    val client = mcpClient?.takeIf { it.first == key }?.second ?: AssistantClient("http://127.0.0.1:${config.optInt("port", 4096)}", password, directory).also { mcpClient = key to it }
    if (client.ready()) client.reconnectMcps { it in local }
  }

  private val watcher = AgentWatcher { AgentAlerts.post(this, it) }

  /** The helper reports what the agent does, since Android may pause this app. Without one, do it from here. */
  private fun followEngine() {
    val config = AssistantConfig.read(this)
    val password = config.optString("password")
    if (!running || password.isEmpty()) return
    val port = config.optInt("port", 4096)
    val told = Assistant.control(this, JSONObject().put("engine", JSONObject().put("port", port).put("password", password)).put("set", AssistantConfig.controlSettings(config)))
    if (told == null || ShellHelper.ping(bridgeToken(this)) == null) watcher.watch(port, password)
  }

  private fun startInForeground(port: Int) {
    ensureNotificationChannel()
    val notification = buildNotification(port)
    when {
      // dataSync services are killed after 6 hours a day on Android 15+.
      Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE ->
        startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
      Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ->
        startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
      else -> startForeground(NOTIFICATION_ID, notification)
    }
  }

  /** Bring the agent's home directory up to date. Only our own files and marked blocks are touched. */
  private fun prepareHome(workDir: File) {
    val home = homeDir(this)
    val config = configDir(this)
    val bin = File(home, ".local/bin").apply { mkdirs() }
    listOf(".local/share", ".local/state", ".cache").forEach { File(home, it).mkdirs() }
    File(home, ".shinit").writeText(AgentEnvironment.shinit(bin.absolutePath))

    // Links, not copies: Android refuses to execute files from app data, but
    // follows a link into the native library directory.
    link("${applicationInfo.nativeLibraryDir}/libadbsh.so", File(bin, "adbsh"))
    link("${applicationInfo.nativeLibraryDir}/libopencode.so", File(bin, "opencode"))
    val sdcard = File(home, "sdcard")
    if (!sdcard.exists()) link("/sdcard", sdcard)

    val phoneControl = AssistantConfig.phoneControl(this)
    val phoneAgent = File(config, "agents/${AssistantClient.AGENT}.md")
    if (!phoneControl) phoneAgent.delete() else if (!phoneAgent.isFile || phoneAgent.readText() != AgentEnvironment.phoneAgent()) AgentEnvironment.writeAtomic(phoneAgent, AgentEnvironment.phoneAgent())

    val configFile = File(config, "opencode.json")
    val existing = if (configFile.exists()) configFile.readText() else null
    when (val merged = AgentEnvironment.mergeConfig(existing, BRIDGE_MCP_URL, bridgeToken(this), if (phoneControl) PHONE_MCP_URL else null)) {
      is AgentEnvironment.ConfigResult.Write -> AgentEnvironment.writeAtomic(configFile, merged.content)
      is AgentEnvironment.ConfigResult.Invalid ->
        appendLog("[warn] opencode.json could not be read (${merged.reason}). It was left alone; device tools stay off until it is fixed.")
      AgentEnvironment.ConfigResult.Unchanged -> Unit
    }

    val agents = File(config, "AGENTS.md")
    val before = if (agents.exists()) agents.readText() else ""
    val after = AgentEnvironment.upsertManagedBlock(
      before,
      AgentEnvironment.instructions(
        AgentEnvironment.Paths(home.absolutePath, workDir.absolutePath, Workspaces.isShared(workDir), phoneControl),
      ),
    )
    if (after != before) AgentEnvironment.writeAtomic(agents, after)

    // Older builds wrote the same text into the project. Remove it only if nobody has edited it since.
    val projectAgents = File(workDir, "AGENTS.md")
    if (projectAgents.isFile && runCatching { AgentEnvironment.isLegacyGenerated(projectAgents.readText()) }.getOrDefault(false)) {
      projectAgents.delete()
    }
    File(config, "skills/android-device-shell/SKILL.md").takeIf { it.isFile }?.parentFile?.deleteRecursively()
    val skill = File(config, "skills/android-device/SKILL.md")
    if (!skill.isFile || skill.readText() != AgentEnvironment.skill()) AgentEnvironment.writeAtomic(skill, AgentEnvironment.skill())
  }

  private fun link(target: String, at: File) {
    runCatching {
      val current = runCatching { Os.readlink(at.path) }.getOrNull()
      if (current == target) return
      if (current != null || at.exists()) at.delete()
      Os.symlink(target, at.path)
    }.onFailure { appendLog("[warn] Could not link ${at.name}: ${it.message}") }
  }

  private fun start(launch: Launch) {
    killServer()
    synchronized(lock) {
      if (destroyed) return
      owner = this
      lastError = null
      val binary = findBinary(this)
      if (binary == null) {
        fail("The opencode engine is missing from this build (no libopencode.so in ${applicationInfo.nativeLibraryDir})")
        return
      }
      val workDir = File(launch.workDir)
      if (!workDir.isDirectory && !workDir.mkdirs()) {
        fail("Can't open the workspace ${launch.workDir}. Allow file access, or choose another workspace.")
        return
      }
      runCatching { prepareHome(workDir) }.onFailure { appendLog("[warn] Preparing the agent environment failed: ${it.message}") }

      currentPort = launch.port
      currentWorkDir = launch.workDir
      currentProxy = launch.proxyUrl

      if (launch.useAdb) {
        val problem = startViaDeviceShell(launch, binary)
        if (problem == null) return
        lastError = "Device-shell mode failed, running in the app sandbox instead: $problem"
        appendLog("[warn] $lastError")
      }
      startLocal(launch, binary, workDir)
    }
  }

  private fun fail(message: String) {
    lastError = message
    running = false
    appendLog("[error] $message")
    stopSelf()
  }

  private fun startLocal(launch: Launch, binary: File, workDir: File) {
    try {
      val pb = ProcessBuilder(binary.absolutePath, "serve", "--hostname", "127.0.0.1", "--port", launch.port.toString())
        .directory(workDir)
        .redirectErrorStream(true)
      val env = pb.environment()
      env.putAll(sandboxEnv(this))
      env["TERM"] = "xterm-256color"
      env["OPENCODE_SERVER_USERNAME"] = "opencode"
      env["OPENCODE_SERVER_PASSWORD"] = launch.password
      launch.proxyUrl?.let { proxy ->
        listOf("HTTP_PROXY", "HTTPS_PROXY", "http_proxy", "https_proxy").forEach { env[it] = proxy }
        // Without this the server would send its own loopback calls (MCP) to the proxy.
        env["NO_PROXY"] = "127.0.0.1,localhost"
        env["no_proxy"] = "127.0.0.1,localhost"
      }
      val proc = pb.start()
      process = proc
      running = true
      startedAt = System.currentTimeMillis()
      currentPid = runCatching {
        proc.javaClass.getDeclaredField("pid").apply { isAccessible = true }.getInt(proc)
      }.getOrNull()
      appendLog("[local] opencode serve starting on 127.0.0.1:${launch.port} in ${launch.workDir}")
      executor.execute { watch(proc, launch) }
    } catch (t: Throwable) {
      fail("Could not start opencode: ${t.message ?: t.javaClass.simpleName}")
    }
  }

  private fun watch(proc: Process, launch: Launch) {
    runCatching { proc.inputStream.bufferedReader().forEachLine { appendLog(it) } }
    val code = runCatching { proc.waitFor() }.getOrNull()
    // process is no longer ours when it was stopped or replaced on purpose.
    if (process !== proc) return
    running = false
    currentPid = null
    lastError = "opencode stopped unexpectedly (code $code)"
    appendLog("[error] $lastError")
    val now = System.currentTimeMillis()
    synchronized(restarts) {
      while (restarts.isNotEmpty() && now - restarts.first() > RESTART_WINDOW_MS) restarts.removeFirst()
      if (restarts.size >= MAX_RESTARTS) {
        fail("opencode keeps stopping (code $code). See the log in Settings > On-device engine.")
        return
      }
      restarts.addLast(now)
    }
    restarting = true
    Thread.sleep(1000L shl (restarts.size - 1).coerceAtMost(4))
    restarting = false
    if (!destroyed && process === proc) {
      appendLog("[local] Restarting (${restarts.size}/$MAX_RESTARTS)")
      start(launch)
    }
  }

  /** Runs the server as uid 2000. Returns why it can't, or null once it is up. */
  private fun startViaDeviceShell(launch: Launch, binary: File): String? {
    if (!AdbShellManager.ensureConnected()) return "phone access is not connected"
    val q = DeviceTools.Companion::quote
    return try {
      // uid 2000 can't enter the app's private folders, so it needs its own home and a shared workspace.
      val check = AdbShellManager.exec(
        "umask 077; mkdir -p $ADB_HOME/.config/opencode && [ -x ${q(binary.absolutePath)} ] && [ -w ${q(launch.workDir)} ]", 10,
      )
      if (check.exitCode != 0) return "the device shell can't use the workspace ${launch.workDir}; choose one on shared storage"
      listOf("opencode.json", "AGENTS.md").forEach { name ->
        File(configDir(this), name).takeIf { it.isFile }?.let {
          AdbShellManager.push(it.readBytes(), "$ADB_HOME/.config/opencode/$name")
        }
      }
      val env = buildString {
        append("HOME=$ADB_HOME XDG_CONFIG_HOME=$ADB_HOME/.config XDG_DATA_HOME=$ADB_HOME/.local/share ")
        append("TMPDIR=/data/local/tmp PAGER=cat GIT_PAGER=cat GIT_TERMINAL_PROMPT=0 ")
        append("PATH=/data/local/tmp/re-tools/bin:\$PATH ")
        append("OPENCODE_SERVER_USERNAME=opencode OPENCODE_SERVER_PASSWORD=${q(launch.password)} ")
        launch.proxyUrl?.let { append("HTTP_PROXY=${q(it)} HTTPS_PROXY=${q(it)} http_proxy=${q(it)} https_proxy=${q(it)} NO_PROXY=127.0.0.1,localhost no_proxy=127.0.0.1,localhost ") }
      }
      val res = AdbShellManager.exec(
        "chmod 600 $ADB_HOME/.config/opencode/*; cd ${q(launch.workDir)} || exit 1; umask 077; " +
          "$env nohup ${q(binary.absolutePath)} serve --hostname 127.0.0.1 --port ${launch.port} " +
          ">$ADB_HOME/serve.log 2>&1 </dev/null & P=\$!; sleep 2; kill -0 \$P && echo \$P || { tail -n 5 $ADB_HOME/serve.log; exit 1; }",
        20,
      )
      val pid = res.stdout.trim().lines().lastOrNull()?.toIntOrNull()
      if (res.exitCode != 0 || pid == null) return DeviceTools.formatResult(res).trim().ifEmpty { "it exited right away" }
      runningViaAdb = true
      running = true
      currentPid = pid
      startedAt = System.currentTimeMillis()
      appendLog("[device-shell] opencode serve running on 127.0.0.1:${launch.port} (pid $pid, uid 2000)")
      null
    } catch (t: Throwable) {
      t.message ?: t.javaClass.simpleName
    }
  }

  override fun onDestroy() {
    super.onDestroy()
    destroyed = true
    watchdog?.shutdownNow()
    AdbShellBridgeServer.stop()
    setAgentBusy(this, false)
    // Waits for the process to exit, so keep it off the main thread. By the
    // time it runs, a restart may have started a new server we must not kill.
    executor.execute { if (owner === this) killServer() }
  }

  /** Android 15+ calls this when a time-limited service runs out; not stopping here crashes the app. */
  override fun onTimeout(startId: Int, fgsType: Int) {
    appendLog("[warn] Android stopped the background server (time limit). Open the app to start it again.")
    stopSelf()
  }

  private fun ensureNotificationChannel() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
    val channel = NotificationChannel(CHANNEL_ID, "On-device engine", NotificationManager.IMPORTANCE_LOW)
    channel.setShowBadge(false)
    getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
  }

  private fun buildNotification(port: Int): Notification {
    val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      Notification.Builder(this, CHANNEL_ID)
    } else {
      @Suppress("DEPRECATION")
      Notification.Builder(this)
    }
    val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    packageManager.getLaunchIntentForPackage(packageName)?.let {
      builder.setContentIntent(PendingIntent.getActivity(this, 0, it, flags))
    }
    val stop = PendingIntent.getService(this, 1, Intent(this, OpenCodeServerService::class.java).setAction(ACTION_STOP), flags)
    @Suppress("DEPRECATION")
    builder.addAction(Notification.Action.Builder(0, "Stop", stop).build())
    return builder
      .setContentTitle("OpenCode is running on this phone")
      .setContentText("Tap to open. Port $port, this device only.")
      .setSmallIcon(R.drawable.oc_app)
      .setOngoing(true)
      .setShowWhen(false)
      .build()
  }
}
