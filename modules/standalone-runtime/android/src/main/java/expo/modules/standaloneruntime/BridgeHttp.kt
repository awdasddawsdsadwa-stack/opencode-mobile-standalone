package expo.modules.standaloneruntime

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

/** The small slice of HTTP/1.1 the device bridge speaks. No Android APIs. */
object BridgeHttp {
  private const val MAX_HEADER_BYTES = 32_768
  const val MAX_BODY_BYTES = 8 * 1024 * 1024

  class Request(val method: String, val path: String, val headers: Map<String, String>, val body: String)
  class BadRequest(val status: Int, message: String) : Exception(message)

  fun read(input: InputStream): Request? {
    val head = ByteArrayOutputStream()
    var matched = 0
    while (matched < 4) {
      val b = input.read()
      if (b == -1) {
        if (head.size() == 0) return null
        throw BadRequest(400, "Incomplete request")
      }
      head.write(b)
      matched = when {
        b == '\r'.code && (matched == 0 || matched == 2) -> matched + 1
        b == '\n'.code && (matched == 1 || matched == 3) -> matched + 1
        b == '\r'.code -> 1
        else -> 0
      }
      if (head.size() > MAX_HEADER_BYTES) throw BadRequest(431, "Headers too large")
    }
    val lines = head.toString("UTF-8").split("\r\n")
    val parts = lines[0].split(" ")
    if (parts.size < 2) throw BadRequest(400, "Malformed request line")
    val headers = HashMap<String, String>()
    for (line in lines.drop(1)) {
      val i = line.indexOf(':')
      if (i > 0) headers[line.substring(0, i).trim().lowercase()] = line.substring(i + 1).trim()
    }
    if (headers["transfer-encoding"]?.contains("chunked", true) == true) throw BadRequest(411, "Content-Length required")
    val length = headers["content-length"]?.let { it.toIntOrNull() ?: throw BadRequest(400, "Bad Content-Length") } ?: 0
    if (length < 0) throw BadRequest(400, "Bad Content-Length")
    if (length > MAX_BODY_BYTES) throw BadRequest(413, "Body larger than $MAX_BODY_BYTES bytes")
    val buf = ByteArray(length)
    var read = 0
    while (read < length) {
      val n = input.read(buf, read, length - read)
      if (n <= 0) throw BadRequest(400, "Body shorter than Content-Length")
      read += n
    }
    return Request(parts[0].uppercase(), parts[1].substringBefore('?'), headers, String(buf, Charsets.UTF_8))
  }

  /**
   * Loopback is not private on Android: every installed app, and any web page
   * in the browser, can reach this port. The token stops other apps. The Host
   * and Origin checks stop web pages (DNS rebinding and plain cross-site
   * POSTs), which also could not know the token.
   */
  fun reject(req: Request, token: String, port: Int): Pair<Int, String>? {
    val host = req.headers["host"].orEmpty().lowercase()
    if (host != "127.0.0.1:$port" && host != "localhost:$port") return 403 to "Forbidden host"
    if (req.headers.containsKey("origin")) return 403 to "Browser requests are not allowed"
    val given = req.headers["authorization"].orEmpty()
    if (!MessageDigest.isEqual(given.toByteArray(), "Bearer $token".toByteArray())) return 401 to "Missing or wrong bridge token"
    return null
  }

  private val REASONS = mapOf(
    200 to "OK", 202 to "Accepted", 400 to "Bad Request", 401 to "Unauthorized", 403 to "Forbidden",
    404 to "Not Found", 405 to "Method Not Allowed", 411 to "Length Required", 413 to "Payload Too Large",
    431 to "Request Header Fields Too Large", 500 to "Internal Server Error", 503 to "Service Unavailable",
  )

  fun write(out: OutputStream, status: Int, contentType: String, body: String) {
    val bytes = body.toByteArray(Charsets.UTF_8)
    val head = "HTTP/1.1 $status ${REASONS[status] ?: "Error"}\r\n" +
      "Content-Type: $contentType\r\n" +
      "Content-Length: ${bytes.size}\r\n" +
      "Connection: close\r\n\r\n"
    out.write(head.toByteArray(Charsets.US_ASCII))
    out.write(bytes)
    out.flush()
  }
}
