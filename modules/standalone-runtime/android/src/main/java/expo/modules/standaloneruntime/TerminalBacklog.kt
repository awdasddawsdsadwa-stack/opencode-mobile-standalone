package expo.modules.standaloneruntime

import java.io.ByteArrayOutputStream

/**
 * What a terminal that opens late needs to look right: the last output, and
 * the modes the program switched on long ago, such as the full screen one.
 * No Android APIs.
 */
class TerminalBacklog(private val keep: Int = 512 * 1024) {
  private var output = ByteArrayOutputStream()
  private val modes = LinkedHashSet<String>()

  fun add(bytes: ByteArray) {
    for (m in MODE.findAll(String(bytes, Charsets.ISO_8859_1))) {
      m.groupValues[1].split(';').forEach { if (m.groupValues[2] == "h") modes += it else modes -= it }
    }
    output.write(bytes)
    if (output.size() <= keep) return
    // Start after a line, so the middle of a colour code isn't printed as text.
    val all = output.toByteArray()
    var from = all.size - keep * 3 / 4
    while (from < all.size && all[from] != '\n'.code.toByte()) from++
    output = ByteArrayOutputStream().apply { write(all, from, all.size - from) }
  }

  /** A full-screen program draws itself again when asked, so its old output would only be in the way. */
  fun replay(): ByteArray {
    val fullScreen = "1049" in modes
    val setup = modes.joinToString("") { "\u001b[?${it}h" }.toByteArray()
    return if (fullScreen) setup else output.toByteArray() + setup
  }

  fun clear() {
    output = ByteArrayOutputStream()
    modes.clear()
  }

  private companion object {
    val MODE = Regex("\u001b\\[\\?([0-9;]+)([hl])")
  }
}
