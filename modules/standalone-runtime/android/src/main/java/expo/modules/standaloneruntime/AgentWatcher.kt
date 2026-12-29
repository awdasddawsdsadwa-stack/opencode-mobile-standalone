package expo.modules.standaloneruntime

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Base64

/** Something the user may want to hear about while they are in another app. */
data class Alert(val kind: String, val session: String, val text: String, val directory: String, val request: String = "")

/**
 * Follows the engine's event stream. Runs in the helper, which Android doesn't
 * pause, so a finished task is announced when it happens and not when the app
 * is opened again. Costs nothing while the engine is quiet. No Android APIs.
 */
class AgentWatcher(private val onAlert: (Alert) -> Unit) {
  private data class Engine(val port: Int, val password: String)

  @Volatile private var engine: Engine? = null
  @Volatile private var client: Pair<Engine, AssistantClient>? = null
  @Volatile private var thread: Thread? = null
  @Volatile private var stream: HttpURLConnection? = null

  /** Safe to call again and again with the same values. */
  @Synchronized
  fun watch(port: Int, password: String) {
    val next = Engine(port, password)
    if (engine == next && thread?.isAlive == true) return
    engine = next
    runCatching { stream?.disconnect() }
    if (thread?.isAlive != true) thread = Thread(::loop, "agent-watcher").apply { isDaemon = true; start() }
  }

  /** Change how a chat thinks, also in the middle of its run. False when the engine can't. */
  fun useModel(session: String, model: JSONObject, variant: String?): Boolean {
    val e = engine ?: return false
    val c = client?.takeIf { it.first == e }?.second ?: AssistantClient("http://127.0.0.1:${e.port}", e.password, "").also { client = e to it }
    return c.ready() && c.useModel(session, model, variant)
  }

  private fun loop() {
    var wait = 1_000L
    while (true) {
      val e = engine ?: return
      val started = System.currentTimeMillis()
      runCatching { follow(e, if (isV2(e)) "/api/event" else "/global/event") }
      wait = if (System.currentTimeMillis() - started > 30_000) 1_000L else (wait * 2).coerceAtMost(30_000)
      Thread.sleep(wait)
    }
  }

  private fun open(e: Engine, path: String) = (URL("http://127.0.0.1:${e.port}$path").openConnection() as HttpURLConnection).apply {
    connectTimeout = 5_000
    setRequestProperty("Authorization", "Basic " + Base64.getEncoder().encodeToString("opencode:${e.password}".toByteArray()))
  }

  /**
   * Late 1.x engines have the 2.x event address too, but leave approvals and
   * questions out of it. Only a 2.x engine describes itself here in JSON.
   */
  private fun isV2(e: Engine): Boolean {
    val c = open(e, "/api/info")
    try {
      c.readTimeout = 5_000
      return c.responseCode == 200 && runCatching { JSONObject(c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }) }.isSuccess
    } finally {
      c.disconnect()
    }
  }

  private fun follow(e: Engine, path: String) {
    val c = open(e, path)
    stream = c
    try {
      // The engine sends a heartbeat well within this.
      c.readTimeout = 60_000
      c.setRequestProperty("Accept", "text/event-stream")
      if (c.responseCode != 200 || c.contentType?.contains("event-stream") != true) return
      c.inputStream.bufferedReader().useLines { lines ->
        for (line in lines) {
          // Every streamed word is an event. Only parse the few that matter.
          if (!line.startsWith("data:") || KINDS.none { it in line }) continue
          runCatching { read(JSONObject(line.substring(5).trim())) }.getOrNull()?.let { a -> runCatching { onAlert(a) } }
        }
      }
    } finally {
      c.disconnect()
    }
  }

  companion object {
    private val KINDS = listOf(
      "session.idle", "session.error", "session.execution.succeeded", "session.execution.failed", "permission.asked", "question.asked", "form.created",
    )

    fun read(event: JSONObject): Alert? {
      val e = event.optJSONObject("payload") ?: event
      val p = e.optJSONObject("properties") ?: e.optJSONObject("data") ?: return null
      // A form carries its session one level down.
      val inner = p.optJSONObject("form") ?: p
      val session = inner.optString("sessionID").ifEmpty { p.optString("sessionID") }
      if (session.isEmpty()) return null
      val directory = event.optString("directory").ifEmpty { e.optJSONObject("location")?.optString("directory").orEmpty() }
      fun alert(kind: String, text: String = "") = Alert(kind, session, text.replace(Regex("\\s+"), " ").trim().take(300), directory)
      return when (e.optString("type")) {
        "session.idle", "session.execution.succeeded" -> alert("completed")
        "session.error", "session.execution.failed" -> {
          val error = p.optJSONObject("error")
          // The user pressing Stop is not a failure.
          if (error?.optString("name")?.contains("Abort") == true) return null
          alert("errors", error?.optString("message")?.ifEmpty { null } ?: error?.optJSONObject("data")?.optString("message").orEmpty())
        }
        "permission.asked" -> {
          val list = p.optJSONArray("patterns") ?: p.optJSONArray("resources")
          val what = p.optString("permission").ifEmpty { p.optString("action") }
          alert("permissions", listOf(what, (0 until (list?.length() ?: 0)).joinToString(", ") { list!!.optString(it) }).filter { it.isNotEmpty() }.joinToString(": ")).copy(request = p.optString("id"))
        }
        "question.asked" -> alert("questions", p.optJSONArray("questions")?.optJSONObject(0)?.optString("question").orEmpty())
        "form.created" -> {
          val field = inner.optJSONArray("fields")?.optJSONObject(0)
          alert("questions", field?.let { it.optString("description").ifEmpty { it.optString("title") } }?.ifEmpty { null } ?: inner.optString("title"))
        }
        else -> null
      }
    }
  }
}
