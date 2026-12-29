package expo.modules.standaloneruntime

import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URI
import java.net.URL
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

object ProxyProbe {
  private const val TRACE_URL = "https://www.cloudflare.com/cdn-cgi/trace"
  private const val FALLBACK_IP_URL = "https://api.ipify.org"
  private const val MAX_CONCURRENCY = 16
  private const val MAX_CANDIDATES = 80

  data class ProbeHit(
    val proxy: String,
    val exitIp: String,
    val latencyMs: Long,
  )

  private fun parseIpFromTrace(body: String): String? {
    for (line in body.lineSequence()) {
      if (line.startsWith("ip=")) {
        val ip = line.removePrefix("ip=").trim()
        if (isValidIp(ip)) return ip
      }
    }
    val trimmed = body.trim()
    return if (isValidIp(trimmed)) trimmed else null
  }

  private fun isValidIp(ip: String): Boolean {
    if (ip.isBlank() || ip.length > 45) return false
    if (ip.contains(".")) {
      val parts = ip.split(".")
      if (parts.size != 4) return false
      return parts.all { p ->
        val n = p.toIntOrNull()
        n != null && n in 0..255
      }
    }
    return ip.contains(":") && ip.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' || it == ':' }
  }

  private fun fetchIp(proxy: Proxy?, urlStr: String, timeoutMs: Int): String? {
    var conn: HttpURLConnection? = null
    return try {
      val url = URL(urlStr)
      conn = (if (proxy != null) url.openConnection(proxy) else url.openConnection()) as HttpURLConnection
      conn.connectTimeout = timeoutMs
      conn.readTimeout = timeoutMs
      conn.instanceFollowRedirects = false
      conn.useCaches = false
      conn.requestMethod = "GET"
      conn.setRequestProperty("User-Agent", "opencode-mobile/1.0")
      conn.setRequestProperty("Connection", "close")
      val code = conn.responseCode
      if (code !in 200..299) return null
      val body = conn.inputStream.bufferedReader().use { r ->
        val buf = CharArray(1024)
        val n = r.read(buf)
        if (n > 0) String(buf, 0, n) else ""
      }
      parseIpFromTrace(body)
    } catch (_: Throwable) {
      null
    } finally {
      runCatching { conn?.disconnect() }
    }
  }

  fun getDirectExitIp(timeoutMs: Int = 3500): String? {
    val clamped = timeoutMs.coerceIn(1000, 10000)
    return fetchIp(null, TRACE_URL, clamped) ?: fetchIp(null, FALLBACK_IP_URL, clamped)
  }

  private fun parseHttpProxy(raw: String): Pair<String, Int>? {
    return try {
      val normalized = if (raw.contains("://")) raw.trim() else "http://${raw.trim()}"
      val uri = URI(normalized)
      val host = uri.host?.takeIf { it.isNotBlank() } ?: return null
      val port = uri.port
      if (port !in 1..65535) return null
      host to port
    } catch (_: Throwable) {
      null
    }
  }

  private fun probeOne(rawProxy: String, excludedIps: Set<String>, timeoutMs: Int): ProbeHit? {
    val (host, port) = parseHttpProxy(rawProxy) ?: return null
    val normalized = "http://$host:$port"
    val proxy = Proxy(Proxy.Type.HTTP, InetSocketAddress(host, port))
    val started = System.currentTimeMillis()
    // Cloudflare trace verifies full HTTPS CONNECT tunneling + valid TLS + real exit IP.
    val ip = fetchIp(proxy, TRACE_URL, timeoutMs) ?: return null
    val elapsed = System.currentTimeMillis() - started
    if (ip in excludedIps) return null
    return ProbeHit(proxy = normalized, exitIp = ip, latencyMs = elapsed)
  }

  /**
   * Concurrently tests candidate HTTP proxies for real HTTPS CONNECT tunneling
   * and returns the fastest working proxy whose exit IP is not in [excludedIps].
   */
  fun findWorkingProxy(
    candidates: List<String>,
    excludedIps: List<String>,
    timeoutMs: Int = 3500,
    maxCandidates: Int = MAX_CANDIDATES,
  ): Map<String, Any?> {
    val excluded = excludedIps.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
    val clampedTimeout = timeoutMs.coerceIn(1200, 10000)
    val list = candidates.asSequence()
      .map { it.trim() }
      .filter { it.isNotEmpty() }
      .distinct()
      .take(maxCandidates.coerceIn(1, 200))
      .toList()

    if (list.isEmpty()) {
      return mapOf(
        "proxy" to null,
        "exitIp" to null,
        "latencyMs" to null,
        "testedCount" to 0,
        "failedProxies" to emptyList<String>(),
      )
    }

    val pool = Executors.newFixedThreadPool(MAX_CONCURRENCY.coerceAtMost(list.size))
    val failed = ConcurrentLinkedQueue<String>()
    val tested = AtomicInteger(0)
    var best: ProbeHit? = null

    try {
      // Probe in waves so we stop early once a fast working proxy is found.
      val waveSize = MAX_CONCURRENCY
      for (start in list.indices step waveSize) {
        val wave = list.subList(start, (start + waveSize).coerceAtMost(list.size))
        val tasks = wave.map { candidate ->
          Callable<ProbeHit?> {
            tested.incrementAndGet()
            val hit = probeOne(candidate, excluded, clampedTimeout)
            if (hit == null) failed.add(candidate)
            hit
          }
        }
        val futures = pool.invokeAll(tasks, (clampedTimeout + 1500).toLong(), TimeUnit.MILLISECONDS)
        val waveHits = mutableListOf<ProbeHit>()
        for (f in futures) {
          if (!f.isCancelled) {
            runCatching { f.get() }.getOrNull()?.let { waveHits.add(it) }
          }
        }
        if (waveHits.isNotEmpty()) {
          best = waveHits.minByOrNull { it.latencyMs }
          break
        }
      }
    } finally {
      pool.shutdownNow()
    }

    return mapOf(
      "proxy" to best?.proxy,
      "exitIp" to best?.exitIp,
      "latencyMs" to best?.latencyMs,
      "testedCount" to tested.get(),
      "failedProxies" to failed.toList(),
    )
  }
}
