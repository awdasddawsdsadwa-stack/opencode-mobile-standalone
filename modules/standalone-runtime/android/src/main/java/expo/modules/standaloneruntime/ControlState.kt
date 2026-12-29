package expo.modules.standaloneruntime

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Phone control as the user sees it: on or off, what is happening now, the
 * Stop button, and questions waiting for an answer. Lives in the helper, so
 * Stop works on the tools directly and doesn't depend on the model listening.
 * No Android APIs.
 */
class ControlState(private val file: File? = null, private val now: () -> Long = System::currentTimeMillis) {
  class Stopped : Exception(STOPPED)

  class Question(val id: Int, val text: String, val options: List<String>) {
    var answer: String? = null
  }

  private val lock = Object()
  private var enabled = false
  private var model = ""
  private val vision = HashMap<String, Boolean>()
  private var step = ""
  private var lastUsedAt = 0L
  private var stoppedAt = 0L
  private var barSeenAt = 0L
  private var bar: Box? = null
  private var dock = "top"
  private var hidden = false
  private var question: Question? = null
  private var questions = 0

  init {
    runCatching {
      val saved = JSONObject(file!!.readText())
      enabled = saved.optBoolean("enabled")
      model = saved.optString("model")
      saved.optJSONObject("vision")?.let { v -> v.keys().forEach { vision[it] = v.getBoolean(it) } }
    }
  }

  private fun save() {
    val f = file ?: return
    runCatching {
      f.writeText(JSONObject().put("enabled", enabled).put("model", model).put("vision", JSONObject(vision as Map<*, *>)).toString())
      // Other apps can reach this folder, and must not be able to switch phone control on.
      f.setReadable(false, false)
      f.setReadable(true, true)
      f.setWritable(false, false)
      f.setWritable(true, true)
    }
  }

  fun isEnabled() = synchronized(lock) { enabled }

  /** Null when this model has not been tested. */
  fun canSee(): Boolean? = synchronized(lock) { vision[model] }

  fun setCanSee(value: Boolean?) = synchronized(lock) {
    if (value == null) vision.remove(model) else vision[model] = value
    save()
  }

  fun configure(change: JSONObject) = synchronized(lock) {
    if (change.has("enabled")) enabled = change.getBoolean("enabled")
    if (change.has("model")) model = change.getString("model")
    if (change.optBoolean("forgetVision")) vision.clear()
    save()
  }

  /** The user asked for something new, so an earlier Stop no longer applies. */
  fun resume() = synchronized(lock) { stoppedAt = 0 }

  fun stop() = synchronized(lock) {
    stoppedAt = now()
    lastUsedAt = 0
    barSeenAt = 0
    step = ""
    question = null
    lock.notifyAll()
  }

  /** The agent finished. Unlike [stop], it may start again. */
  fun finish() = synchronized(lock) {
    lastUsedAt = 0
    barSeenAt = 0
    step = ""
    question = null
    lock.notifyAll()
  }

  /** Every action goes through here first. */
  fun begin(what: String) = synchronized(lock) {
    checkStopped()
    step = what
    lastUsedAt = now()
  }

  fun checkStopped() = synchronized(lock) {
    if (stoppedAt != 0L && now() - stoppedAt < STOP_HOLDS_MS) throw Stopped()
  }

  private fun active() = lastUsedAt != 0L && (question != null || now() - lastUsedAt < IDLE_MS)

  // --- The bar with the Stop button ---

  /**
   * The bar reports in while it is on screen, with the area it covers. Between
   * tasks a report means nothing: the answer to it makes the bar close.
   */
  fun barSeen(area: Box?): JSONObject = synchronized(lock) {
    barSeenAt = if (active()) now() else 0
    bar = area
    lock.notifyAll()
    describe()
  }

  /** Nothing may happen on screen unless the user can see it and stop it. Call [begin] first. */
  fun waitForBar(timeoutMs: Long, start: () -> Unit): Boolean {
    synchronized(lock) { if (barUp()) return true }
    start()
    synchronized(lock) {
      val deadline = System.currentTimeMillis() + timeoutMs
      while (!barUp()) {
        checkStopped()
        val left = deadline - System.currentTimeMillis()
        if (left <= 0) return false
        lock.wait(left)
      }
      return true
    }
  }

  /** Whether Android is hiding the bar on the current screen. The app then uses a notification that drops down. */
  fun barHidden(value: Boolean) = synchronized(lock) { hidden = value }

  private fun barUp() = barSeenAt != 0L && bar != null && now() - barSeenAt < BAR_GONE_MS

  /** Move the bar to the other end of the screen when it covers what is about to be tapped. */
  fun clearWay(x: Int, y: Int, timeoutMs: Long = 2_500): Boolean = synchronized(lock) {
    if (bar?.contains(x, y) != true) return true
    dock = if (dock == "top") "bottom" else "top"
    val deadline = System.currentTimeMillis() + timeoutMs
    while (bar?.contains(x, y) == true) {
      val left = deadline - System.currentTimeMillis()
      if (left <= 0) return false
      lock.wait(left)
    }
    true
  }

  // --- Questions ---

  /** Ask the user and wait. Null when nobody answered. */
  fun ask(text: String, options: List<String>, timeoutMs: Long = ASK_MS, showBar: () -> Unit = {}): String? = synchronized(lock) {
    checkStopped()
    val q = Question(++questions, text, options)
    question = q
    val deadline = System.currentTimeMillis() + timeoutMs
    try {
      while (q.answer == null) {
        checkStopped()
        if (question !== q) return null
        val left = deadline - System.currentTimeMillis()
        if (left <= 0) return null
        // A question nobody can see is no question.
        if (!barUp()) Thread(showBar, "show-bar").start()
        lock.wait(minOf(left, BAR_CHECK_MS))
      }
      q.answer
    } finally {
      if (question === q) question = null
      if (stoppedAt == 0L) lastUsedAt = now()
    }
  }

  fun answer(id: Int, value: String) = synchronized(lock) {
    question?.takeIf { it.id == id }?.answer = value
    lock.notifyAll()
  }

  fun describe(): JSONObject = synchronized(lock) {
    val q = question
    JSONObject()
      .put("enabled", enabled)
      .put("active", active())
      .put("step", step)
      .put("dock", dock)
      .put("hidden", hidden)
      .put("model", model)
      .put("vision", vision[model] ?: JSONObject.NULL)
      .put("question", if (q == null) JSONObject.NULL else JSONObject().put("id", q.id).put("text", q.text).put("options", JSONArray(q.options)))
  }

  companion object {
    const val STOPPED = "The user pressed Stop. Don't try again or look for another way. Say briefly where you got to, and wait for them."
    private const val STOP_HOLDS_MS = 5 * 60_000L
    /** Models can think for a while between steps. */
    private const val IDLE_MS = 120_000L
    private const val BAR_GONE_MS = 4_000L
    private const val BAR_CHECK_MS = 5_000L
    private const val ASK_MS = 120_000L
  }
}
