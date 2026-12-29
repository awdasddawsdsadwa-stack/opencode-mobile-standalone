package expo.modules.standaloneruntime

import java.io.ByteArrayOutputStream
import java.security.SecureRandom
import java.util.zip.CRC32
import java.util.zip.Deflater

/**
 * A picture of a random number. Models are unreliable about whether they can
 * see images, and an image can get lost on the way to one that can. Reading
 * the number back settles both.
 *
 * Draws and encodes the PNG itself: Android's text drawing isn't set up in the
 * helper process.
 */
object VisionTest {
  private const val DIGITS = 5
  private const val PIXEL = 12
  private const val MARGIN = 3

  // 5x7 dots per digit, one row per entry.
  private val FONT = listOf(
    "01110 10001 10011 10101 11001 10001 01110",
    "00100 01100 00100 00100 00100 00100 01110",
    "01110 10001 00001 00010 00100 01000 11111",
    "11111 00010 00100 00010 00001 10001 01110",
    "00010 00110 01010 10010 11111 00010 00010",
    "11111 10000 11110 00001 00001 10001 01110",
    "00110 01000 10000 11110 10001 10001 01110",
    "11111 00001 00010 00100 01000 01000 01000",
    "01110 10001 10001 01110 10001 10001 01110",
    "01110 10001 10001 01111 00001 00010 01100",
  ).map { it.split(' ') }

  fun newCode(random: SecureRandom = SecureRandom()): String = (1..DIGITS).joinToString("") { random.nextInt(10).toString() }

  /** The digits as rows of dots, true where there is ink. */
  fun dots(code: String): Array<BooleanArray> {
    val width = MARGIN * 2 + code.length * 5 + (code.length - 1) * 2
    val rows = Array(7 + MARGIN * 2) { BooleanArray(width) }
    code.forEachIndexed { i, c ->
      FONT[c - '0'].forEachIndexed { y, line -> line.forEachIndexed { x, bit -> if (bit == '1') rows[MARGIN + y][MARGIN + i * 7 + x] = true } }
    }
    return rows
  }

  fun png(code: String): ByteArray {
    val rows = dots(code)
    val width = rows[0].size * PIXEL
    val height = rows.size * PIXEL
    val raw = ByteArrayOutputStream()
    for (y in 0 until height) {
      raw.write(0)
      for (x in 0 until width) raw.write(if (rows[y / PIXEL][x / PIXEL]) 20 else 255)
    }
    val deflater = Deflater().apply { setInput(raw.toByteArray()); finish() }
    val data = ByteArrayOutputStream()
    val buf = ByteArray(8192)
    while (!deflater.finished()) data.write(buf, 0, deflater.deflate(buf))
    deflater.end()
    val out = ByteArrayOutputStream()
    out.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
    // 8 bits per pixel, greyscale.
    chunk(out, "IHDR", int(width) + int(height) + byteArrayOf(8, 0, 0, 0, 0))
    chunk(out, "IDAT", data.toByteArray())
    chunk(out, "IEND", ByteArray(0))
    return out.toByteArray()
  }

  private fun int(v: Int) = byteArrayOf((v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte())

  private fun chunk(out: ByteArrayOutputStream, type: String, data: ByteArray) {
    val body = type.toByteArray(Charsets.US_ASCII) + data
    out.write(int(data.size))
    out.write(body)
    out.write(int(CRC32().apply { update(body) }.value.toInt()))
  }
}
