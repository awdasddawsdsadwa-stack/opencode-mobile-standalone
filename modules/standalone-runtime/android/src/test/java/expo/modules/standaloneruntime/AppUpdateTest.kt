package expo.modules.standaloneruntime

import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdateTest {
  private val data = ByteArray(700_000) { (it * 31 % 251).toByte() }
  private val ranges = mutableListOf<Int?>()
  private var cutFirst = false
  private var ignoreRange = false
  private val part = File.createTempFile("update", ".part").apply { delete() }
  private val server = ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))

  init {
    thread(isDaemon = true) { runCatching { while (true) server.accept().use(::answer) } }
  }

  private fun answer(socket: java.net.Socket) {
    val lines = generateSequence(socket.getInputStream().bufferedReader()::readLine).takeWhile { it.isNotEmpty() }.toList()
    val out = socket.getOutputStream()
    if (" /app.apk " !in lines.first()) return out.write("HTTP/1.1 404 Gone\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
    val range = lines.firstOrNull { it.startsWith("Range:", true) }?.substringAfter("bytes=")?.removeSuffix("-")?.toInt()
    ranges += range
    val from = if (ignoreRange) 0 else range ?: 0
    val cut = cutFirst && ranges.size == 1
    out.write("HTTP/1.1 ${if (from > 0) "206 Partial" else "200 OK"}\r\nContent-Length: ${data.size - from}\r\nConnection: close\r\n\r\n".toByteArray())
    out.write(data, from, if (cut) 300_000 else data.size - from)
    out.flush()
  }

  private fun url(path: String) = "http://127.0.0.1:${server.localPort}$path"

  @After fun stop() {
    server.close()
    part.delete()
  }

  @Test fun aCutConnectionCarriesOnWhereItStopped() {
    cutFirst = true
    assertTrue(AppUpdate.fetch(url("/app.apk"), part, 1) { _, _ -> true })
    assertArrayEquals(data, part.readBytes())
    assertEquals(2, ranges.size)
    assertTrue(ranges[1]!! > 0)
  }

  @Test fun aServerThatCannotContinueStartsOver() {
    ignoreRange = true
    part.writeBytes(ByteArray(1000))
    assertTrue(AppUpdate.fetch(url("/app.apk"), part, 1) { _, _ -> true })
    assertArrayEquals(data, part.readBytes())
  }

  @Test fun progressEndsAtTheFullSize() {
    val seen = mutableListOf<Pair<Long, Long>>()
    AppUpdate.fetch(url("/app.apk"), part, 1) { done, total -> seen += done to total; true }
    assertEquals(data.size.toLong() to data.size.toLong(), seen.last())
  }

  @Test fun cancellingStops() {
    assertFalse(AppUpdate.fetch(url("/app.apk"), part, 1) { _, _ -> false })
  }

  @Test fun aMissingFileFailsWithTheReason() {
    val e = assertThrows(IOException::class.java) { AppUpdate.fetch(url("/gone"), part, 1) { _, _ -> true } }
    assertEquals("the server answered 404", e.message)
  }
}
