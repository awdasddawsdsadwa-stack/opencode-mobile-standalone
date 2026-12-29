package expo.modules.standaloneruntime

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.net.InetSocketAddress
import java.net.Socket

object EgressManager {
  const val WARP_PACKAGE = "com.cloudflare.onedotonedotonedotone"
  const val DEFAULT_WARP_PROXY = "http://127.0.0.1:40000"

  fun isCellularActive(context: Context): Boolean {
    return try {
      val cm = context.applicationContext.getSystemService(ConnectivityManager::class.java)
      val net = cm.activeNetwork ?: return false
      val caps = cm.getNetworkCapabilities(net) ?: return false
      caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) &&
        !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
    } catch (_: Throwable) {
      false
    }
  }

  fun isPortOpen(host: String, port: Int, timeoutMs: Int = 800): Boolean {
    return try {
      Socket().use { s ->
        s.connect(InetSocketAddress(host, port), timeoutMs)
        true
      }
    } catch (_: Throwable) {
      false
    }
  }

  fun checkLocalWarpProxy(proxyUrl: String = DEFAULT_WARP_PROXY): Map<String, Any?> {
    val normalized = proxyUrl.trim().ifBlank { DEFAULT_WARP_PROXY }
    val uri = runCatching { java.net.URI(if (normalized.contains("://")) normalized else "http://$normalized") }.getOrNull()
    val host = uri?.host ?: "127.0.0.1"
    val port = uri?.port?.takeIf { it in 1..65535 } ?: 40000
    val open = isPortOpen(host, port, 800)
    if (!open) {
      return mapOf("reachable" to false, "proxy" to "http://$host:$port", "exitIp" to null, "latencyMs" to null)
    }
    val probe = ProxyProbe.findWorkingProxy(listOf("http://$host:$port"), emptyList(), 3000, 1)
    return mapOf(
      "reachable" to true,
      "proxy" to (probe["proxy"] ?: "http://$host:$port"),
      "exitIp" to probe["exitIp"],
      "latencyMs" to probe["latencyMs"],
    )
  }

  /**
   * Cycles Airplane Mode via the uid=2000 Device Shell so mobile data gets a fresh carrier IP.
   * Returns oldIp, newIp, and whether the IP changed.
   */
  fun cycleAirplaneMode(oldIp: String? = null): Map<String, Any?> {
    if (!AdbShellManager.ensureConnected()) {
      return mapOf(
        "ok" to false,
        "error" to "Device Shell (Wireless ADB) is not connected.",
        "oldIp" to oldIp,
        "newIp" to null,
        "changed" to false,
      )
    }

    val beforeIp = oldIp ?: ProxyProbe.getDirectExitIp(3000)
    val failed = { why: String -> mapOf("ok" to false, "error" to why, "oldIp" to beforeIp, "newIp" to null, "changed" to false) }
    // Older versions have no command for it, and the shell may not send the broadcast that would do it instead.
    val supported = runCatching { AdbShellManager.exec("cmd connectivity help 2>&1 | grep -q airplane-mode", 10).exitCode == 0 }.getOrDefault(false)
    if (!supported) return failed("This Android version doesn't let apps switch airplane mode.")
    // Airplane mode also cuts Wi-Fi, and with it possibly the connection this command came over. So what switches
    // it off again is started first, in a session of its own. Otherwise the phone could stay offline.
    val off = "sleep 4; cmd connectivity airplane-mode disable; sleep 3; cmd connectivity airplane-mode disable"
    val res = runCatching { AdbShellManager.exec("setsid sh -c '$off' </dev/null >/dev/null 2>&1 & sleep 1; cmd connectivity airplane-mode enable", 15) }
    // A lost connection is expected here. A refusal is not.
    if (res.getOrNull()?.let { it.exitCode != 0 } == true) return failed("Android refused to switch airplane mode.")
    Thread.sleep(4_000)

    // Wait for cellular network to come back and fetch the new exit IP.
    var newIp: String? = null
    for (attempt in 1..6) {
      Thread.sleep(1500)
      val ip = ProxyProbe.getDirectExitIp(2500)
      if (!ip.isNullOrBlank()) {
        newIp = ip
        break
      }
    }

    return mapOf(
      "ok" to (newIp != null),
      "oldIp" to beforeIp,
      "newIp" to newIp,
      "changed" to (beforeIp != null && newIp != null && beforeIp != newIp),
      "error" to if (newIp == null) "Network did not return in time." else null,
    )
  }

  /**
   * Restarts the official Cloudflare 1.1.1.1 / WARP app via Device Shell.
   * Note: force-stop preserves the existing WARP registration (does not reset keys).
   */
  fun restartWarpApp(): Map<String, Any?> {
    if (!AdbShellManager.ensureConnected()) {
      return mapOf(
        "ok" to false,
        "error" to "Device Shell (Wireless ADB) is not connected.",
        "exitIp" to null,
      )
    }
    val cmd = """
      if pm path $WARP_PACKAGE >/dev/null 2>&1; then
        am force-stop $WARP_PACKAGE
        sleep 1
        monkey -p $WARP_PACKAGE -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1
        echo "OK"
      else
        echo "MISSING"
      fi
    """.trimIndent()

    val res = runCatching { AdbShellManager.exec(cmd, 30) }.getOrNull()
    val out = res?.stdout?.trim().orEmpty()
    if (!out.contains("OK")) {
      return mapOf(
        "ok" to false,
        "error" to if (out.contains("MISSING")) "Cloudflare 1.1.1.1 (WARP) app is not installed." else "Failed to restart WARP app.",
        "exitIp" to null,
      )
    }
    Thread.sleep(1500)
    val ip = ProxyProbe.getDirectExitIp(3000)
    return mapOf(
      "ok" to true,
      "error" to null,
      "exitIp" to ip,
    )
  }

  /**
   * Resets Cloudflare 1.1.1.1 / WARP registration by clearing app data (`pm clear`)
   * and relaunching the app so a brand-new WireGuard keypair is registered.
   * Requires Device Shell (uid 2000). Note: Android shows onboarding/VPN consent again.
   */
  fun resetWarpRegistration(): Map<String, Any?> {
    if (!AdbShellManager.ensureConnected()) {
      return mapOf(
        "ok" to false,
        "error" to "Device Shell (Wireless ADB) is not connected.",
        "exitIp" to null,
      )
    }
    val cmd = """
      if pm path $WARP_PACKAGE >/dev/null 2>&1; then
        pm clear $WARP_PACKAGE >/dev/null 2>&1
        sleep 1
        monkey -p $WARP_PACKAGE -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1
        echo "OK"
      else
        echo "MISSING"
      fi
    """.trimIndent()

    val res = runCatching { AdbShellManager.exec(cmd, 30) }.getOrNull()
    val out = res?.stdout?.trim().orEmpty()
    if (!out.contains("OK")) {
      return mapOf(
        "ok" to false,
        "error" to if (out.contains("MISSING")) "Cloudflare 1.1.1.1 (WARP) app is not installed." else "Failed to reset WARP registration.",
        "exitIp" to null,
      )
    }
    return mapOf(
      "ok" to true,
      "error" to null,
      "exitIp" to null,
    )
  }
}
