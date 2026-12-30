package expo.modules.standaloneruntime

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Base64

/**
 * The few engine calls the assistant panel makes, for opencode 1.x and 2.x.
 * No Android APIs.
 */
class AssistantClient(private val base: String, password: String, private val directory: String) {
  class Failed(message: String) : Exception(message)

  /** One thing said in the chat. */
  data class Turn(val mine: Boolean, val text: String)

  /** [done] means the agent has stopped working on the last message. */
  class Progress(val reply: String, val done: Boolean, val error: String?)

  private val auth = "Basic " + Base64.getEncoder().encodeToString("opencode:$password".toByteArray())
  private var v2: Boolean? = null

  /** True once the engine answers. */
  fun ready(): Boolean {
    if (v2 != null) return true
    // Each version answers the other's address too, with a web page. Only JSON counts.
    fun answers(path: String) = runCatching { JSONObject(call("GET", path, null, 2_000)) }.isSuccess
    if (answers("/api/info")) { v2 = true; return true }
    if (answers("/global/health")) { v2 = false; return true }
    return false
  }

  fun create(model: JSONObject?): String = if (v2 == true) {
    val body = JSONObject().put("agent", AGENT)
    if (directory.isNotEmpty()) body.put("location", JSONObject().put("directory", directory))
    model?.let {
      val ref = JSONObject().put("providerID", it.getString("providerID")).put("id", it.getString("modelID"))
      it.optString("variant").takeIf { v -> v.isNotEmpty() }?.let { v -> ref.put("variant", v) }
      body.put("model", ref)
    }
    JSONObject(call("POST", "/api/session", body)).getJSONObject("data").getString("id")
  } else {
    JSONObject(call("POST", scoped("/session"), JSONObject())).getString("id")
  }

  fun send(session: String, text: String, model: JSONObject?, agent: String = AGENT) {
    if (v2 == true) {
      call("POST", "/api/session/$session/prompt", JSONObject().put("text", text))
      return
    }
    val body = JSONObject().put("agent", agent)
      .put("parts", JSONArray().put(JSONObject().put("type", "text").put("text", text)))
    model?.let { body.put("model", JSONObject().put("providerID", it.getString("providerID")).put("modelID", it.getString("modelID"))) }
    model?.optString("variant")?.takeIf { it.isNotEmpty() }?.let { body.put("variant", it) }
    call("POST", scoped("/session/$session/prompt_async"), body)
  }

  /** 2.x applies this from the next step of a task that is already running. 1.x takes it with each message instead. */
  fun useModel(session: String, model: JSONObject, variant: String?): Boolean {
    if (v2 != true) return false
    val ref = JSONObject().put("providerID", model.getString("providerID")).put("id", model.getString("modelID"))
    if (!variant.isNullOrEmpty()) ref.put("variant", variant)
    call("POST", "/api/session/$session/model", JSONObject().put("model", ref))
    return true
  }

  fun stop(session: String) {
    if (v2 == true) call("POST", "/api/session/$session/interrupt", JSONObject()) else call("POST", scoped("/session/$session/abort"), JSONObject())
  }

  /** Something the agent wants to do and may not without the user. */
  class Request(val id: String, val what: String)

  /** The oldest unanswered one. 1.x lists them for all chats together. */
  fun asked(session: String): Request? {
    val list = if (v2 == true) JSONObject(call("GET", "/api/session/$session/permission", null)).getJSONArray("data") else JSONArray(call("GET", scoped("/permission"), null))
    return (0 until list.length()).map { list.getJSONObject(it) }.firstOrNull { it.optString("sessionID") == session }?.let { readRequest(it) }
  }

  fun decide(session: String, request: String, decision: String) {
    if (v2 == true) call("POST", "/api/session/$session/permission/$request/reply", JSONObject().put("decision", decision))
    else call("POST", scoped("/permission/$request/reply"), JSONObject().put("reply", decision))
  }

  /** Try MCP servers again that weren't there before. The engine itself only tries once, when it starts. Returns the ones tried. */
  fun reconnectMcps(which: (String) -> Boolean): List<String> {
    if (v2 != true) return emptyList()
    val where = if (directory.isEmpty()) "" else "?location%5Bdirectory%5D=" + URLEncoder.encode(directory, "UTF-8")
    val list = JSONObject(call("GET", "/api/mcp$where", null)).getJSONArray("data")
    val down = (0 until list.length()).map { list.getJSONObject(it) }.filter { it.optJSONObject("status")?.optString("status") == "failed" }.map { it.getString("name") }.filter(which)
    down.forEach { call("POST", "/api/experimental/mcp/${URLEncoder.encode(it, "UTF-8").replace("+", "%20")}/connect$where", JSONObject()) }
    return down
  }

  /** Say yes to one tool approval. */
  fun approve(session: String, request: String) {
    if (v2 == true) call("POST", "/api/session/$session/permission/$request/reply", JSONObject().put("decision", "once"))
    else call("POST", scoped("/permission/$request/reply"), JSONObject().put("reply", "once"))
  }

  /** True when no chat is working. */
  fun idle(): Boolean {
    if (v2 == true) return (JSONObject(call("GET", "/api/session/active", null)).optJSONObject("data")?.length() ?: 0) == 0
    val all = JSONObject(call("GET", scoped("/session/status"), null))
    return all.keys().asSequence().none { all.optJSONObject(it)?.optString("type") != "idle" }
  }

  class Chat(val title: String, val isSubagent: Boolean)

  fun about(session: String): Chat {
    val s = if (v2 == true) JSONObject(call("GET", "/api/session/$session", null)).getJSONObject("data") else JSONObject(call("GET", scoped("/session/$session"), null))
    fun text(name: String) = if (s.isNull(name)) "" else s.optString(name)
    // 1.x names a chat after its date until it has a real title.
    return Chat(text("title").takeUnless { it.startsWith("New session") }.orEmpty(), text("parentID").isNotEmpty())
  }

  /** The last things said, oldest first. */
  fun transcript(session: String): List<Turn> =
    if (v2 == true) turnsV2(JSONObject(call("GET", "/api/session/$session/message?order=desc&limit=40", null)).getJSONArray("data"))
    else turnsV1(JSONArray(call("GET", scoped("/session/$session/message?limit=40"), null)))

  fun progress(session: String): Progress {
    if (v2 == true) {
      val busy = JSONObject(call("GET", "/api/session/active", null)).optJSONObject("data")?.has(session) == true
      // Asked for several times a second, and every step on the phone can carry a screenshot. The newest few are enough.
      val newest = JSONObject(call("GET", "/api/session/$session/message?order=desc&limit=3", null)).getJSONArray("data")
      val said = (0 until newest.length()).any { newest.getJSONObject(it).optString("type") in listOf("user", "assistant") }
      return readV2(if (said) newest else JSONObject(call("GET", "/api/session/$session/message?order=desc&limit=20", null)).getJSONArray("data"), busy)
    }
    val busy = JSONObject(call("GET", scoped("/session/status"), null)).optJSONObject(session)?.optString("type").let { it != null && it != "idle" }
    return readV1(JSONArray(call("GET", scoped("/session/$session/message?limit=2"), null)), busy)
  }

  private fun scoped(path: String): String =
    if (directory.isEmpty()) path else path + (if ('?' in path) "&" else "?") + "directory=" + URLEncoder.encode(directory, "UTF-8")

  private fun call(method: String, path: String, body: JSONObject?, timeoutMs: Int = 15_000): String {
    val c = URL(base + path).openConnection() as HttpURLConnection
    try {
      c.requestMethod = method
      c.connectTimeout = timeoutMs
      c.readTimeout = timeoutMs
      c.setRequestProperty("Authorization", auth)
      if (body != null) {
        c.doOutput = true
        c.setRequestProperty("Content-Type", "application/json")
        c.outputStream.use { it.write(body.toString().toByteArray()) }
      }
      val code = c.responseCode
      val text = (if (code in 200..299) c.inputStream else c.errorStream)?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty()
      if (code !in 200..299) throw Failed("The engine answered $code: ${errorText(text)}")
      return text
    } finally {
      c.disconnect()
    }
  }

  companion object {
    const val AGENT = "phone"

    private fun errorText(body: String) = runCatching { message(JSONObject(body)) }.getOrNull() ?: body.take(200)

    private fun message(e: JSONObject?): String? =
      e?.optString("message")?.takeIf { it.isNotEmpty() } ?: e?.optJSONObject("data")?.optString("message")?.takeIf { it.isNotEmpty() } ?: e?.optString("name")?.takeIf { it.isNotEmpty() }

    private fun texts(parts: JSONArray?): String = (0 until (parts?.length() ?: 0)).mapNotNull { parts!!.optJSONObject(it) }
      .filter { it.optString("type") == "text" && !it.optBoolean("synthetic") }.joinToString("") { it.optString("text") }.trim()

    private const val MAX_TURNS = 12

    /** Steps without words (tool calls) are left out, and one answer's steps are joined. */
    private fun join(turns: List<Turn>): List<Turn> {
      val out = mutableListOf<Turn>()
      for (t in turns) {
        if (t.text.isBlank()) continue
        val before = out.lastOrNull()
        if (before != null && !before.mine && !t.mine) out[out.size - 1] = Turn(false, before.text + "\n\n" + t.text) else out.add(t)
      }
      return out.takeLast(MAX_TURNS)
    }

    fun readRequest(r: JSONObject): Request {
      val list = r.optJSONArray("resources") ?: r.optJSONArray("patterns")
      val things = (0 until (list?.length() ?: 0)).joinToString(", ") { list!!.optString(it) }
      val action = r.optString("action").ifEmpty { r.optString("permission") }
      return Request(r.getString("id"), r.optString("message").ifEmpty { listOf(action, things).filter { it.isNotEmpty() }.joinToString(": ") }.take(400))
    }

    fun turnsV2(newestFirst: JSONArray): List<Turn> = join(
      (newestFirst.length() - 1 downTo 0).map { newestFirst.getJSONObject(it) }.mapNotNull { m ->
        when (m.optString("type")) {
          "user" -> Turn(true, m.optString("text").trim())
          "assistant" -> Turn(false, texts(m.optJSONArray("content")))
          else -> null
        }
      },
    )

    fun turnsV1(messages: JSONArray): List<Turn> = join(
      (0 until messages.length()).map { messages.getJSONObject(it) }.map { m ->
        Turn(m.getJSONObject("info").optString("role") == "user", texts(m.optJSONArray("parts")))
      },
    )

    /** Newest first. Only the last thing said since the user's message counts as the reply. */
    fun readV2(messages: JSONArray, busy: Boolean): Progress {
      for (i in 0 until messages.length()) {
        val m = messages.getJSONObject(i)
        when (m.optString("type")) {
          "user" -> return Progress("", false, null)
          "assistant" -> {
            val finished = m.optJSONObject("time")?.has("completed") == true || m.has("error")
            return Progress(texts(m.optJSONArray("content")), !busy && finished, m.optJSONObject("error")?.let { message(it) ?: "Something went wrong." })
          }
        }
      }
      return Progress("", false, null)
    }

    /** Oldest first. */
    fun readV1(messages: JSONArray, busy: Boolean): Progress {
      val last = messages.optJSONObject(messages.length() - 1) ?: return Progress("", false, null)
      val info = last.getJSONObject("info")
      if (info.optString("role") != "assistant") return Progress("", false, null)
      val finished = info.optJSONObject("time")?.has("completed") == true || info.has("error")
      return Progress(texts(last.optJSONArray("parts")), !busy && finished, info.optJSONObject("error")?.let { message(it) ?: "Something went wrong." })
    }

    /** What to say out loud: no markdown, no code, no links, and not a whole essay. */
    fun speakable(markdown: String): String {
      val plain = markdown
        .replace(Regex("```.*?(```|$)", RegexOption.DOT_MATCHES_ALL), " ")
        .replace(Regex("""\[([^\]]+)]\([^)]*\)"""), "$1")
        .replace(Regex("""https?://\S+"""), "a link")
        .replace(Regex("""(?m)^\s*([#>*-]+|\d+\.)\s+"""), "")
        .replace(Regex("[*`~|]"), "")
        .replace(Regex("""\s*[→⇒➜]\s*"""), ", ")
        // Underscores mark emphasis around words, but belong to names like host_sdcard.
        .replace(Regex("""(?<!\w)_+|_+(?!\w)"""), "")
        .replace(Regex("""[ \t]*\n+[ \t]*"""), "\n").trim()
      if (plain.length <= MAX_SPOKEN) return plain
      val cut = plain.take(MAX_SPOKEN)
      val end = cut.lastIndexOfAny(charArrayOf('.', '!', '?', '\n', '。'))
      return if (end > MAX_SPOKEN / 3) cut.take(end + 1) else cut.substringBeforeLast(' ')
    }

    private const val MAX_SPOKEN = 500
  }
}
