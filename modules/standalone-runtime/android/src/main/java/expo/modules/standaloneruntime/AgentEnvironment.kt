package expo.modules.standaloneruntime

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.SecureRandom

/**
 * Everything the app writes into the agent's home directory: the bridge token,
 * the MCP registration, and the instructions the model reads.
 *
 * Deliberately free of Android APIs so it runs in a plain JVM test. The rule
 * for every writer here: user files belong to the user. We only ever touch a
 * marked block or our own keys, and we never write over a file we failed to
 * parse.
 */
object AgentEnvironment {
  const val MCP_NAME = "android_device"
  /** opencode gives up on a tool call after this long. Must outlast the longest device_shell timeout. */
  const val TOOL_TIMEOUT_MS = (DeviceTools.MAX_TIMEOUT_SEC + 30) * 1000
  const val BLOCK_START = "<!-- opencode-mobile:start (managed by the app, edits here are replaced) -->"
  const val BLOCK_END = "<!-- opencode-mobile:end -->"

  // Header and last line of the AGENTS.md older builds wrote over the
  // workspace's own file on every start.
  private const val LEGACY_HEADER = "# OpenCode Standalone Android Environment"
  private const val LEGACY_LAST_LINE = "- Batch related checks into one shell command instead of multiple round-trips."

  /** Per-install secret for the device bridge. Created once, readable only by the app. */
  fun loadOrCreateToken(file: File): String {
    runCatching {
      val existing = file.readText().trim()
      if (existing.length >= 32) return existing
    }
    val bytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
    val token = bytes.joinToString("") { "%02x".format(it) }
    file.parentFile?.mkdirs()
    writeAtomic(file, token)
    file.setReadable(false, false)
    file.setReadable(true, true)
    file.setWritable(false, false)
    file.setWritable(true, true)
    return token
  }

  /** Write through a temp file so a crash mid-write can't leave a truncated config. */
  fun writeAtomic(file: File, content: String) {
    file.parentFile?.mkdirs()
    val tmp = File(file.parentFile, ".${file.name}.tmp")
    tmp.writeText(content)
    if (!tmp.renameTo(file)) {
      file.writeText(content)
      tmp.delete()
    }
  }

  /** Replace our marked block, or append it, leaving everything else untouched. */
  fun upsertManagedBlock(existing: String, block: String): String {
    val wrapped = "$BLOCK_START\n${block.trim()}\n$BLOCK_END"
    val base = if (isLegacyGenerated(existing)) "" else existing
    val start = base.indexOf(BLOCK_START)
    val end = if (start >= 0) base.indexOf(BLOCK_END, start) else -1
    if (start >= 0 && end >= 0) {
      return base.substring(0, start) + wrapped + base.substring(end + BLOCK_END.length)
    }
    if (base.isBlank()) return "$wrapped\n"
    return base.trimEnd() + "\n\n" + wrapped + "\n"
  }

  /** True only for a file older builds generated in full, with nothing added after it. */
  fun isLegacyGenerated(text: String): Boolean {
    val trimmed = text.trim()
    return trimmed.startsWith(LEGACY_HEADER) && trimmed.endsWith(LEGACY_LAST_LINE)
  }

  sealed class ConfigResult {
    data class Write(val content: String) : ConfigResult()
    object Unchanged : ConfigResult()
    data class Invalid(val reason: String) : ConfigResult()
  }

  /**
   * Register the device bridge in opencode.json. An unreadable config is
   * reported, never replaced: it holds the user's providers and MCP servers.
   */
  fun mergeConfig(existing: String?, bridgeUrl: String, token: String): ConfigResult {
    val root = if (existing.isNullOrBlank()) {
      JSONObject()
    } else {
      try {
        JSONObject(existing)
      } catch (t: Throwable) {
        return ConfigResult.Invalid(t.message ?: "invalid JSON")
      }
    }
    val hadMcp = root.has("mcp")
    val mcp = root.optJSONObject("mcp")
    if (hadMcp && mcp == null) return ConfigResult.Invalid("\"mcp\" is not an object")
    val servers = mcp ?: JSONObject()
    val entry = servers.optJSONObject(MCP_NAME) ?: JSONObject()
    val auth = "Bearer $token"
    val headers = entry.optJSONObject("headers") ?: JSONObject()
    val current = entry.optString("type") == "remote" &&
      entry.optString("url") == bridgeUrl &&
      headers.optString("Authorization") == auth &&
      entry.optInt("timeout") == TOOL_TIMEOUT_MS &&
      entry.has("enabled")
    if (current) return ConfigResult.Unchanged
    // Keep the user's on/off choice; everything else in this entry is ours.
    val enabled = entry.optBoolean("enabled", true)
    entry.put("type", "remote")
      .put("url", bridgeUrl)
      .put("enabled", enabled)
      .put("timeout", TOOL_TIMEOUT_MS)
      .put("headers", headers.put("Authorization", auth))
    servers.put(MCP_NAME, entry)
    root.put("mcp", servers)
    return ConfigResult.Write(root.toString(2))
  }

  data class Paths(
    val home: String,
    val workspace: String,
    val sharedWorkspace: Boolean,
  )

  /**
   * What the model needs to know about this machine, and nothing it can find
   * out by itself. It is sent with every request, so it stays short.
   */
  fun instructions(p: Paths): String = """
# You are running on the user's Android phone

opencode runs natively here, as an unprivileged app. This is not a desktop Linux box.

## Two places to run commands
1. **App sandbox**: your normal `bash`/read/edit tools. Full access to the workspace, `${p.workspace}`, and to `~` (`${p.home}`). Use this for project work.
2. **Device shell**: the `$MCP_NAME` MCP tools, running as Android's `shell` user (uid 2000). Use it for things the sandbox can't reach: `/sdcard/Android/data`, installed apps (`pm`, `am`), `dumpsys`, `settings`, `logcat`, screenshots.

If you have an `execute` tool, the device tools live inside it: `return await tools.$MCP_NAME.device_status({})`. Otherwise call them by name.

The device shell only works after the user pairs Wireless debugging. Call `device_status` once before you rely on it. If it is not connected, tell the user to open Settings > Phone access, and carry on with whatever the sandbox can do.

The device shell ${if (p.sharedWorkspace) "can also see this workspace, because it is on shared storage." else "can NOT see `${p.workspace}`: that folder is private to the app. To hand a file over, copy it through `/sdcard/Download`."}

## What is and isn't installed
- The shell is `mksh` with `toybox`, not bash with GNU tools. Avoid bash arrays, `[[ ]]` regexes, `sed -i ''` and GNU-only flags.
- `git`, `python3`, `node`, `npm` and compilers are not part of Android. Check with `command -v` before planning around one.
- If the user installed Developer tools (Settings > Phone access), `git`, `python3`, `gh`, `jq`, `rg`, `curl`, `jadx` and `apktool` run through the device shell from `/data/local/tmp/re-tools/bin`. More packages: `re-guest 'apk add --no-cache <name>'`.
- Files in the workspace can't be executed directly (Android blocks it). Run scripts through their interpreter: `sh script.sh`.

## Working well here
- Memory and battery are limited. Prefer targeted reads and searches over dumping whole trees or logs.
- Nothing can answer an interactive prompt or a pager. Pass `-y`/`--yes`, and use `timeout` for commands that may not end.
- `adbsh '<command>'` runs a device-shell command from a script and returns its exit code.
- The user reads on a small screen: lead with the outcome and keep code excerpts short.
""".trim()

  fun skill(): String = """
---
name: android-device
description: Work with the Android phone itself - installed apps, /sdcard and Android/data files, logcat, crashes, screenshots, settings, APK inspection. Use when a task involves the device rather than project code.
---
# Android device tasks

Start with `device_status`. If it is not connected, ask the user to pair in Settings > Phone access.

| Task | How |
| --- | --- |
| See the screen | `device_screenshot` |
| Find a file | `device_search` with `name`, e.g. `*.db` under `/sdcard` |
| Search inside files | `device_search` with `text` |
| Change a file | `device_read_file`, then `device_edit_file` |
| Why did an app crash | `device_logcat` with `package`, `level: "E"` |
| List user apps | `device_shell`: `pm list packages -3` |
| App details | `device_shell`: `dumpsys package <pkg> \| head -80` |
| Open an app | `device_shell`: `monkey -p <pkg> -c android.intent.category.LAUNCHER 1` |
| Get an APK | `device_shell`: `pm path <pkg>`, then `cp` it to `/sdcard/Download/` |
| Decompile an APK | Needs Developer tools: `/data/local/tmp/re-tools/bin/jadx -d /host_tmp/out /host_sdcard/Download/app.apk` |

Rules
- Ask before uninstalling, clearing app data, deleting files outside the workspace, or changing system settings.
- Long output is cut in the middle. Narrow the command instead of repeating it.
""".trim()

  /** Sourced by interactive shells (the Terminal screen). `sh -c` does not read it. */
  fun shinit(binDir: String): String = """
export PATH="$binDir:${'$'}PATH"
export PAGER=cat
export GIT_PAGER=cat
export GIT_TERMINAL_PROMPT=0
alias ll='ls -la'
""".trimStart()

  /** Environment shared by the server, the terminal and one-off commands. */
  fun environment(home: File, nativeLibDir: String, tmp: File, tokenFile: File): Map<String, String> {
    val bin = File(home, ".local/bin").absolutePath
    return linkedMapOf(
      "HOME" to home.absolutePath,
      "XDG_CONFIG_HOME" to File(home, ".config").absolutePath,
      "XDG_DATA_HOME" to File(home, ".local/share").absolutePath,
      "XDG_CACHE_HOME" to File(home, ".cache").absolutePath,
      "XDG_STATE_HOME" to File(home, ".local/state").absolutePath,
      "TMPDIR" to tmp.absolutePath,
      "ENV" to File(home, ".shinit").absolutePath,
      "PAGER" to "cat",
      "GIT_PAGER" to "cat",
      "GIT_TERMINAL_PROMPT" to "0",
      "PATH" to "$bin:$nativeLibDir:/system/bin:/system/xbin",
      "ADBSH_TOKEN_FILE" to tokenFile.absolutePath,
    )
  }

  /** Parse MCP servers for the settings screen. */
  fun parseMcps(configText: String?): List<Map<String, Any?>> {
    val mcp = runCatching { JSONObject(configText ?: "{}") }.getOrNull()?.optJSONObject("mcp") ?: return emptyList()
    return mcp.keys().asSequence().mapNotNull { name ->
      val entry = mcp.optJSONObject(name) ?: return@mapNotNull null
      val type = entry.optString("type", "remote")
      mapOf(
        "name" to name,
        "type" to type,
        "target" to if (type == "remote") entry.optString("url") else joinCommand(entry.optJSONArray("command")),
        "enabled" to entry.optBoolean("enabled", true),
      )
    }.toList()
  }

  private fun joinCommand(command: JSONArray?): String =
    (0 until (command?.length() ?: 0)).joinToString(" ") { i ->
      val arg = command!!.optString(i)
      if (arg.any { it.isWhitespace() || it == '"' }) "\"" + arg.replace("\\", "\\\\").replace("\"", "\\\"") + "\"" else arg
    }

  /** Split a command line, honouring quotes, so `--flag "two words"` stays one argument. */
  fun splitCommand(line: String): List<String> {
    val out = mutableListOf<String>()
    val cur = StringBuilder()
    var quote: Char? = null
    var started = false
    var i = 0
    while (i < line.length) {
      val c = line[i]
      when {
        c == '\\' && quote != '\'' && i + 1 < line.length -> { cur.append(line[++i]); started = true }
        quote != null -> if (c == quote) quote = null else cur.append(c)
        c == '"' || c == '\'' -> { quote = c; started = true }
        c.isWhitespace() -> if (started) { out.add(cur.toString()); cur.setLength(0); started = false }
        else -> { cur.append(c); started = true }
      }
      i++
    }
    if (started) out.add(cur.toString())
    return out
  }

  /** Update one MCP entry in place, keeping fields the settings screen doesn't show. */
  fun upsertMcp(configText: String?, name: String, type: String, target: String, enabled: Boolean): String {
    val root = if (configText.isNullOrBlank()) JSONObject() else JSONObject(configText)
    val mcp = root.optJSONObject("mcp") ?: JSONObject()
    val entry = mcp.optJSONObject(name)?.takeIf { it.optString("type", type) == type } ?: JSONObject()
    entry.put("type", type).put("enabled", enabled)
    if (type == "remote") entry.put("url", target.trim()) else entry.put("command", JSONArray(splitCommand(target)))
    mcp.put(name, entry)
    root.put("mcp", mcp)
    return root.toString(2)
  }
}
