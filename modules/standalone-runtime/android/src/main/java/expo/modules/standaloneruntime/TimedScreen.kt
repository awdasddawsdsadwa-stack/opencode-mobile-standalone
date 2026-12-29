package expo.modules.standaloneruntime

/** The same screen, keeping count of where the time goes. One line per call ends up in the helper's log. */
class TimedScreen(private val real: PhoneScreen) : PhoneScreen by real {
  private val spent = LinkedHashMap<String, LongArray>()

  private inline fun <T> count(what: String, block: () -> T): T {
    val from = System.nanoTime()
    try {
      return block()
    } finally {
      synchronized(spent) { spent.getOrPut(what) { LongArray(2) }.let { it[0] += (System.nanoTime() - from) / 1_000_000; it[1]++ } }
    }
  }

  /** For example "read 420ms/3, settle 310ms/2", and starts over. */
  fun report(): String = synchronized(spent) {
    spent.entries.joinToString { (what, t) -> "$what ${t[0]}ms/${t[1]}" }.also { spent.clear() }
  }

  override fun blocked() = count("check") { real.blocked() }
  override fun snapshot() = count("read") { real.snapshot() }
  override fun picture(scale: Double) = count("picture") { real.picture(scale) }
  override fun perform(gesture: Gesture) = count("touch") { real.perform(gesture) }
  override fun click(node: UiNode) = count("touch") { real.click(node) }
  override fun setText(node: UiNode, text: String) = count("type") { real.setText(node, text) }
  override fun scroll(node: UiNode, forward: Boolean) = count("scroll") { real.scroll(node, forward) }
  override fun key(name: String) = count("key") { real.key(name) }
  override fun openApp(app: AppInfo) = count("open") { real.openApp(app) }
  override fun openLink(url: String) = count("open") { real.openLink(url) }
  override fun apps(refresh: Boolean) = count("apps") { real.apps(refresh) }
  override fun react() = count("react") { real.react() }
  override fun settle(quietMs: Long, timeoutMs: Long) = count("settle") { real.settle(quietMs, timeoutMs) }
}
