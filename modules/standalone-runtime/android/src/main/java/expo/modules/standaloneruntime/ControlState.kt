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

  /** An [access] question is whether the phone may be used at all. It has its own screen, since the bar isn't allowed yet. */
  class Question(val id: Int, val text: String, val options: List<String>, val access: Boolean) {
    var answer: String? = null
  }

  private val lock = Object()
  private var mode = ASK
  /** The user said "this time". Ends with the task. */
  private var allowedAt = 0L
  /** Pay, delete and install without asking. The user's choice, off unless they switch it on. */
  private var unattended = false
  private var model = ""
  /** Turn the phone's animations off while it is being used, and back on afterwards. */
  private var skipAnimations = false
  private var tuning = Tuning()
  // Where the time of the last task went.
  private var turns = 0
  private var aiMs = 0L
  private var phoneMs = 0L
  private var userMs = 0L
  private var callAt = 0L
  private var callUserMs = 0L
  private var returnedAt = 0L
  private val vision = HashMap<String, Boolean>()
  private var step = ""
  /** The [HostedProgram] that is using the phone. Null for the app's own chats. */
  private var program: String? = null
  private var lastUsedAt = 0L
  private var stoppedAt = 0L
  private var barSeenAt = 0L
  private var pausedAt = 0L
  private var bar: Box? = null
  private var dock = "top"
  private var hidden = false
  private var question: Question? = null
  private var questions = 0

  init {
    runCatching {
      val saved = JSONObject(file!!.readText())
      mode = saved.optString("mode").ifEmpty { if (saved.optBoolean("enabled")) ALWAYS else ASK }
      unattended = saved.optBoolean("unattended")
      model = saved.optString("model")
      skipAnimations = saved.optBoolean("skipAnimations")
      tuning = Tuning.from(saved.optJSONObject("tuning"))
      saved.optJSONObject("vision")?.let { v -> v.keys().forEach { vision[it] = v.getBoolean(it) } }
    }
  }

  private fun save() {
    val f = file ?: return
    runCatching {
      f.writeText(JSONObject().put("mode", mode).put("unattended", unattended).put("model", model).put("skipAnimations", skipAnimations).put("tuning", tuning.toJson()).put("vision", JSONObject(vision as Map<*, *>)).toString())
      // Other apps can reach this folder, and must not be able to switch phone control on.
      f.setReadable(false, false)
      f.setReadable(true, true)
      f.setWritable(false, false)
      f.setWritable(true, true)
    }
  }

  fun isOff() = synchronized(lock) { mode == OFF }

  fun tuning() = synchronized(lock) { tuning }

  fun skipsAnimations() = synchronized(lock) { skipAnimations }

  fun isActive() = synchronized(lock) { active() }

  /** Times one call. What passes between calls is the AI thinking. */
  fun <T> timed(what: () -> T): T {
    synchronized(lock) {
      val gap = if (returnedAt == 0L) Long.MAX_VALUE else now() - returnedAt
      if (gap > IDLE_MS) { turns = 0; aiMs = 0; phoneMs = 0; userMs = 0 } else aiMs += gap
      turns++
      callAt = now()
      callUserMs = userMs
    }
    try {
      return what()
    } finally {
      synchronized(lock) {
        phoneMs += (now() - callAt - (userMs - callUserMs)).coerceAtLeast(0)
        returnedAt = now()
      }
    }
  }

  fun isUnattended() = synchronized(lock) { unattended }

  fun isAllowed() = synchronized(lock) {
    mode == ALWAYS || mode == ASK && allowedAt != 0L && now() - maxOf(allowedAt, lastUsedAt) < ONCE_MS
  }

  /** Ask whether the phone may be used. [show] opens the request. True when allowed. */
  fun requestAccess(show: () -> Unit): Boolean? {
    Thread(show, "show-request").start()
    return when (ask("", listOf("once", "always", "no"), access = true)) {
      "once" -> synchronized(lock) { allowedAt = now(); true }
      "always" -> synchronized(lock) { mode = ALWAYS; save(); true }
      null -> null
      else -> false
    }
  }

  /** Null when this model has not been tested. */
  fun canSee(): Boolean? = if (caller.get()?.sees == true) true else synchronized(lock) { vision[model] }

  private class Caller(val program: String?, val sees: Boolean)
  private val caller = ThreadLocal<Caller>()

  /** For a call from a [HostedProgram], whose AI is not the chosen [model]. */
  fun <T> calledBy(program: String?, sees: Boolean, what: () -> T): T {
    caller.set(Caller(program?.takeIf { it.isNotEmpty() }, sees))
    try { return what() } finally { caller.remove() }
  }

  fun setCanSee(value: Boolean?) = synchronized(lock) {
    if (value == null) vision.remove(model) else vision[model] = value
    save()
  }

  fun configure(change: JSONObject) = synchronized(lock) {
    if (change.has("mode")) mode = change.getString("mode")
    if (change.has("unattended")) unattended = change.getBoolean("unattended")
    if (change.has("model")) model = change.getString("model")
    if (change.optBoolean("forgetVision")) vision.clear()
    if (change.has("skipAnimations")) skipAnimations = change.getBoolean("skipAnimations")
    change.optJSONObject("tuning")?.let { tuning = Tuning.from(it) }
    save()
  }

  /** The user asked for something new, so an earlier Stop no longer applies. */
  fun resume() = synchronized(lock) { stoppedAt = 0 }

  fun stop() = synchronized(lock) {
    stoppedAt = now()
    returnedAt = 0
    lastUsedAt = 0
    allowedAt = 0
    barSeenAt = 0
    step = ""
    question = null
    lock.notifyAll()
  }

  /** The agent finished. Unlike [stop], it may start again. */
  fun finish() = synchronized(lock) {
    returnedAt = 0
    lastUsedAt = 0
    allowedAt = 0
    barSeenAt = 0
    step = ""
    question = null
    lock.notifyAll()
  }

  /** A program finished. If another one or a chat is using the phone meanwhile, that goes on. */
  fun finished(by: String) = synchronized(lock) { if (program == by) finish() }

  /** Every action goes through here first. */
  fun begin(what: String) = synchronized(lock) {
    checkStopped()
    step = what
    program = caller.get()?.program
    lastUsedAt = now()
  }

  /** Also waits while the user has the chat open over the screen: nothing may tap around under them. */
  fun checkStopped() = synchronized(lock) {
    while (true) {
      if (stoppedAt != 0L && now() - stoppedAt < STOP_HOLDS_MS) throw Stopped()
      if (pausedAt == 0L || now() - pausedAt > PAUSE_MS) break
      lastUsedAt = now()
      val from = now()
      lock.wait(200)
      userMs += now() - from
    }
  }

  /** The chat keeps repeating this while it is open, so one that went away can't hold the agent up. */
  fun pause() = synchronized(lock) { pausedAt = now() }

  fun unpause() = synchronized(lock) {
    pausedAt = 0
    lock.notifyAll()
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
    // Where Android hides the bar, it can't be in the way.
    if (hidden || bar?.contains(x, y) != true) return true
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
  fun ask(text: String, options: List<String>, timeoutMs: Long = ASK_MS, access: Boolean = false, showBar: () -> Unit = {}): String? = synchronized(lock) {
    checkStopped()
    val q = Question(++questions, text, options, access)
    question = q
    val deadline = System.currentTimeMillis() + timeoutMs
    val from = now()
    try {
      while (q.answer == null) {
        checkStopped()
        if (question !== q) return null
        val left = deadline - System.currentTimeMillis()
        if (left <= 0) return null
        // A question nobody can see is no question.
        if (!access && !barUp()) Thread(showBar, "show-bar").start()
        lock.wait(minOf(left, BAR_CHECK_MS))
      }
      q.answer
    } finally {
      if (question === q) question = null
      userMs += now() - from
      if (stoppedAt == 0L && !access) lastUsedAt = now()
    }
  }

  fun answer(id: Int, value: String) = synchronized(lock) {
    question?.takeIf { it.id == id }?.answer = value
    lock.notifyAll()
  }

  fun describe(): JSONObject = synchronized(lock) {
    val q = question
    JSONObject()
      .put("mode", mode)
      .put("unattended", unattended)
      .put("active", active())
      .put("program", program?.takeIf { active() } ?: "")
      .put("step", step)
      .put("dock", dock)
      .put("hidden", hidden)
      .put("model", model)
      .put("tuning", tuning.toJson())
      .put("speed", if (turns == 0) JSONObject.NULL else JSONObject().put("turns", turns).put("aiMs", aiMs).put("phoneMs", phoneMs))
      .put("vision", vision[model] ?: JSONObject.NULL)
      .put("question", if (q == null) JSONObject.NULL else JSONObject().put("id", q.id).put("text", q.text).put("options", JSONArray(q.options)).put("access", q.access))
  }

  companion object {
    const val OFF = "off"
    const val ASK = "ask"
    const val ALWAYS = "always"
    /** How long "this time" lasts without anything happening. */
    private const val ONCE_MS = 10 * 60_000L
    const val STOPPED = "The user pressed Stop. Don't try again or look for another way. Say briefly where you got to, and wait for them."
    private const val STOP_HOLDS_MS = 5 * 60_000L
    /** Models can think for a while between steps. */
    private const val IDLE_MS = 120_000L
    private const val PAUSE_MS = 5_000L
    private const val BAR_GONE_MS = 4_000L
    private const val BAR_CHECK_MS = 5_000L
    private const val ASK_MS = 120_000L
  }
}
