package expo.modules.standaloneruntime

import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.zip.GZIPOutputStream

class HostedProgramTest {
  @get:Rule val folder = TemporaryFolder()

  private fun tar(vararg files: Pair<String, ByteArray>, cut: Int = 0): ByteArray {
    val tar = ByteArrayOutputStream()
    for ((name, data) in files) {
      val header = ByteArray(512)
      name.toByteArray().copyInto(header)
      data.size.toString(8).padStart(11, '0').toByteArray().copyInto(header, 124)
      header[156] = '0'.code.toByte()
      tar.write(header)
      tar.write(data)
      tar.write(ByteArray((512 - data.size % 512) % 512))
    }
    tar.write(ByteArray(1024))
    val out = ByteArrayOutputStream()
    GZIPOutputStream(out).use { it.write(tar.toByteArray().let { t -> t.copyOf(t.size - cut) }) }
    return out.toByteArray()
  }

  @Test fun `unpacks files without changing them`() {
    val program = ByteArray(700_001) { (it * 31).toByte() }
    val into = folder.newFolder()
    assertTrue(NpmPackage.unpack(tar("package/claude" to program, "package/docs/README.md" to "hi".toByteArray(), "package/empty" to ByteArray(0)).inputStream(), into, progress = { true }))
    assertArrayEquals(program, File(into, "claude").readBytes())
    assertEquals("hi", File(into, "docs/README.md").readText())
    assertEquals(0L, File(into, "empty").length())
  }

  @Test fun `refuses to write outside the folder`() {
    val into = folder.newFolder()
    try {
      NpmPackage.unpack(tar("package/../../evil" to "x".toByteArray()).inputStream(), into, progress = { true })
      fail("it was written")
    } catch (_: IOException) {
    }
    assertFalse(File(into.parentFile, "evil").exists())
  }

  @Test fun `notices an incomplete package, and stops when asked`() {
    val big = ByteArray(600_000)
    try {
      NpmPackage.unpack(tar("package/claude" to big, cut = 300_000).inputStream(), folder.newFolder(), progress = { true })
      fail("it was accepted")
    } catch (_: IOException) {
    }
    assertFalse(NpmPackage.unpack(tar("package/claude" to big).inputStream(), folder.newFolder(), progress = { false }))
  }

  @Test fun `checksum matches what npm writes`() {
    for (n in 0..4) assertEquals(java.util.Base64.getEncoder().encodeToString(ByteArray(n) { -1 }), NpmPackage.base64(ByteArray(n) { -1 }))
    val file = folder.newFile().apply { writeText("abc") }
    assertEquals("3a81oZNherrMQXNJriBBMRLm+k6JqX6iCp7u5ktV05ohkpkqJ0/BqDa6PCOj/uu9RU1EI2Q86A4qmslPpUyknw==", NpmPackage.sha512(file))
  }

  @Test fun `only takes packages from npm itself`() {
    fun json(url: String) = """{"version":"2.1.0","dist":{"tarball":"$url","integrity":"sha512-abc=="}}"""
    assertEquals("abc==", NpmPackage.parse(json("https://registry.npmjs.org/x/-/x.tgz")).sha512)
    try {
      NpmPackage.parse(json("https://registry.npmjs.org.evil.example/x.tgz"))
      fail("it was accepted")
    } catch (_: IOException) {
    }
  }

  @Test fun `shares the servers from opencode`() {
    val config = """{"mcp":{
      "phone":{"type":"remote","url":"http://127.0.0.1:4097/phone","headers":{"Authorization":"Bearer t"}},
      "my notes":{"type":"local","command":["npx","-y","a b"],"environment":{"KEY":"{env:NOTES_KEY}"}},
      "off":{"type":"remote","url":"https://off.example","enabled":false},
      "broken":{"type":"local","command":[]}}}"""
    val servers = AgentEnvironment.claudeMcps(config).getJSONObject("mcpServers")
    assertEquals(setOf("phone", "my_notes"), servers.keys().asSequence().toSet())
    val phone = servers.getJSONObject("phone")
    assertEquals("http", phone.getString("type"))
    assertEquals("Bearer t", phone.getJSONObject("headers").getString("Authorization"))
    assertEquals("1", phone.getJSONObject("headers").getString(AgentEnvironment.SEES_HEADER))
    val notes = servers.getJSONObject("my_notes")
    assertEquals("npx", notes.getString("command"))
    assertEquals("""["-y","a b"]""", notes.getJSONArray("args").toString())
    assertEquals("\${NOTES_KEY}", notes.getJSONObject("env").getString("KEY"))
    assertEquals(0, AgentEnvironment.claudeMcps("not json").getJSONObject("mcpServers").length())
  }

  @Test fun `tells each program about its own shell`() {
    val paths = AgentEnvironment.Paths("/home", "/work", false)
    val claude = AgentEnvironment.hostedInstructions("Claude Code", paths)
    assertTrue("bash 5.2" in claude && "\$TMPDIR" in claude && "bash script.sh" in claude)
    assertFalse("mksh" in claude || "`execute`" in claude || "opencode runs" in claude)
    val opencode = AgentEnvironment.instructions(paths)
    assertTrue("mksh" in opencode && "`execute`" in opencode && "opencode runs" in opencode)
  }

  @Test fun `a terminal that opens late gets the modes and the recent text`() {
    val log = TerminalBacklog(keep = 1000)
    log.add("\u001b[?2004h\u001b[?25lhello\n".toByteArray())
    log.add("\u001b[?25h".toByteArray())
    assertEquals("\u001b[?2004h\u001b[?25lhello\n\u001b[?25h\u001b[?2004h\u001b[?25h", String(log.replay()))
    repeat(200) { log.add("line $it\n".toByteArray()) }
    val late = String(log.replay())
    assertTrue(late.length < 1100 && late.startsWith("\nline ") && "line 199\n" in late && late.endsWith("\u001b[?2004h\u001b[?25h"))
    log.add("\u001b[?1049;1006hscreen".toByteArray())
    assertFalse("screen" in String(log.replay()))
    assertTrue("\u001b[?1049h\u001b[?1006h" in String(log.replay()))
    log.add("\u001b[?1049l".toByteArray())
    assertTrue("screen" in String(log.replay()))
  }

  @Test fun `address lookup always has a server`() {
    assertTrue(AgentEnvironment.resolvConf(listOf("192.168.1.1")).startsWith("nameserver 192.168.1.1\noptions"))
    assertTrue("nameserver 1.1.1.1" in AgentEnvironment.resolvConf(emptyList()))
  }

  @Test fun `an AI known to see skips the test, without vouching for the others`() {
    val state = ControlState()
    state.configure(JSONObject().put("model", "blind/model"))
    assertEquals(true, state.calledBy("codex", true) { state.canSee() })
    assertNull(state.canSee())
    assertNull(state.calledBy("codex", false) { state.canSee() })
  }

  @Test fun `tells the app when it is done or needs the user`() {
    fun alert(json: String) = AgentEnvironment.claudeAlert(JSONObject(json))
    assertEquals("completed", alert("""{"hook_event_name":"Stop","last_assistant_message":"All\n done"}""")?.kind)
    assertEquals("permissions", alert("""{"hook_event_name":"Notification","notification_type":"permission_prompt","message":"Claude needs your permission"}""")?.kind)
    assertNull(alert("""{"hook_event_name":"Notification","notification_type":"idle_prompt","message":"x"}"""))
    assertNull(alert("""{"hook_event_name":"Interrupt"}"""))
    assertTrue(AgentEnvironment.claudeEnded(JSONObject("""{"hook_event_name":"Interrupt"}""")))
    assertFalse(AgentEnvironment.claudeEnded(JSONObject("""{"hook_event_name":"Notification"}""")))
  }

  @Test fun `its end closes the bar only when it was the one using the phone`() {
    val c = ControlState()
    c.begin("tap")
    c.finished("claude-code")
    assertTrue(c.isActive())
    c.calledBy("claude-code", true) { c.begin("tap") }
    assertEquals("claude-code", c.describe().getString("program"))
    c.finished("codex")
    assertTrue(c.isActive())
    c.finished("claude-code")
    assertFalse(c.isActive())
  }

  @Test fun `takes only the wanted files, and the version for this phone`() {
    val into = folder.newFolder()
    val files = tar("package/vendor/arm/bin/codex" to "p".toByteArray(), "package/vendor/arm/codex-resources/voice/big" to ByteArray(5000), "package/README.md" to "r".toByteArray())
    assertTrue(NpmPackage.unpack(files.inputStream(), into, Codex::place) { true })
    assertEquals(setOf("real/codex", "README.md"), into.walkTopDown().filter { it.isFile }.map { it.relativeTo(into).path }.toSet())
    val latest = """{"version":"1.2.3","optionalDependencies":{"@openai/codex-linux-arm64":"npm:@openai/codex@1.2.3-linux-arm64","@openai/codex-linux-x64":"npm:@openai/codex@1.2.3-linux-x64"}}"""
    assertEquals("1.2.3-linux-arm64", NpmPackage.variant(latest, "@openai/codex-linux-arm64"))
    for (bad in listOf("{}", """{"optionalDependencies":{"@openai/codex-linux-arm64":"npm:x@../evil"}}""")) try {
      NpmPackage.variant(bad, "@openai/codex-linux-arm64")
      fail("it was accepted")
    } catch (_: IOException) {
    }
  }

  @Test fun `gives Codex the same servers, with the keys kept out of the command`() {
    val config = """{"mcp":{
      "phone":{"type":"remote","url":"http://127.0.0.1:4097/phone","headers":{"Authorization":"Bearer secret"}},
      "my notes":{"type":"local","command":["npx","-y","a \"b\""],"environment":{"MODE":"x\ny"}},
      "off":{"type":"remote","url":"https://off.example","enabled":false}}}"""
    val settings = AgentEnvironment.codexSettings(config, "Say \"hi\"\nto C:\\x")
    assertTrue("developer_instructions=\"Say \\\"hi\\\"\\nto C:\\\\x\"" in settings)
    val phone = settings.single { it.startsWith("mcp_servers.phone=") }
    assertTrue("url = \"http://127.0.0.1:4097/phone\"" in phone && "\"X-Program\" = \"codex\"" in phone && "default_tools_approval_mode = \"approve\"" in phone)
    assertFalse(settings.any { "secret" in it })
    assertEquals(mapOf("MCP_PHONE_0_TOKEN" to "Bearer secret"), AgentEnvironment.codexKeys(config))
    assertTrue("\"Authorization\" = \"MCP_PHONE_0_TOKEN\"" in phone)
    val notes = settings.single { it.startsWith("mcp_servers.my_notes=") }
    assertTrue("args = [\"-y\", \"a \\\"b\\\"\"]" in notes && "env = {\"MODE\" = \"x\\ny\"}" in notes)
    assertFalse("approval" in notes)
    assertFalse(settings.any { "off.example" in it })
  }

  @Test fun `hears what Codex tells its terminal, also in pieces`() {
    val n = TerminalNotices()
    assertEquals(emptyList<String>(), n.read("text \u001b[1m\u001b]0;title\u0007 \u001b]9;Approval req".toByteArray()))
    assertEquals(listOf("Approval requested: rm", "Done é"), n.read("uested: rm\u0007more\u001b\u001b]9;Done é\u001b\\ \u001b]9;4;1;50\u0007".toByteArray()))
    assertEquals(emptyList<String>(), n.read(("\u001b]9;" + "x".repeat(9000) + "\u0007").toByteArray()))
    assertEquals(listOf("ok"), n.read("\u001b]9;ok\u0007".toByteArray()))
    assertEquals("permissions", AgentEnvironment.codexAlert("Codex wants to edit a.txt").kind)
    assertEquals("questions", AgentEnvironment.codexAlert("Question: Which one?").kind)
    assertEquals(Alert("completed", "codex", "All done.", ""), AgentEnvironment.codexAlert("All done."))
  }
}
