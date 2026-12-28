package expo.modules.standaloneruntime

import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** One-off commands in the app sandbox. No Android APIs. */
object LocalShell {
  private const val MAX_BYTES = 512 * 1024

  fun run(shell: String, command: String, dir: File, env: Map<String, String>, timeoutSec: Long, maxBytes: Int = MAX_BYTES): ShellResult {
    val pb = ProcessBuilder(shell, "-c", command).directory(dir)
    pb.environment().putAll(env)
    val proc = pb.start()
    proc.outputStream.close()
    val out = StringBuilder()
    val err = StringBuilder()
    // Drain both pipes at once: reading one to the end first deadlocks as
    // soon as the other fills its 64 KB buffer.
    val readers = listOf(proc.inputStream to out, proc.errorStream to err).map { (stream, sink) ->
      thread(isDaemon = true) { drain(stream, sink, maxBytes) }
    }
    val finished = proc.waitFor(timeoutSec, TimeUnit.SECONDS)
    if (!finished) proc.destroyForcibly()
    // A background child can keep the pipe open after the shell exits.
    readers.forEach { it.join(1000) }
    val stderr = synchronized(err) { err.toString() }
    return ShellResult(
      if (finished) proc.exitValue() else 124,
      synchronized(out) { out.toString() },
      if (finished) stderr else "$stderr\n[timed out after ${timeoutSec}s]",
    )
  }

  private fun drain(stream: InputStream, sink: StringBuilder, maxBytes: Int) {
    val decoder = Utf8Stream()
    val buf = ByteArray(8192)
    var total = 0
    try {
      while (true) {
        val n = stream.read(buf)
        if (n < 0) break
        total += n
        if (total <= maxBytes) synchronized(sink) { sink.append(decoder.decode(buf, n)) }
      }
    } catch (_: Throwable) {
    }
    if (total > maxBytes) synchronized(sink) { sink.append("\n[output cut at ${maxBytes / 1024} KB]\n") }
  }
}

/** Decodes UTF-8 arriving in arbitrary chunks without splitting characters at the seams. */
class Utf8Stream {
  private val decoder = Charsets.UTF_8.newDecoder()
    .onMalformedInput(CodingErrorAction.REPLACE)
    .onUnmappableCharacter(CodingErrorAction.REPLACE)
  private var pending = ByteArray(0)

  fun decode(bytes: ByteArray, length: Int = bytes.size): String {
    val input = ByteBuffer.allocate(pending.size + length)
    input.put(pending).put(bytes, 0, length).flip()
    val out = CharBuffer.allocate(input.remaining() + 1)
    decoder.decode(input, out, false)
    pending = ByteArray(input.remaining()).also { input.get(it) }
    out.flip()
    return out.toString()
  }
}
