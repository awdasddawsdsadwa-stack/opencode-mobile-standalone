package expo.modules.standaloneruntime

/**
 * The decisions behind talking hands-free: what is the assistant hearing
 * itself, what is an interruption, what ends it. No Android APIs.
 */
object LiveTalk {
  private val STOP = setOf("stop", "stop it", "stop that", "stop now", "cancel", "cancel that", "стоп", "остановись", "отмена", "止めて", "ストップ", "停", "停止", "停下")
  private val MIC_OFF = setOf(
    "stop listening", "mic off", "turn off the mic", "turn off the microphone", "turn the mic off", "goodbye",
    "выключи микрофон", "хватит слушать", "マイクをオフ", "マイクオフ", "关闭麦克风", "关麦",
  )
  private val NO = setOf("no", "nope", "don't", "dont", "do not", "don t", "нет", "いいえ", "不", "不要")

  private fun words(text: String) = text.lowercase().map { if (it.isLetterOrDigit()) it else if (it == '\'' || it == '’') '\'' else ' ' }
    .joinToString("").split(' ').filter { it.isNotEmpty() }

  private fun plain(text: String) = words(text).joinToString(" ")

  fun isStop(heard: String) = plain(heard) in STOP
  fun isMicOff(heard: String) = plain(heard) in MIC_OFF

  /**
   * What the user said while [spoken] was coming out of the speaker, or null
   * when the microphone only picked up the assistant itself.
   */
  fun withoutEcho(heard: String, spoken: String): String? {
    val all = heard.trim().split(Regex("\\s+")).filter { words(it).isNotEmpty() }
    if (all.isEmpty()) return null
    val said = words(spoken)
    if (said.isEmpty()) return heard.trim()
    if (said.joinToString("").contains(words(heard).joinToString(""))) return if (isStop(heard)) heard.trim() else null
    val known = said.toSet()
    // It starts by hearing itself, then the user cuts in.
    val echoed = all.indexOfFirst { w -> words(w).any { it !in known } }.let { if (it < 0) all.size else it }
    val rest = if (echoed >= 3) all.drop(echoed) else all
    if (rest.isEmpty()) return null
    val familiar = rest.count { w -> words(w).all { it in known } }
    return if (familiar * 10 >= rest.size * 6) null else rest.joinToString(" ")
  }

  /** One stray word is often noise; it takes more to cut the assistant off. */
  fun interrupts(heard: String): Boolean {
    val w = words(heard)
    return isStop(heard) || w.size >= 2 || w.any { it.length >= 3 && it.any { c -> c.code > 0x2E80 } }
  }

  /** The option that was said. Paying, deleting and the like can be refused by voice, but only a tap allows them. */
  fun answer(heard: String, options: List<String>): String? {
    val said = plain(heard)
    val sensitive = options.firstOrNull() == "Allow"
    if (sensitive) return options.getOrNull(1)?.takeIf { said in NO || said == plain(it) }
    return options.firstOrNull { plain(it) == said }
  }

  /** Cuts an answer that is still being written into sentences to say out loud. */
  class Sentences {
    private var last = ""
    private var at = 0
    private var total = 0

    fun reset() { last = ""; at = 0; total = 0 }

    /** Forget how much was said, not where we are. */
    fun fresh() { total = 0 }

    /** The part of [reply] that is new and complete, ready to say. Empty when there is none. */
    fun take(reply: String, done: Boolean): String {
      // The next step of a longer job starts a new text.
      if (!reply.startsWith(last.take(at))) at = 0
      last = reply
      val rest = reply.substring(at)
      val end = if (done) rest.length else boundary(rest)
      if (end == 0) return ""
      // Wait for the end of a code block, which isn't read out.
      if (!done && Regex("```").findAll(reply.substring(0, at + end)).count() % 2 == 1) return ""
      at += end
      if (total >= MOST) return ""
      return AssistantClient.speakable(rest.substring(0, end)).also { total += it.length }
    }

    private fun boundary(text: String): Int =
      (text.length - 1 downTo 0).firstOrNull { i -> text[i] in "\n。！？" || text[i].isWhitespace() && i > 0 && text[i - 1] in ".!?:" }?.plus(1) ?: 0
  }

  /** Nobody wants a whole essay read to them. The rest is on the screen. */
  private const val MOST = 900
}
