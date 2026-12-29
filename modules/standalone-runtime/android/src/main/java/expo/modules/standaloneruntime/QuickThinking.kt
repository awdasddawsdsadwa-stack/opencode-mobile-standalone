package expo.modules.standaloneruntime

import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

/**
 * Every tap waits for the model to think, and looking at a screen takes little
 * thought. So a chat gets its model's lightest thinking from its first use of
 * the phone until its run ends, and then what its owner chose. Lives in the
 * helper: Android slows the app down while it is in the background, which is
 * where it is during a phone task. No Android APIs.
 */
class QuickThinking(private val use: (session: String, model: JSONObject, variant: String?) -> Boolean) {
  private class Chat(val session: String, val model: JSONObject, val quick: String)

  // In order, and never holding up a tool.
  private val work = Executors.newSingleThreadExecutor { Thread(it, "quick-thinking").apply { isDaemon = true } }
  private var chat: Chat? = null
  private var changed = false
  @Volatile private var pending: Future<*>? = null

  private fun set(c: Chat, variant: String?, tries: Int) {
    repeat(tries) { n ->
      if (n > 0) Thread.sleep(1_500)
      val done = runCatching { use(c.session, c.model, variant) }
      println("thinking ${variant ?: "default"}: ${done.exceptionOrNull()?.message ?: done.getOrNull()}")
      if (done.getOrNull() == true) return
    }
  }

  /**
   * The chat that sent something, and so may use the phone next: session,
   * model and quick. Sending has just set the owner's choice again.
   */
  @Synchronized
  fun expect(next: JSONObject) {
    val model = next.optJSONObject("model")
    val quick = next.optString("quick")
    chat = if (model == null || quick.isEmpty() || quick == model.optString("variant")) null else Chat(next.getString("session"), model, quick)
    changed = false
  }

  @Synchronized
  fun phoneUsed() {
    val c = chat ?: return
    if (changed) return
    changed = true
    pending = work.submit { set(c, c.quick, 1) }
  }

  /** Before the model gets its answer: a moment here saves it a long thought. Not worth more than a moment, though. */
  fun ready() {
    val p = pending ?: return
    pending = null
    runCatching { p.get(1_500, TimeUnit.MILLISECONDS) }
  }

  /** [session] is done, or null for whichever it was. */
  @Synchronized
  fun ended(session: String? = null) {
    val c = chat ?: return
    if (!changed || session != null && session != c.session) return
    changed = false
    // Being quick for once too few is nothing; staying quick would be taking the choice away.
    work.execute { set(c, c.model.optString("variant").ifEmpty { null }, 5) }
  }
}
