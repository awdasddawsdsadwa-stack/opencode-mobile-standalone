package expo.modules.standaloneruntime

import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * What calibration learned about this phone. The defaults suit most phones, so
 * phone control works without it. No Android APIs.
 */
data class Tuning(
  /** How long the screen has to be still before it counts as finished changing. */
  val quietMs: Long = 120,
  /** How soon a tap usually shows, and how long to give one that shows nothing. */
  val reactionMs: Long = 130,
  val reactionMaxMs: Long = 1_000,
  /** Where touches land: sent * scale + offset. Only true for a screen of this size. */
  val width: Int = 0,
  val height: Int = 0,
  val scaleX: Double = 1.0,
  val scaleY: Double = 1.0,
  val offsetX: Double = 0.0,
  val offsetY: Double = 0.0,
  /** For showing: how long one look takes, a screenshot, and what skipping an animation saves. */
  val readMs: Long = 0,
  val pictureMs: Long = 0,
  val animationMs: Long = 0,
  /** Zero when never calibrated. */
  val at: Long = 0,
) {
  val straight get() = scaleX == 1.0 && scaleY == 1.0 && offsetX == 0.0 && offsetY == 0.0

  /** Where to send a touch so that it lands on [want]. */
  fun aim(want: Point, screenWidth: Int, screenHeight: Int): Point {
    if (straight || screenWidth != width || screenHeight != height) return want
    return Point(((want.x - offsetX) / scaleX).roundToInt(), ((want.y - offsetY) / scaleY).roundToInt())
  }

  fun toJson(): JSONObject = JSONObject().put("quietMs", quietMs).put("reactionMs", reactionMs).put("reactionMaxMs", reactionMaxMs)
    .put("width", width).put("height", height).put("scaleX", scaleX).put("scaleY", scaleY).put("offsetX", offsetX).put("offsetY", offsetY)
    .put("readMs", readMs).put("pictureMs", pictureMs).put("animationMs", animationMs).put("at", at)

  companion object {
    /** Settings can be damaged or from another version; nothing in them may make control unusable. */
    fun from(j: JSONObject?): Tuning {
      if (j == null) return Tuning()
      val d = Tuning()
      fun scale(name: String) = j.optDouble(name, 1.0).takeIf { it in 0.25..4.0 } ?: 1.0
      return Tuning(
        j.optLong("quietMs", d.quietMs).coerceIn(60, 400), j.optLong("reactionMs", d.reactionMs).coerceIn(20, 1_000),
        j.optLong("reactionMaxMs", d.reactionMaxMs).coerceIn(250, 2_000),
        j.optInt("width"), j.optInt("height"), scale("scaleX"), scale("scaleY"),
        j.optDouble("offsetX", 0.0).takeIf { abs(it) < 2_000 } ?: 0.0, j.optDouble("offsetY", 0.0).takeIf { abs(it) < 2_000 } ?: 0.0,
        j.optLong("readMs"), j.optLong("pictureMs"), j.optLong("animationMs"), j.optLong("at"),
      )
    }
  }
}

/** The parts of the screen calibration measures with. Times are in milliseconds from any fixed moment. */
interface Probe {
  fun now(): Long
  fun sleep(ms: Long)
  /** Bring up the test page. */
  fun show()
  fun hide()
  fun read(): Snapshot
  /** A tap exactly as given, without any correction. Returns when the finger went down: Android only comes back once the app has dealt with the touch. */
  fun tapRaw(at: Point): Long
  /** When the screen reported changes, since [from]. */
  fun changes(from: Long): List<Long>
  fun picture(): Boolean
  fun animations(on: Boolean)
}

/**
 * Measures this phone on a page of our own. Before every touch it checks that
 * the page is still in front, so nothing else on the phone is ever touched.
 */
class Calibrator(private val probe: Probe, private val wallClock: () -> Long = System::currentTimeMillis) {
  class Failed(message: String) : Exception(message)

  private var tuning = Tuning()

  fun run(): Tuning {
    try {
      probe.show()
      val until = probe.now() + 8_000
      while (page() == null) {
        if (probe.now() > until) throw Failed("The test page didn't open. Try again.")
        probe.sleep(150)
      }
      settle(150, 2_000)
      val first = need()
      tuning = tuning.copy(width = first.width, height = first.height, readMs = median((1..5).map { time { need() } }))
      touches()
      tuning = tuning.copy(quietMs = cadence())
      // Nice to know, but no reason to throw the rest away.
      tuning = tuning.copy(animationMs = runCatching { animations() }.getOrElse { note("animations", it.message.orEmpty()); 0 })
      tuning = tuning.copy(pictureMs = time { probe.picture() }, at = wallClock())
      return tuning
    } finally {
      runCatching { probe.hide() }
    }
  }

  /** Raw measurements, for the helper's log. */
  val notes = mutableListOf<String>()
  private fun note(what: String, value: Any) { notes.add("$what: $value") }

  private fun time(what: () -> Unit): Long { val t = probe.now(); what(); return probe.now() - t }

  private fun median(all: List<Long>) = all.sorted()[all.size / 2]

  private fun find(s: Snapshot, start: String): UiNode? {
    fun walk(n: UiNode): UiNode? = if (n.description.startsWith(start)) n else n.children.firstNotNullOfOrNull { walk(it) }
    return s.windows.firstOrNull()?.let { walk(it.root) }
  }

  private fun page(): Snapshot? = probe.read().takeIf { find(it, MARK) != null }

  /**
   * The page, or an end to the calibration. While one page makes way for the
   * next, Android can briefly report nothing, or what is behind it. Looking
   * again is harmless; nothing is touched unless the page is there.
   */
  private fun need(): Snapshot {
    val until = probe.now() + 2_500
    while (true) {
      val now = probe.read()
      if (find(now, MARK) != null) return now
      if (probe.now() > until) throw Failed("The test page was closed, so nothing was changed.")
      probe.sleep(40)
    }
  }

  private fun settle(quiet: Long, limit: Long): Long {
    val from = probe.now()
    while (probe.now() - from < limit) {
      if (probe.now() - (probe.changes(from).lastOrNull() ?: from) >= quiet) break
      probe.sleep(15)
    }
    return probe.changes(from).lastOrNull() ?: from
  }

  private fun touches() {
    val sent = mutableListOf<Point>()
    val landed = mutableListOf<Point>()
    val reactions = mutableListOf<Long>()
    var count = -1
    for ((fx, fy) in SPOTS) {
      val pad = find(need(), PAD) ?: throw Failed("The test page was closed, so nothing was changed.")
      if (count < 0) count = hit(pad)?.first ?: 0
      val at = Point(pad.box.left + (pad.box.width * fx).toInt(), pad.box.top + (pad.box.height * fy).toInt())
      val up = probe.tapRaw(at)
      val until = up + 1_500
      var seen: Pair<Int, Point>? = null
      while (probe.now() < until) {
        if (probe.changes(up).isNotEmpty()) seen = find(need(), PAD)?.let { hit(it) }?.takeIf { it.first > count }
        if (seen != null) break
        probe.sleep(20)
      }
      val (n, point) = seen ?: continue
      count = n
      sent.add(at)
      landed.add(point)
      probe.changes(up).firstOrNull()?.let { reactions.add((it - up).coerceAtLeast(1)) }
    }
    if (sent.size < 4) {
      throw Failed("Touches don't arrive on this phone. In Developer options, turn on “USB debugging (Security settings)” if there is one, then try again.")
    }
    val (sx, ox) = line(sent.map { it.x }, landed.map { it.x })
    val (sy, oy) = line(sent.map { it.y }, landed.map { it.y })
    val worst = sent.indices.maxOf { i -> maxOf(abs(sent[i].x * sx + ox - landed[i].x), abs(sent[i].y * sy + oy - landed[i].y)) }
    if (worst > 12) throw Failed("Touches landed in different places each time. Don't touch the screen while it measures, and try again.")
    val off = sent.indices.maxOf { i -> maxOf(abs(sent[i].x - landed[i].x), abs(sent[i].y - landed[i].y)) }
    // A pixel or two is rounding, not a mistake to correct.
    if (off > 3) tuning = tuning.copy(scaleX = sx, scaleY = sy, offsetX = ox, offsetY = oy)
    note("sent", sent)
    note("landed", landed)
    note("reactions", reactions)
    if (reactions.isNotEmpty()) {
      tuning = tuning.copy(reactionMs = median(reactions).coerceIn(20, 1_000), reactionMaxMs = (reactions.max() * 5 / 2).coerceIn(300, 1_500))
    }
  }

  /** What the pad says about the last touch: how many so far, and where. */
  private fun hit(pad: UiNode): Pair<Int, Point>? =
    Regex("""(\d+) at (-?\d+),(-?\d+)""").find(pad.description)?.destructured?.let { (n, x, y) -> n.toInt() to Point(x.toInt(), y.toInt()) }

  /** Least squares: landed = sent * scale + offset. */
  private fun line(from: List<Int>, to: List<Int>): Pair<Double, Double> {
    val mx = from.average()
    val my = to.average()
    val spread = from.sumOf { (it - mx) * (it - mx) }
    if (spread < 1) return 1.0 to my - mx
    val scale = from.indices.sumOf { (from[it] - mx) * (to[it] - my) } / spread
    return scale to my - scale * mx
  }

  private fun press(name: String): Long {
    val node = find(need(), name) ?: throw Failed("The test page was closed, so nothing was changed.")
    return probe.tapRaw(tuning.aim(Point(node.box.cx, node.box.cy), tuning.width, tuning.height))
  }

  /** How far apart this phone's change reports come while something is moving. Stillness has to last longer than that. */
  private fun cadence(): Long {
    val up = press(RUN)
    probe.sleep(1_100 + tuning.reactionMs)
    val gaps = probe.changes(up).also { note("changes while moving", it.map { t -> t - up }) }.zipWithNext { a, b -> b - a }.filter { it > 0 }.sortedDescending()
    // The longest one can be a hiccup.
    val usual = gaps.getOrNull(1) ?: return tuning.quietMs
    return (usual * 5 / 4 + 10).coerceIn(80, 300)
  }

  /** What a change of page costs with animations, compared to without. */
  private fun animations(): Long {
    fun await(what: (Snapshot) -> Boolean): Boolean {
      val until = probe.now() + 6_000
      while (probe.now() < until) { if (page()?.let(what) == true) return true; probe.sleep(20) }
      return false
    }
    // Android says when a page starts to slide in, not when it is there. The page itself is told, and shows it.
    fun change(): Long? {
      val up = press(NEXT)
      val there = await { find(it, "$MARK $SETTLED") != null }
      val took = (probe.changes(up).lastOrNull() ?: up) - up
      if (!await { find(it, BACK) != null }) throw Failed("The test page didn't open. Try again.")
      press(BACK)
      await { find(it, NEXT) != null }
      settle(150, 1_500)
      note("page change", "$took ms, reported: $there")
      return took.takeIf { there }
    }
    fun best() = listOfNotNull(change(), change()).minOrNull()
    val with = best() ?: return 0
    return try {
      probe.animations(false)
      probe.sleep(200)
      (with - (best() ?: with)).coerceAtLeast(0)
    } finally {
      probe.animations(true)
    }
  }

  companion object {
    /** How the test page names its parts, so they can be told apart from anything else. */
    const val MARK = "oc-calibration"
    const val SETTLED = "settled"
    const val PAD = "oc-pad"
    const val RUN = "oc-run"
    const val NEXT = "oc-next"
    const val BACK = "oc-back"
    const val HOLD_MS = 40L
    private val SPOTS = listOf(0.15 to 0.2, 0.85 to 0.2, 0.5 to 0.5, 0.15 to 0.8, 0.85 to 0.8, 0.35 to 0.6)
  }
}
