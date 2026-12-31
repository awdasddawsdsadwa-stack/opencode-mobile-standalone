package expo.modules.standaloneruntime

import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors

/**
 * The device bridge: MCP at `/mcp`, plain commands at `/exec-raw` (used by
 * `adbsh`). Runs in the shell helper when there is one, else in the app.
 * No Android APIs, so both share it and tests can run it.
 */
class BridgeServer(
  private val port: Int,
  private val token: String,
  private val shell: DeviceShell,
  private val info: () -> Map<String, Any?>,
  private val onShutdown: (() -> Unit)? = null,
  private val control: ControlState = ControlState(),
  /** Null in the app: only the helper may touch the screen. */
  private val screen: PhoneScreen? = null,
  ownPackage: String = "",
  showBar: () -> Unit = {},
  showRequest: () -> Unit = {},
  /** Where the engine is, for following what it does. */
  private val onEngine: (port: Int, password: String) -> Unit = { _, _ -> },
  private val thinking: QuickThinking? = null,
  /** News from Claude Code, for a notification. */
  private val onAlert: (Alert) -> Unit = {},
) {
  private val tools = DeviceTools(shell)
  private val phone = PhoneTools(screen, control, ownPackage, showBar, showRequest, thinking)
  private val pool = Executors.newCachedThreadPool()
  @Volatile private var socket: ServerSocket? = null

  /** Throws when the port is taken. */
  fun start() {
    val ss = ServerSocket()
    // Without this a quick stop/start fails on sockets still in TIME_WAIT.
    ss.reuseAddress = true
    try {
      ss.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 32)
    } catch (t: Throwable) {
      ss.close()
      throw t
    }
    socket = ss
    pool.execute {
      while (!ss.isClosed) {
        val client = try { ss.accept() } catch (_: Throwable) { break }
        // stop() can race with the last accept; that caller must go to whoever has the port next.
        if (ss.isClosed) runCatching { client.close() } else pool.execute { runCatching { serve(client) } }
      }
    }
  }

  fun stop() {
    runCatching { socket?.close() }
    socket = null
  }

  private fun serve(client: Socket) = client.use { s ->
    s.tcpNoDelay = true
    s.soTimeout = 30_000
    val out = s.getOutputStream()
    val req = try {
      BridgeHttp.read(BufferedInputStream(s.getInputStream())) ?: return@use
    } catch (e: BridgeHttp.BadRequest) {
      BridgeHttp.write(out, e.status, "text/plain; charset=utf-8", "${e.message}\n")
      return@use
    }
    BridgeHttp.reject(req, token, port)?.let { (status, message) ->
      BridgeHttp.write(out, status, "application/json", JSONObject().put("error", message).toString())
      return@use
    }
    when (req.path) {
      "/mcp", "/phone" -> {
        // GET would open a server-to-client stream, which these tools never use.
        val server = if (req.path == "/phone") phone else tools
        val (status, body) = if (req.method == "POST") control.calledBy(req.headers[AgentEnvironment.PROGRAM_HEADER.lowercase()], req.headers[AgentEnvironment.SEES_HEADER.lowercase()] == "1") { server.handle(req.body) } else 405 to ""
        BridgeHttp.write(out, status, "application/json", body)
      }
      AgentEnvironment.CLAUDE_EVENTS -> {
        // Answered first: Claude Code waits for it.
        BridgeHttp.write(out, 200, "application/json", "{}")
        val event = runCatching { JSONObject(req.body) }.getOrNull() ?: return@use
        if (AgentEnvironment.claudeEnded(event)) control.finished("claude-code")
        AgentEnvironment.claudeAlert(event)?.let(onAlert)
      }
      "/status" -> BridgeHttp.write(out, 200, "application/json", JSONObject(info()).toString())
      "/exec-raw" -> execRaw(req, out)
      "/control" -> BridgeHttp.write(out, 200, "application/json", steer(req.body).toString())
      "/calibrate" -> {
        val result = runCatching { phone.calibrate() }
        val body = result.fold(
          { JSONObject().put("tuning", it.toJson()).put("skipAnimations", control.skipsAnimations()) },
          { JSONObject().put("error", it.message ?: "It didn't work. Try again.") },
        )
        BridgeHttp.write(out, 200, "application/json", body.toString())
      }
      "/shutdown" -> {
        BridgeHttp.write(out, if (onShutdown == null) 404 else 200, "application/json", "{}")
        onShutdown?.invoke()
      }
      else -> BridgeHttp.write(out, 404, "application/json", JSONObject().put("error", "Not found").toString())
    }
  }

  /** The app's side of phone control: settings, the bar checking in, Stop, and answers. */
  private fun steer(body: String): JSONObject =
    // The app answers here too while there is no helper, but can't touch the screen.
    steered(body).put("helper", screen != null)

  private fun steered(body: String): JSONObject {
    val c = runCatching { JSONObject(body) }.getOrDefault(JSONObject())
    c.optJSONObject("set")?.let { control.configure(it) }
    c.optJSONObject("engine")?.let { onEngine(it.getInt("port"), it.getString("password")) }
    c.optJSONObject("chat")?.let { thinking?.expect(it) }
    when (c.optString("do")) {
      "stop" -> { control.stop(); thinking?.ended() }
      "resume" -> control.resume()
      "finish" -> { control.finish(); thinking?.ended() }
      "finished" -> control.finished(c.optString("program"))
      "pause" -> control.pause()
      "unpause" -> control.unpause()
    }
    c.optJSONObject("answer")?.let { control.answer(it.getInt("id"), it.getString("value")) }
    if (!c.has("bar")) return control.describe()
    val b = c.optJSONArray("bar")
    return control.barSeen(if (b == null) null else Box(b.getInt(0), b.getInt(1), b.getInt(2), b.getInt(3)))
  }

  private fun execRaw(req: BridgeHttp.Request, out: OutputStream) {
    val type = "text/plain; charset=utf-8"
    if (req.method != "POST" || req.body.isBlank()) {
      BridgeHttp.write(out, 400, type, "Send the command as the POST body\n[exit:2]\n")
      return
    }
    if (DeviceTools.injectsInput(req.body)) {
      BridgeHttp.write(out, 403, type, "${DeviceTools.USE_PHONE_CONTROL}\n[exit:77]\n")
      return
    }
    if (!shell.ensureConnected()) {
      BridgeHttp.write(out, 503, type, "Phone access is not connected. Turn it on in Settings > Phone access.\n[exit:69]\n")
      return
    }
    val timeout = (req.headers["x-timeout"]?.toIntOrNull() ?: DeviceTools.MAX_TIMEOUT_SEC).coerceIn(1, DeviceTools.MAX_TIMEOUT_SEC)
    val body = try {
      val res = shell.exec(req.body, timeout)
      val text = DeviceTools.formatResult(res)
      // The trailer carries the exit code back to `adbsh`.
      text + (if (text.isEmpty() || text.endsWith("\n")) "" else "\n") + "[exit:${res.exitCode}]\n"
    } catch (t: Throwable) {
      "Device shell error: ${t.message}\n[exit:1]\n"
    }
    BridgeHttp.write(out, 200, type, body)
  }
}
