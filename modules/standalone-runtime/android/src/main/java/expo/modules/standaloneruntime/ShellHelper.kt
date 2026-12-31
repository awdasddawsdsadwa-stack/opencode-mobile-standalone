package expo.modules.standaloneruntime

import org.json.JSONObject
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.system.exitProcess

/**
 * The phone tools as their own process, owned by Android's shell user.
 *
 * They used to run inside the app, reached over adb. Phones pause apps that
 * are not on screen (some makers pause even foreground services), and a paused
 * app accepts connections but never answers: every tool call timed out while
 * the user was in another app. This process does not belong to the app, so
 * pausing or killing the app doesn't touch it. It also runs commands directly,
 * so it keeps working when Wi-Fi or Wireless debugging goes away, until the
 * phone restarts or debugging is switched off.
 *
 * Started over adb with `app_process`, which runs [main] from our own APK.
 */
object ShellHelper {
  const val TOKEN_ENV = "OPENCODE_BRIDGE_TOKEN"
  const val LOG = "/data/local/tmp/opencode-helper.log"

  // --- The helper process ---

  @JvmStatic
  fun main(args: Array<String>) {
    val version = args.getOrElse(0) { "" }
    val packageName = args.getOrElse(1) { "" }
    val apk = args.getOrElse(2) { "" }
    val token = System.getenv(TOKEN_ENV).orEmpty()
    if (token.isEmpty()) {
      System.err.println("no token")
      exitProcess(2)
    }
    val shell = DirectShell()
    val screen = AndroidScreen(shell, packageName).apply { prepare() }
    // Left off by a helper that was killed in the middle of a task.
    Thread { runCatching { screen.animations(true) } }.start()
    lateinit var thinking: QuickThinking
    val watcher = AgentWatcher {
      if (it.kind == "completed" || it.kind == "errors") thinking.ended(it.session)
      shell.exec(AgentAlerts.command(packageName, it), 20)
    }
    thinking = QuickThinking(watcher::useModel)
    val server = BridgeServer(
      port = PORT,
      token = token,
      shell = shell,
      info = { mapOf("helper" to true, "version" to version, "uid" to shell.uid, "pid" to pid()) },
      onShutdown = { runCatching { screen.animations(true) }; exitProcess(0) },
      control = ControlState(File("/data/local/tmp/opencode-control.json")),
      screen = screen,
      ownPackage = packageName,
      showBar = { shell.exec("am startservice -n ${DeviceTools.quote("$packageName/${ControlBar::class.java.name}")}", 15) },
      showRequest = { shell.exec("am start -n ${DeviceTools.quote("$packageName/${PhoneRequestActivity::class.java.name}")}", 15) },
      onEngine = watcher::watch,
      thinking = thinking,
      onAlert = { shell.exec(AgentAlerts.command(packageName, it), 20) },
    )
    if (!takeOver(server, token)) {
      System.err.println("port $PORT is taken by something else")
      exitProcess(3)
    }
    println("helper $version listening on $PORT as ${shell.uid}")
    // An update moves the APK and an uninstall removes it. Follow the first, stop on the second.
    while (true) {
      Thread.sleep(30_000)
      if (apk.isEmpty() || File(apk).exists()) continue
      val next = shell.exec("pm path $packageName | head -n 1 | sed 's/^package://'", 20).stdout.trim()
      runCatching { screen.animations(true) }
      if (next.isNotEmpty() && File(next).exists()) {
        server.stop()
        shell.exec(launchCommand(next, packageName, token, "updated"), 20)
      }
      exitProcess(0)
    }
  }

  /**
   * Start [server], asking whoever has the port to step aside. Until this
   * moment the app (or an older helper) keeps serving, so there is no gap, and
   * it doesn't matter how long this process took to start.
   */
  fun takeOver(server: BridgeServer, token: String, timeoutMs: Long = 30_000): Boolean {
    val deadline = System.currentTimeMillis() + timeoutMs
    while (true) {
      if (runCatching { server.start() }.isSuccess) return true
      if (System.currentTimeMillis() > deadline) return false
      shutdown(token)
      Thread.sleep(150)
    }
  }

  private fun pid(): Int = runCatching { File("/proc/self").canonicalFile.name.toInt() }.getOrDefault(0)

  /** Runs commands in this process's own identity instead of over adb. */
  class DirectShell(private val sh: String = "/system/bin/sh", private val dir: File = File("/data/local/tmp")) : DeviceShell {
    val uid: String by lazy { LocalShell.run(sh, "id", dir, emptyMap(), 5).stdout.trim() }
    override fun ensureConnected() = true
    override fun status(): Map<String, Any?> = mapOf("uid" to uid, "lastError" to null)

    override fun exec(command: String, timeoutSec: Int): ShellResult =
      // `timeout` stops the command itself; the outer limit covers a child that holds the pipe open.
      LocalShell.run(sh, "timeout -k 2 $timeoutSec $sh -c ${DeviceTools.quote(command)}", dir, emptyMap(), timeoutSec + 3L, MAX_OUTPUT_BYTES)
        .let { if (it.exitCode == 137 || it.exitCode == 143) it.copy(exitCode = 124) else it }

    override fun push(bytes: ByteArray, remotePath: String) = File(remotePath).writeBytes(bytes)
  }

  // A screenshot arrives as base64 text, several MB on a large screen.
  private const val MAX_OUTPUT_BYTES = 24 * 1024 * 1024

  // --- Used by the app ---

  const val PORT = AdbShellBridgeServer.BRIDGE_PORT

  /**
   * Start in its own session, so closing the adb connection doesn't end it. It
   * stays in the debug service's process group, which only the system may
   * leave, so it does end if Android stops that service.
   */
  fun launchCommand(apk: String, packageName: String, token: String, version: String): String {
    val q = DeviceTools.Companion::quote
    val run = "exec app_process /system/bin --nice-name=opencode_helper ${ShellHelper::class.java.name} ${q(version)} ${q(packageName)} ${q(apk)}"
    return "$TOKEN_ENV=${q(token)} CLASSPATH=${q(apk)} setsid sh -c ${q(run)} </dev/null >$LOG 2>&1 &"
  }

  /** The running helper's details, or null when there is none that knows our token. */
  fun ping(token: String): JSONObject? = runCatching {
    val (status, body) = call(token, "/status", "", 1_500)
    if (status == 200) JSONObject(body).takeIf { it.optBoolean("helper") } else null
  }.getOrNull()

  fun shutdown(token: String) {
    runCatching { call(token, "/shutdown", "", 1_500) }
  }

  /** Settings, Stop and answers for phone control, and its current state. Null when the helper is not running. */
  fun control(token: String, request: JSONObject): JSONObject? = runCatching {
    val (status, body) = call(token, "/control", request.toString(), 3_000)
    if (status == 200) JSONObject(body) else null
  }.getOrNull()

  /** Measures the phone, which takes the screen for some seconds. Null when the helper is not running. */
  fun calibrate(token: String): JSONObject? = runCatching {
    val (status, body) = call(token, "/calibrate", "{}", 120_000)
    if (status == 200) JSONObject(body) else null
  }.getOrNull()

  fun exec(token: String, command: String, timeoutSec: Int): ShellResult {
    val (_, body) = call(token, "/exec-raw", command, (timeoutSec + 10) * 1000, "X-Timeout: $timeoutSec\r\n")
    val at = body.lastIndexOf("[exit:")
    if (at < 0) throw IllegalStateException(body.trim().ifEmpty { "The shell helper did not answer" })
    val code = body.substring(at + 6).substringBefore(']').toIntOrNull() ?: 1
    return ShellResult(code, body.substring(0, at), "")
  }

  fun writeText(token: String, path: String, text: String) {
    val args = JSONObject().put("path", path).put("content", text)
    val request = JSONObject().put("jsonrpc", "2.0").put("id", 1).put("method", "tools/call")
      .put("params", JSONObject().put("name", "device_write_file").put("arguments", args))
    val (_, body) = call(token, "/mcp", request.toString(), 30_000)
    val result = JSONObject(body).getJSONObject("result")
    check(!result.optBoolean("isError")) { result.getJSONArray("content").getJSONObject(0).optString("text") }
  }

  private fun call(token: String, path: String, body: String, timeoutMs: Int, extraHeaders: String = ""): Pair<Int, String> =
    Socket().use { s ->
      s.connect(InetSocketAddress("127.0.0.1", PORT), 1_000)
      s.soTimeout = timeoutMs
      val bytes = body.toByteArray(Charsets.UTF_8)
      s.getOutputStream().apply {
        write(
          ("POST $path HTTP/1.1\r\nHost: 127.0.0.1:$PORT\r\nAuthorization: Bearer $token\r\n" +
            "Content-Type: text/plain\r\n${extraHeaders}Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n").toByteArray(),
        )
        write(bytes)
        flush()
      }
      val raw = s.getInputStream().readBytes().toString(Charsets.UTF_8)
      val status = raw.substringAfter(' ', "").substringBefore(' ').toIntOrNull() ?: 0
      status to raw.substringAfter("\r\n\r\n", "")
    }
}
