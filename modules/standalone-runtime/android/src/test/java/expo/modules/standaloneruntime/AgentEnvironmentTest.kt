package expo.modules.standaloneruntime

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AgentEnvironmentTest {
  @get:Rule val tmp = TemporaryFolder()

  private val url = "http://127.0.0.1:4097/mcp"

  @Test fun tokenIsCreatedOnceAndReused() {
    val file = File(tmp.root, "home/.bridge-token")
    val first = AgentEnvironment.loadOrCreateToken(file)
    assertTrue(first.matches(Regex("[0-9a-f]{64}")))
    assertEquals(first, AgentEnvironment.loadOrCreateToken(file))
  }

  @Test fun managedBlockNeverTouchesUserText() {
    val mine = "# My rules\n\nAlways use tabs.\n"
    val once = AgentEnvironment.upsertManagedBlock(mine, "v1")
    assertTrue(once.startsWith("# My rules\n\nAlways use tabs."))
    val edited = once + "\nAdded later.\n"
    val twice = AgentEnvironment.upsertManagedBlock(edited, "v2")
    assertTrue(twice.contains("Always use tabs.") && twice.contains("Added later.") && twice.contains("v2"))
    assertFalse(twice.contains("v1"))
    assertEquals(twice, AgentEnvironment.upsertManagedBlock(twice, "v2"))
  }

  @Test fun legacyFileIsReplacedOnlyWhenUnedited() {
    val legacy = "# OpenCode Standalone Android Environment\n\nold text\n- Batch related checks into one shell command instead of multiple round-trips."
    assertFalse(AgentEnvironment.upsertManagedBlock(legacy, "new").contains("old text"))
    assertFalse(AgentEnvironment.isLegacyGenerated("$legacy\n\nMy own note"))
    assertFalse(AgentEnvironment.isLegacyGenerated("# My project"))
  }

  @Test fun brokenConfigIsNeverOverwritten() {
    val result = AgentEnvironment.mergeConfig("{ \"provider\": { oops", url, "t")
    assertTrue(result is AgentEnvironment.ConfigResult.Invalid)
    assertTrue(AgentEnvironment.mergeConfig("{\"mcp\": []}", url, "t") is AgentEnvironment.ConfigResult.Invalid)
  }

  @Test fun configMergeKeepsUserSettings() {
    val existing = """{"provider":{"x":{"key":"k"}},"mcp":{"mine":{"type":"local","command":["a"]},"android_device":{"type":"remote","url":"$url","enabled":false}}}"""
    val merged = AgentEnvironment.mergeConfig(existing, url, "tok") as AgentEnvironment.ConfigResult.Write
    val root = JSONObject(merged.content)
    assertEquals("k", root.getJSONObject("provider").getJSONObject("x").getString("key"))
    assertTrue(root.getJSONObject("mcp").has("mine"))
    val device = root.getJSONObject("mcp").getJSONObject("android_device")
    assertFalse("the user's off switch survives", device.getBoolean("enabled"))
    assertEquals("Bearer tok", device.getJSONObject("headers").getString("Authorization"))
    assertTrue(AgentEnvironment.mergeConfig(merged.content, url, "tok") is AgentEnvironment.ConfigResult.Unchanged)
  }

  @Test fun togglingAnMcpKeepsHeadersAndEnvironment() {
    val before = """{"mcp":{"a":{"type":"remote","url":"http://x","enabled":true,"headers":{"Authorization":"s"}}}}"""
    val after = JSONObject(AgentEnvironment.upsertMcp(before, "a", "remote", "http://x", false)).getJSONObject("mcp").getJSONObject("a")
    assertFalse(after.getBoolean("enabled"))
    assertEquals("s", after.getJSONObject("headers").getString("Authorization"))
  }

  @Test fun commandLinesRoundTripThroughTheSettingsScreen() {
    assertEquals(listOf("sh", "-c", "echo hi there", "a b"), AgentEnvironment.splitCommand("sh -c \"echo hi there\" 'a b'"))
    val json = AgentEnvironment.upsertMcp(null, "l", "local", "sh -c \"echo hi there\"", true)
    assertEquals("sh -c \"echo hi there\"", AgentEnvironment.parseMcps(json).single()["target"])
  }

  @Test fun instructionsStayShort() {
    // Sent with every request, so length is a running cost.
    val text = AgentEnvironment.instructions(AgentEnvironment.Paths("/h", "/w", false))
    assertTrue("instructions are ${text.length} chars", text.length < 3_500)
    assertTrue(text.contains("can NOT see `/w`"))
  }
}
