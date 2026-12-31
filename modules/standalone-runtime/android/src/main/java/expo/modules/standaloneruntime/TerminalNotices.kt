package expo.modules.standaloneruntime

import java.io.ByteArrayOutputStream

/** Finds the notifications (OSC 9) in what a program prints. They may arrive in pieces. No Android APIs. */
class TerminalNotices {
  private val start = "\u001b]9;".toByteArray()
  private var matched = 0
  private var text: ByteArrayOutputStream? = null
  private var escaped = false

  fun read(bytes: ByteArray): List<String> {
    val out = mutableListOf<String>()
    for (b in bytes) {
      val into = text
      if (into == null) {
        matched = if (b == start[matched]) matched + 1 else if (b == start[0]) 1 else 0
        if (matched == start.size) { matched = 0; escaped = false; text = ByteArrayOutputStream() }
      } else if (b == 7.toByte() || escaped && b == '\\'.code.toByte()) {
        out += into.toString("UTF-8")
        text = null
      } else if (escaped || into.size() > MAX) {
        // Not the end after all, or never one.
        text = null
        matched = 0
      } else if (b == 27.toByte()) {
        escaped = true
      } else {
        into.write(b.toInt())
      }
    }
    // "4;" is a progress bar, which shares the number.
    return out.filter { it.isNotBlank() && !it.startsWith("4;") }
  }

  private companion object { const val MAX = 4096 }
}
