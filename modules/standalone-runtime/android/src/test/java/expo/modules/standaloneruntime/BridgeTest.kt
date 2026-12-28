package expo.modules.standaloneruntime

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File

class BridgeTest {
  private fun parse(raw: String) = BridgeHttp.read(ByteArrayInputStream(raw.toByteArray()))!!
  private fun req(vararg headers: String) = parse("POST /mcp HTTP/1.1\r\n" + headers.joinToString("") { "$it\r\n" } + "\r\n")

  @Test fun onlyAuthorisedLocalClientsGetThrough() {
    val host = "Host: 127.0.0.1:4097"
    val auth = "Authorization: Bearer secret"
    assertNull(BridgeHttp.reject(req(host, auth), "secret", 4097))
    assertEquals(401, BridgeHttp.reject(req(host), "secret", 4097)!!.first)
    assertEquals(401, BridgeHttp.reject(req(host, "Authorization: Bearer secre"), "secret", 4097)!!.first)
    assertEquals("web page", 403, BridgeHttp.reject(req(host, auth, "Origin: https://evil.example"), "secret", 4097)!!.first)
    assertEquals("DNS rebinding", 403, BridgeHttp.reject(req("Host: evil.example:4097", auth), "secret", 4097)!!.first)
  }

  @Test fun parsesBodiesByByteLength() {
    val body = "é🚀"
    assertEquals(body, parse("POST /x?y=1 HTTP/1.1\r\nContent-Length: ${body.toByteArray().size}\r\n\r\n$body").body)
    assertEquals("/x", parse("POST /x?y=1 HTTP/1.1\r\n\r\n").path)
  }

  @Test fun badRequestsAreRejectedNotGuessed() {
    fun status(raw: String) = try { parse(raw); 200 } catch (e: BridgeHttp.BadRequest) { e.status }
    assertEquals(413, status("POST / HTTP/1.1\r\nContent-Length: 99999999\r\n\r\n"))
    assertEquals(411, status("POST / HTTP/1.1\r\nTransfer-Encoding: chunked\r\n\r\n"))
    assertEquals(400, status("POST / HTTP/1.1\r\nContent-Length: 10\r\n\r\nabc"))
    assertEquals(400, status("POST / HTTP/1.1\r\nContent-Length: -1\r\n\r\n"))
  }

  @Test fun utf8SurvivesChunkBoundaries() {
    val decoder = Utf8Stream()
    val out = StringBuilder()
    "aé🚀z".toByteArray().forEach { out.append(decoder.decode(byteArrayOf(it))) }
    assertEquals("aé🚀z", out.toString())
  }

  @Test(timeout = 20_000) fun bigStderrDoesNotDeadlockAndTimeoutsKill() {
    val res = LocalShell.run("/bin/sh", "i=0; while [ \$i -lt 4000 ]; do echo 'a long line of error output, padded padded padded' >&2; i=\$((i+1)); done; echo done", File("/"), emptyMap(), 15)
    assertEquals("done\n", res.stdout)
    assertTrue(res.stderr.length > 150_000)
    assertEquals(124, LocalShell.run("/bin/sh", "sleep 30", File("/"), emptyMap(), 1).exitCode)
  }
}
