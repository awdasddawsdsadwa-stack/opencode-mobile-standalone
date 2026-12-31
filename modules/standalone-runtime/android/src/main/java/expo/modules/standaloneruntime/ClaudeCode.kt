package expo.modules.standaloneruntime

import android.content.Context
import java.io.File

/** Anthropic's Claude Code. It needs musl's loader, which Android doesn't have. */
object ClaudeCode : HostedProgram("claude-code", "Claude Code") {
  override val helpers = listOf("libmuslld.so")
  override val spaceNeededMb = 700
  override fun newest() = NpmPackage.parse(read("https://registry.npmjs.org/@anthropic-ai/claude-code-linux-arm64-musl/latest"))
  override fun program(app: Context) = File(installed(app), "claude")
  override fun ownFiles(home: File) = listOf(File(home, ".claude")) + home.listFiles().orEmpty().filter { it.name.startsWith(".claude.json") }

  override fun command(app: Context, dir: File, resume: Boolean): List<String> {
    val token = OpenCodeServerService.bridgeToken(app)
    val mcp = secret(app, "mcp.json", AgentEnvironment.claudeMcps(opencodeConfig(app)).toString())
    val settings = secret(app, "settings.json", AgentEnvironment.claudeSettings(AdbShellBridgeServer.BRIDGE_PORT, token).toString())
    val instructions = File(root(app), "instructions.md").apply { writeText(AgentEnvironment.hostedInstructions(title, paths(app, dir))) }
    return listOf(
      lib(app, "libmuslld.so").path, "--mcp-config", mcp.path, "--append-system-prompt-file", instructions.path, "--settings", settings.path,
    ) + if (resume) listOf("--continue") else emptyList()
  }

  override fun environment(app: Context) = mapOf(
    "CLAUDE_CODE_SHELL" to lib(app, "libbash.so").path,
    // Android has no /tmp.
    "CLAUDE_CODE_TMPDIR" to OpenCodeServerService.sandboxEnv(app).getValue("TMPDIR"),
    "LOADER_PROGRAM" to program(app).path,
    "RESOLV_CONF" to dnsFile(app).path,
    // Its own updater installs for desktop Linux. This app has an update button instead.
    "DISABLE_AUTOUPDATER" to "1",
    "MCP_TOOL_TIMEOUT" to AgentEnvironment.TOOL_TIMEOUT_MS.toString(),
  )
}
