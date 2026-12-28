package expo.modules.standaloneruntime

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Runs the real tool commands through a local POSIX shell (mksh when present, as on Android). */
class HostShell(var connected: Boolean = true) : DeviceShell {
  private val sh = listOf("/usr/bin/mksh", "/bin/mksh", "/bin/sh").first { File(it).exists() }
  override fun ensureConnected() = connected
  override fun status() = mapOf<String, Any?>("uid" to "uid=2000(shell)", "lastError" to null)
  override fun exec(command: String, timeoutSec: Int) = LocalShell.run(sh, command, File("/"), emptyMap(), timeoutSec.toLong())
  override fun push(bytes: ByteArray, remotePath: String) = File(remotePath).writeBytes(bytes)
}

class DeviceToolsTest {
  @get:Rule val tmp = TemporaryFolder()
  private val shell = HostShell()
  private val tools = DeviceTools(shell)
  private lateinit var dir: String

  @Before fun setUp() { dir = tmp.root.absolutePath }

  private fun call(name: String, vararg args: Pair<String, Any>): Pair<Boolean, String> {
    val res = tools.call(name, JSONObject(args.toMap()))
    return res.getBoolean("isError") to res.getJSONArray("content").getJSONObject(0).optString("text")
  }

  @Test fun shellReportsExitCodesTimeoutsAndCwd() {
    assertEquals(false to "hi\n", call("device_shell", "command" to "echo hi"))
    val (failed, text) = call("device_shell", "command" to "echo out; echo err >&2; exit 3")
    assertTrue(failed && text.contains("out") && text.contains("err") && text.endsWith("[exit 3]"))
    assertEquals(dir, call("device_shell", "command" to "pwd -P", "cwd" to dir).second.trim())
    assertTrue(call("device_shell", "command" to "sleep 5", "timeout_seconds" to 1).second.contains("timed out after 1s"))
    assertTrue(call("device_shell", "command" to "x", "cwd" to "$dir/nope").first)
  }

  @Test fun writeReadEditHandleAwkwardContent() {
    val path = "$dir/sub dir/it's \$HOME.txt"
    val body = "line 'one'\n\$HOME `id` \"two\"\nünïcödé 🚀\n"
    assertFalse(call("device_write_file", "path" to path, "content" to body).first)
    assertEquals(body, File(path).readText())
    assertEquals(body.trimEnd(), call("device_read_file", "path" to path).second)
    assertFalse(call("device_edit_file", "path" to path, "old_text" to "`id`", "new_text" to "ok").first)
    assertEquals(body.replace("`id`", "ok"), File(path).readText())
  }

  @Test fun largeWritesAreNotLimitedByShellArguments() {
    val body = "x".repeat(400_000)
    assertFalse(call("device_write_file", "path" to "$dir/big", "content" to body).first)
    assertEquals(400_000L, File("$dir/big").length())
  }

  @Test fun editRefusesToGuess() {
    File(dir, "f").writeText("a\na\n")
    assertTrue(call("device_edit_file", "path" to "$dir/f", "old_text" to "zzz", "new_text" to "b").second.contains("not found"))
    assertTrue(call("device_edit_file", "path" to "$dir/f", "old_text" to "a", "new_text" to "b").second.contains("2 times"))
    assertEquals("a\na\n", File(dir, "f").readText())
    assertFalse(call("device_edit_file", "path" to "$dir/f", "old_text" to "a", "new_text" to "b", "replace_all" to true).first)
    assertEquals("b\nb\n", File(dir, "f").readText())
  }

  @Test fun binaryFilesAreNotReadOrEditedAsText() {
    File(dir, "bin").writeBytes(byteArrayOf(1, 0, 2, 0, 3))
    assertTrue(call("device_read_file", "path" to "$dir/bin").second.contains("binary"))
    File(dir, "latin1").writeBytes(byteArrayOf('a'.code.toByte(), 0xE9.toByte(), '\n'.code.toByte()))
    assertTrue(call("device_edit_file", "path" to "$dir/latin1", "old_text" to "a", "new_text" to "b").second.contains("not plain UTF-8"))
    assertEquals(3L, File(dir, "latin1").length())
  }

  @Test fun longFilesArePaged() {
    File(dir, "long").writeText((1..1000).joinToString("\n", postfix = "\n") { "row $it" })
    val first = call("device_read_file", "path" to "$dir/long", "limit" to 10).second
    assertTrue(first.startsWith("row 1\n") && first.contains("lines 1-10 of 1000. Continue with offset=11"))
    assertTrue(call("device_read_file", "path" to "$dir/long", "offset" to 991, "limit" to 10).second.endsWith("row 1000"))
    assertTrue(call("device_read_file", "path" to "$dir/none").second.contains("does not exist"))
    File(dir, "empty").writeText("")
    assertEquals("(empty file)", call("device_read_file", "path" to "$dir/empty").second)
  }

  @Test fun searchFindsNamesAndText() {
    File(dir, "a.json").writeText("{\"Needle\": 1}\n")
    File(dir, "b.txt").writeText("needle\n")
    assertTrue(call("device_search", "path" to dir, "name" to "*.JSON").second.endsWith("a.json"))
    val hits = call("device_search", "path" to dir, "text" to "needle").second
    assertTrue(hits.contains("a.json:1:") && hits.contains("b.txt:1:"))
    assertFalse(call("device_search", "path" to dir, "text" to "needle", "name" to "*.txt").second.contains("a.json"))
    assertTrue(call("device_search", "path" to dir, "text" to "absent").second.startsWith("No matches"))
    assertTrue(call("device_search", "path" to dir).first)
  }

  @Test fun outputIsCutInTheMiddle() {
    val cut = DeviceTools.truncate("A".repeat(40_000) + "END")
    assertTrue(cut.length < 31_000 && cut.startsWith("AAA") && cut.endsWith("END") && cut.contains("characters cut"))
  }

  @Test fun disconnectedToolsSayWhatToDo() {
    shell.connected = false
    val (failed, text) = call("device_shell", "command" to "id")
    assertTrue(failed && text.contains("Settings > Phone access"))
    assertFalse("status itself is not an error", call("device_status").first)
  }

  @Test fun packageNamesCannotInjectShell() {
    assertTrue(call("device_logcat", "package" to "a; rm -rf /").second.contains("not a package name"))
  }

  @Test fun protocolBasics() {
    fun rpc(body: String) = tools.handle(body)
    assertEquals(400, rpc("nope").first)
    assertEquals(202 to "", rpc("""{"jsonrpc":"2.0","method":"notifications/initialized"}"""))
    val init = JSONObject(rpc("""{"id":0,"method":"initialize","params":{"protocolVersion":"2025-11-25"}}""").second)
    assertEquals("2025-11-25", init.getJSONObject("result").getString("protocolVersion"))
    assertEquals(0, init.getInt("id"))
    val unknown = JSONObject(rpc("""{"id":"x","method":"server/discover"}""").second)
    assertEquals(-32601, unknown.getJSONObject("error").getInt("code"))
    val list = JSONObject(rpc("""{"id":1,"method":"tools/list"}""").second).getJSONObject("result").getJSONArray("tools")
    assertEquals(9, list.length())
    // Every tool and argument must be in the instructions: on opencode 2.x that is all the model sees.
    for (i in 0 until list.length()) {
      val tool = list.getJSONObject(i)
      val line = DeviceTools.INSTRUCTIONS.lines().single { it.contains(tool.getString("name") + "(") }
      tool.getJSONObject("inputSchema").getJSONObject("properties").keys().forEach { assertTrue("$it in $line", line.contains(it)) }
    }
  }
}
