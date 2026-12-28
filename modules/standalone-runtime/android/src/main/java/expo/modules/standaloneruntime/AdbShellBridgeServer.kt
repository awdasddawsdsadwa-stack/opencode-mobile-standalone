package expo.modules.standaloneruntime

import android.util.Log
import org.json.JSONObject
import java.io.BufferedInputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors

/**
 * Loopback server that gives the on-device agent the uid-2000 shell: an MCP
 * endpoint (`/mcp`) and a plain one for scripts (`/exec-raw`, used by
 * `adbsh`). Every request must carry the per-install token; see BridgeHttp.
 */
object AdbShellBridgeServer {
  const val BRIDGE_PORT = 4097
  private const val TAG = "DeviceBridge"

  @Volatile private var serverSocket: ServerSocket? = null
  @Volatile private var token: String = ""
  private val pool = Executors.newCachedThreadPool()
  private val tools = DeviceTools(AdbShellManager)

  @Synchronized
  fun start(bridgeToken: String) {
    token = bridgeToken
    if (serverSocket?.isClosed == false) return
    val ss = try {
      ServerSocket().apply {
        // Without this a quick stop/start fails on sockets still in TIME_WAIT.
        reuseAddress = true
        bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), BRIDGE_PORT), 32)
      }
    } catch (t: Throwable) {
      OpenCodeServerService.appendLog("[bridge] Could not listen on $BRIDGE_PORT: ${t.message}. Device tools are unavailable.")
      return
    }
    serverSocket = ss
    pool.execute {
      while (!ss.isClosed) {
        val client = try { ss.accept() } catch (_: Throwable) { break }
        pool.execute {
          try {
            serve(client)
          } catch (t: Throwable) {
            Log.w(TAG, "request failed: ${t.message}")
          }
        }
      }
    }
  }

  @Synchronized
  fun stop() {
    runCatching { serverSocket?.close() }
    serverSocket = null
  }

  private fun serve(socket: Socket) = socket.use { s ->
    s.tcpNoDelay = true
    s.soTimeout = 30_000
    val out = s.getOutputStream()
    val req = try {
      BridgeHttp.read(BufferedInputStream(s.getInputStream())) ?: return@use
    } catch (e: BridgeHttp.BadRequest) {
      BridgeHttp.write(out, e.status, "text/plain; charset=utf-8", "${e.message}\n")
      return@use
    }
    BridgeHttp.reject(req, token, BRIDGE_PORT)?.let { (status, message) ->
      BridgeHttp.write(out, status, "application/json", JSONObject().put("error", message).toString())
      return@use
    }
    when (req.path) {
      "/mcp" -> {
        // GET would open a server-to-client stream, which these tools never use.
        val (status, body) = if (req.method == "POST") tools.handle(req.body) else 405 to ""
        BridgeHttp.write(out, status, "application/json", body)
      }
      "/status" -> BridgeHttp.write(out, 200, "application/json", JSONObject(AdbShellManager.getStatus()).toString())
      "/exec-raw" -> execRaw(req, out)
      else -> BridgeHttp.write(out, 404, "application/json", JSONObject().put("error", "Not found").toString())
    }
  }

  private fun execRaw(req: BridgeHttp.Request, out: java.io.OutputStream) {
    val type = "text/plain; charset=utf-8"
    if (req.method != "POST" || req.body.isBlank()) {
      BridgeHttp.write(out, 400, type, "Send the command as the POST body\n[exit:2]\n")
      return
    }
    if (!AdbShellManager.ensureConnected()) {
      BridgeHttp.write(out, 503, type, "Phone access is not connected. Pair it in Settings > Phone access.\n[exit:69]\n")
      return
    }
    val body = try {
      val res = AdbShellManager.exec(req.body, DeviceTools.MAX_TIMEOUT_SEC)
      val text = DeviceTools.formatResult(res)
      // The trailer carries the exit code back to `adbsh`.
      text + (if (text.isEmpty() || text.endsWith("\n")) "" else "\n") + "[exit:${res.exitCode}]\n"
    } catch (t: Throwable) {
      "Device shell error: ${t.message}\n[exit:1]\n"
    }
    BridgeHttp.write(out, 200, type, body)
  }
}
