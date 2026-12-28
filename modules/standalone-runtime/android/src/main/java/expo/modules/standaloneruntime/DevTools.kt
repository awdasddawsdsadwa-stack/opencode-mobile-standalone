package expo.modules.standaloneruntime

import android.content.Context

/**
 * The developer tools bundle shipped in the APK (see scripts/re-tools). It has
 * to live in /data/local/tmp and run as uid 2000: Android doesn't let an app
 * execute files it unpacked itself.
 */
object DevTools {
  private const val DEST = "/data/local/tmp/re-tools"

  private fun installer(context: Context): String? =
    runCatching { context.assets.open("re-tools-install.sh").bufferedReader().use { it.readText() } }.getOrNull()

  fun status(context: Context): Map<String, Any?> {
    val connected = AdbShellManager.isConnected()
    val installed = connected &&
      runCatching { AdbShellManager.exec("[ -x $DEST/bin/git ]", 10).exitCode == 0 }.getOrDefault(false)
    return mapOf("bundled" to (installer(context) != null), "connected" to connected, "installed" to installed)
  }

  fun install(context: Context): Map<String, Any?> {
    val script = installer(context) ?: throw IllegalStateException("This build does not include the developer tools bundle")
    check(AdbShellManager.ensureConnected()) { "Pair phone access first" }
    val remote = "/data/local/tmp/install-re-tools.sh"
    AdbShellManager.push(script.toByteArray(), remote)
    val res = AdbShellManager.exec("sh $remote", DeviceTools.MAX_TIMEOUT_SEC)
    check(res.exitCode == 0) { DeviceTools.formatResult(res).trim().lines().takeLast(3).joinToString("\n").ifEmpty { "Install failed" } }
    return status(context)
  }
}
