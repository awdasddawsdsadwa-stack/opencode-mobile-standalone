package expo.modules.standaloneruntime

/** The device bridge inside the app. Steps aside when a ShellHelper starts and asks for the port. */
object AdbShellBridgeServer {
  const val BRIDGE_PORT = 4097
  private var server: BridgeServer? = null
  @Volatile var onAlert: (Alert) -> Unit = {}

  @Synchronized
  fun start(token: String) {
    if (server != null || ShellHelper.ping(token) != null) return
    val next = BridgeServer(BRIDGE_PORT, token, AdbShellManager, { AdbShellManager.getStatus() }, onShutdown = ::stop, onAlert = { onAlert(it) })
    try {
      next.start()
      server = next
    } catch (t: Throwable) {
      OpenCodeServerService.appendLog("[bridge] Could not listen on $BRIDGE_PORT: ${t.message}. Phone tools are unavailable.")
    }
  }

  @Synchronized
  fun stop() {
    server?.stop()
    server = null
  }
}
