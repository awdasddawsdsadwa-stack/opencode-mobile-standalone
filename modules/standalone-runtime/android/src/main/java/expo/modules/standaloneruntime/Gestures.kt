package expo.modules.standaloneruntime

import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

data class Point(val x: Int, val y: Int)

/**
 * Anything fingers can do: each finger follows its own [paths] entry, all at
 * the same time. A tap is one finger that doesn't move.
 */
class Gesture(val paths: List<List<Point>>, val moveMs: Long, val holdBeforeMs: Long = 0, val holdAfterMs: Long = 0, val times: Int = 1) {

  /** Where [finger] is when [progress] (0 to 1) of the movement is done, at an even speed along its path. */
  fun at(finger: Int, progress: Double): Point {
    val path = paths[finger]
    val lengths = path.zipWithNext { a, b -> hypot((b.x - a.x).toDouble(), (b.y - a.y).toDouble()) }
    var left = lengths.sum() * progress.coerceIn(0.0, 1.0)
    lengths.forEachIndexed { i, length ->
      if (left <= length && length > 0) {
        val t = left / length
        return Point((path[i].x + (path[i + 1].x - path[i].x) * t).roundToInt(), (path[i].y + (path[i + 1].y - path[i].y) * t).roundToInt())
      }
      left -= length
    }
    return path.last()
  }

  companion object {
    const val MAX_FINGERS = 5

    fun tap(at: Point, times: Int = 1, holdMs: Long = 40) = Gesture(listOf(listOf(at)), 0, holdBeforeMs = holdMs, times = times)

    /** Rests before lifting, or the list keeps flying and the next look is out of date. */
    fun swipe(from: Point, to: Point, ms: Long = 250) = Gesture(listOf(listOf(from, to)), ms, holdAfterMs = 60)

    /** Picks the thing up first, as for moving an icon. */
    fun drag(from: Point, to: Point) = Gesture(listOf(listOf(from, to)), 600, holdBeforeMs = 650, holdAfterMs = 250)

    /** Two fingers on a diagonal through the middle of [area]. [zoom] above 1 spreads them. */
    fun pinch(area: Box, zoom: Double): Gesture {
      val far = minOf(area.width, area.height) * 0.38
      val near = far / maxOf(zoom, 1 / zoom).coerceIn(1.2, 6.0)
      val (from, to) = if (zoom >= 1) near to far else far to near
      return Gesture(listOf(135.0, -45.0).map { a -> listOf(polar(area, from, a), polar(area, to, a)) }, 450, holdAfterMs = 60)
    }

    fun rotate(area: Box, degrees: Double): Gesture {
      val radius = minOf(area.width, area.height) * 0.3
      val turn = degrees.coerceIn(-180.0, 180.0)
      return Gesture(listOf(180.0, 0.0).map { a -> (0..12).map { polar(area, radius, a + turn * it / 12) } }, 600, holdAfterMs = 60)
    }

    /** The same movement with [fingers] fingers side by side. */
    fun together(from: Point, to: Point, fingers: Int, gap: Int, ms: Long = 250): Gesture {
      val sideways = kotlin.math.abs(to.x - from.x) > kotlin.math.abs(to.y - from.y)
      return Gesture(
        (0 until fingers).map { i ->
          val o = ((i - (fingers - 1) / 2.0) * gap).roundToInt()
          if (sideways) listOf(Point(from.x, from.y + o), Point(to.x, to.y + o)) else listOf(Point(from.x + o, from.y), Point(to.x + o, to.y))
        },
        ms, holdAfterMs = 60,
      )
    }

    private fun polar(area: Box, radius: Double, degrees: Double): Point {
      val a = Math.toRadians(degrees)
      return Point((area.cx + radius * cos(a)).roundToInt(), (area.cy + radius * sin(a)).roundToInt())
    }
  }
}
