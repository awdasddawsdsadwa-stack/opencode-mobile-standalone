package expo.modules.standaloneruntime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CalibratorTest {
  /** A phone in slow motion: the clock only moves when something takes time. */
  private open class FakePhone(
    val scale: Double = 1.0, val offset: Int = 0, val reaction: Long = 90, val gap: Long = 100, val slide: Long = 400,
  ) : Probe {
    var clock = 10_000L
    var open = false
    var second = false
    var settledAt = 0L
    var moving = true
    var touches = 0
    var spot = Point(0, 0)
    val events = mutableListOf<Long>()
    val outside = mutableListOf<Point>()
    /** Takes effect at this moment, as on a real phone. */
    var later: Pair<Long, () -> Unit>? = null

    private fun tick() { later?.takeIf { clock >= it.first }?.let { later = null; it.second() } }
    override fun now(): Long { tick(); return clock }
    override fun sleep(ms: Long) { clock += ms; tick() }
    override fun show() { clock += 500; open = true }
    override fun hide() { open = false }
    private val pad = Box(40, 300, 680, 1200)
    private val left = Box(40, 1300, 340, 1400)
    private val right = Box(380, 1300, 680, 1400)
    override fun read(): Snapshot {
      clock += 60; tick()
      if (!open) return Snapshot(720, 1612, listOf(ScreenWindow("com.bank", UiNode("button", "Pay", box = Box(0, 0, 720, 1612), clickable = true))))
      val parts = if (second) listOf(UiNode("button", description = Calibrator.BACK, box = left)) else listOf(
        UiNode("view", description = "${Calibrator.PAD} $touches at ${spot.x},${spot.y}", box = pad),
        UiNode("button", description = Calibrator.RUN, box = left), UiNode("button", description = Calibrator.NEXT, box = right),
      )
      return Snapshot(720, 1612, listOf(ScreenWindow("me", UiNode("view", description = Calibrator.MARK + if (second && clock >= settledAt) " ${Calibrator.SETTLED}" else "", box = Box(0, 0, 720, 1612), children = parts))))
    }
    override fun tapRaw(at: Point): Long {
      if (!open) outside.add(at)
      clock += 40
      val hit = Point((at.x * scale).toInt() + offset, (at.y * scale).toInt() + offset)
      val up = clock
      fun page(to: Boolean) { val ms = if (moving) slide else 40; events.add(up + reaction); events.add(up + reaction + ms); settledAt = up + reaction + ms; later = up + reaction to { second = to } }
      when {
        second && left.contains(hit.x, hit.y) -> page(false)
        second -> Unit
        pad.contains(hit.x, hit.y) -> { events.add(up + reaction); later = up + reaction to { touches++; spot = hit } }
        left.contains(hit.x, hit.y) -> (0..8).forEach { events.add(up + reaction + it * gap) }
        right.contains(hit.x, hit.y) -> page(true)
      }
      return up - 40
    }
    override fun changes(from: Long) = events.filter { it in from..clock }.sorted()
    override fun picture(): Boolean { clock += 150; return true }
    override fun animations(on: Boolean) { moving = on }
  }

  @Test fun anOrdinaryPhoneNeedsNoCorrection() {
    val phone = FakePhone()
    val t = Calibrator(phone) { 77 }.run()
    assertTrue(t.straight)
    assertEquals(60, t.readMs)
    assertEquals("from the finger going down", 130, t.reactionMs)
    assertEquals(135, t.quietMs)
    assertTrue("${t.animationMs}", t.animationMs in 300..420)
    assertEquals(77, t.at)
    assertTrue("animations are back", phone.moving)
    assertFalse("the page is closed", phone.open)
  }

  @Test fun skewedTouchesAreCorrected() {
    val t = Calibrator(FakePhone(scale = 0.9, offset = 25)).run()
    assertFalse(t.straight)
    val aim = t.aim(Point(360, 800), 720, 1612)
    assertEquals(360.0, aim.x * 0.9 + 25, 2.0)
    assertEquals(800.0, aim.y * 0.9 + 25, 2.0)
    assertEquals("not for a turned screen", Point(360, 800), t.aim(Point(360, 800), 1612, 720))
  }

  @Test fun aSlowPhoneGetsMoreTime() {
    val t = Calibrator(FakePhone(reaction = 500, gap = 180)).run()
    assertEquals(540, t.reactionMs)
    assertEquals(1_350, t.reactionMaxMs)
    assertEquals(235, t.quietMs)
  }

  @Test fun nothingElseIsEverTouched() {
    // The user leaves in the middle: what is in front now is a bank.
    val phone = object : FakePhone() {
      var reads = 0
      override fun read(): Snapshot { if (++reads == 14) open = false; return super.read() }
    }
    val e = assertThrows(Calibrator.Failed::class.java) { Calibrator(phone).run() }
    assertTrue(e.message, e.message!!.contains("nothing was changed"))
    assertEquals(emptyList<Point>(), phone.outside)
    assertTrue(phone.moving)
  }

  @Test fun aPhoneThatRefusesTouchesSaysSo() {
    val phone = object : FakePhone() { override fun tapRaw(at: Point): Long { clock += 40; return clock } }
    assertTrue(assertThrows(Calibrator.Failed::class.java) { Calibrator(phone).run() }.message!!.contains("USB debugging"))
  }
}
