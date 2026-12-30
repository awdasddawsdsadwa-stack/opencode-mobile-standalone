package expo.modules.standaloneruntime

import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Looks for model servers on the user's own network. Only when they ask, and only at the ports given. */
object LanScan {
  /** "http://192.168.1.20:11434" for every open port, in order of address. */
  fun find(ports: List<Int>, own: List<String> = ownAddresses(), timeoutMs: Int = 700): List<String> {
    val targets = own.flatMap { hosts(it) }.distinct().flatMap { host -> ports.map { host to it } }
    if (targets.isEmpty()) return emptyList()
    val pool = Executors.newFixedThreadPool(96)
    try {
      return pool.invokeAll(targets.map { (host, port) -> Callable { if (isOpen(host, port, timeoutMs)) "http://$host:$port" else null } }, 20, TimeUnit.SECONDS)
        .mapNotNull { f -> if (f.isCancelled) null else runCatching { f.get() }.getOrNull() }
    } finally {
      pool.shutdownNow()
    }
  }

  private fun isOpen(host: String, port: Int, timeoutMs: Int) = runCatching { Socket().use { it.connect(InetSocketAddress(host, port), timeoutMs) } }.isSuccess

  /** The other addresses of a home network, where only the last number differs. */
  fun hosts(own: String): List<String> = own.substringBeforeLast('.').let { net -> (1..254).map { "$net.$it" } } - own

  /** Of Wi-Fi and cable. Not of mobile data or a VPN, whose neighbours are strangers. */
  private fun ownAddresses(): List<String> = NetworkInterface.getNetworkInterfaces().toList()
    .filter { it.isUp && !it.isLoopback && !it.isPointToPoint && NOT_HOME.none { name -> it.name.startsWith(name) } }
    .flatMap { it.inetAddresses.toList() }.filter { it is Inet4Address && it.isSiteLocalAddress }.mapNotNull { it.hostAddress }

  private val NOT_HOME = listOf("rmnet", "ccmni", "tun", "ppp", "wwan", "dummy")
}
