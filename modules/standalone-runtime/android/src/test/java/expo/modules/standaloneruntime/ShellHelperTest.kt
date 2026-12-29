package expo.modules.standaloneruntime

import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** The helper's server and the app's client for it, talking over the real port. */
class ShellHelperTest {
  @get:Rule val tmp = TemporaryFolder()
  private val token = "t".repeat(64)
  private var stopped = false
  private lateinit var server: BridgeServer

  @Before fun start() {
    val shell = ShellHelper.DirectShell("/bin/sh", tmp.root)
    server = BridgeServer(ShellHelper.PORT, token, shell, { mapOf("helper" to true, "version" to "7", "uid" to shell.uid) }, { stopped = true })
    var lastErr: java.net.BindException? = null
    for (attempt in 1..20) {
      try {
        server.start()
        lastErr = null
        break
      } catch (e: java.net.BindException) {
        lastErr = e
        Thread.sleep(100)
      }
    }
    if (lastErr != null) throw lastErr
  }

  @After fun stop() = server.stop()

  @Test fun pingFindsOnlyAHelperThatKnowsOurToken() {
    assertEquals("7", ShellHelper.ping(token)!!.getString("version"))
    assertTrue(ShellHelper.ping(token)!!.getString("uid").startsWith("uid="))
    assertNull(ShellHelper.ping("x".repeat(64)))
    server.stop()
    assertNull(ShellHelper.ping(token))
  }

  @Test fun commandsKeepExitCodesAndOutput() {
    // Octal, because a JVM encodes process arguments in the build machine's locale.
    val res = ShellHelper.exec(token, "echo 'a [exit:1] b'; printf '\\303\\251\\360\\237\\232\\200\\n'; exit 7", 10)
    assertEquals(7, res.exitCode)
    assertEquals("a [exit:1] b\né🚀\n", res.stdout)
    assertEquals(124, ShellHelper.exec(token, "sleep 20", 1).exitCode)
  }

  @Test fun aSlowCommandDoesNotHoldUpOthers() {
    val slow = Thread { ShellHelper.exec(token, "sleep 3", 10) }.apply { start() }
    Thread.sleep(200)
    val started = System.nanoTime()
    assertEquals("quick\n", ShellHelper.exec(token, "echo quick", 5).stdout)
    assertTrue((System.nanoTime() - started) / 1_000_000 < 1_500)
    slow.join()
  }

  @Test fun outputLargerThanTheAppsLimitArrivesWhole() {
    // About the size of a base64 screenshot from a large screen.
    assertEquals(3_000_000, ShellHelper.exec(token, "head -c 3000000 /dev/zero | tr '\\000' x", 20).stdout.trimEnd().length)
  }

  @Test fun writesTextAndReportsFailures() {
    val file = File(tmp.root, "a/b.txt")
    ShellHelper.writeText(token, file.path, "it's \$HOME\n")
    assertEquals("it's \$HOME\n", file.readText())
    assertTrue(runCatching { ShellHelper.writeText(token, "/proc/nope/x", "x") }.isFailure)
  }

  @Test fun aSecondServerCannotTakeThePort() {
    val other = BridgeServer(ShellHelper.PORT, "other", ShellHelper.DirectShell("/bin/sh", tmp.root), { emptyMap() })
    assertTrue(runCatching { other.start() }.isFailure)
    assertNotNull(ShellHelper.ping(token))
  }

  @Test fun theHelperTakesThePortFromTheAppWithoutAGap() {
    val shell = ShellHelper.DirectShell("/bin/sh", tmp.root)
    server.stop()
    var app: BridgeServer? = null
    app = BridgeServer(ShellHelper.PORT, token, shell, { mapOf("helper" to true, "version" to "app") }, { app!!.stop() })
    app.start()
    val helper = BridgeServer(ShellHelper.PORT, token, shell, { mapOf("helper" to true, "version" to "new") })
    try {
      assertTrue(ShellHelper.takeOver(helper, token, 5_000))
      assertEquals("new", ShellHelper.ping(token)!!.getString("version"))
    } finally {
      helper.stop()
      app.stop()
    }
  }

  @Test fun aStrangerOnThePortIsReportedNotFoughtForever() {
    val other = BridgeServer(ShellHelper.PORT, token, ShellHelper.DirectShell("/bin/sh", tmp.root), { emptyMap() })
    assertFalse(ShellHelper.takeOver(other, "wrong token", 500))
  }

  @Test fun shutdownNeedsTheToken() {
    ShellHelper.shutdown("wrong")
    assertFalse(stopped)
    ShellHelper.shutdown(token)
    assertTrue(stopped)
  }

  @Test fun launchCommandQuotesEveryValue() {
    val cmd = ShellHelper.launchCommand("/data/app/~~a==/b/base.apk", "cc.agentlabs.opencode", "tok", "1.0-5")
    assertTrue(cmd.contains("CLASSPATH='/data/app/~~a==/b/base.apk'"))
    assertTrue(cmd.contains("setsid") && cmd.trimEnd().endsWith("&"))
    // Parsed by a real shell with app_process and setsid replaced, the arguments survive.
    val fake = "app_process() { shift 3; printf '%s|' \"\$@\"; }; setsid() { eval \"\$3\"; }; "
    val shown = LocalShell.run("/bin/sh", fake + cmd.substringBefore(" </dev/null").replace("exec app_process", "app_process"), tmp.root, emptyMap(), 5)
    assertEquals("1.0-5|cc.agentlabs.opencode|/data/app/~~a==/b/base.apk|", shown.stdout)
  }
}
