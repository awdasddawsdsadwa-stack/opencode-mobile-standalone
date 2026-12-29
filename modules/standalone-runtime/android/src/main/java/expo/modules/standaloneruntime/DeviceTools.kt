package expo.modules.standaloneruntime

import org.json.JSONArray
import org.json.JSONObject

data class ShellResult(val exitCode: Int, val stdout: String, val stderr: String)

/** The uid-2000 shell, as an interface so the tools can be tested without a phone. */
interface DeviceShell {
  fun ensureConnected(): Boolean
  fun status(): Map<String, Any?>
  /** Runs [command]; exit code 124 means [timeoutSec] ran out. */
  fun exec(command: String, timeoutSec: Int): ShellResult
  fun push(bytes: ByteArray, remotePath: String)
}

/**
 * MCP server for the phone. Tool descriptions and error texts are written for
 * the model: every failure says what to try next, and long output is cut in
 * the middle so the start and the end (where errors live) both survive.
 */
class DeviceTools(private val shell: DeviceShell) {

  companion object {
    const val MAX_OUTPUT_CHARS = 30_000
    const val DEFAULT_TIMEOUT_SEC = 60
    const val MAX_TIMEOUT_SEC = 600
    private const val NOT_CONNECTED =
      "Phone access is not connected, so device tools are unavailable. Ask the user to open Settings > Phone access " +
        "and pair Wireless debugging. Your normal bash and file tools still work inside the workspace."
    // opencode 2.x passes this text to the model but hides the tool schemas
    // behind a search call, so the signatures are spelled out here.
    val INSTRUCTIONS = """
The Android phone this agent runs on, as the shell user (uid 2000). Not for files inside the project workspace.
Start with device_status({}). Arguments ending in ? are optional.
- device_shell({command, cwd?, timeout_seconds?})
- device_list_dir({path})
- device_read_file({path, offset?, limit?})
- device_write_file({path, content})
- device_edit_file({path, old_text, new_text, replace_all?})
- device_search({path?, name?, text?, max_results?})
- device_logcat({package?, level?, contains?, lines?})
- device_screenshot({})
""".trim()
    private val PROTOCOLS = setOf("2024-11-05", "2025-03-26", "2025-06-18", "2025-11-25")

    fun quote(s: String): String = "'" + s.replace("'", "'\\''") + "'"

    fun truncate(text: String, max: Int = MAX_OUTPUT_CHARS): String {
      if (text.length <= max) return text
      val head = max * 2 / 3
      val tail = max - head
      val cut = text.length - max
      return text.substring(0, head) +
        "\n\n[... $cut characters cut. Narrow the command (grep, head, tail, a smaller path) to see them ...]\n\n" +
        text.substring(text.length - tail)
    }

    fun formatResult(res: ShellResult): String {
      val sb = StringBuilder(res.stdout)
      if (res.stderr.isNotBlank()) {
        if (sb.isNotEmpty() && !sb.endsWith("\n")) sb.append('\n')
        sb.append(res.stderr)
      }
      return sb.toString()
    }
  }

  fun handle(body: String): Pair<Int, String> {
    val req = runCatching { JSONObject(body) }.getOrNull()
      ?: return 400 to rpcError(null, -32700, "Parse error: body is not a JSON object")
    val method = req.optString("method")
    // No id means a notification: acknowledge, never answer.
    if (!req.has("id")) return 202 to ""
    val id = req.opt("id")
    val params = req.optJSONObject("params") ?: JSONObject()
    val result = when (method) {
      "initialize" -> {
        val asked = params.optString("protocolVersion")
        JSONObject()
          .put("protocolVersion", if (asked in PROTOCOLS) asked else "2025-06-18")
          .put("capabilities", JSONObject().put("tools", JSONObject()))
          .put("serverInfo", JSONObject().put("name", "android-device").put("version", "2.0.0"))
          .put(
            "instructions",
            INSTRUCTIONS,
          )
      }
      "ping" -> JSONObject()
      "tools/list" -> JSONObject().put("tools", definitions())
      "tools/call" -> call(params.optString("name"), params.optJSONObject("arguments") ?: JSONObject())
      else -> return 200 to rpcError(id, -32601, "Method not found: $method")
    }
    return 200 to JSONObject().put("jsonrpc", "2.0").put("id", id ?: JSONObject.NULL).put("result", result).toString()
  }

  private fun rpcError(id: Any?, code: Int, message: String): String =
    JSONObject()
      .put("jsonrpc", "2.0")
      .put("id", id ?: JSONObject.NULL)
      .put("error", JSONObject().put("code", code).put("message", message))
      .toString()

  private fun text(value: String, isError: Boolean = false): JSONObject =
    JSONObject()
      .put("content", JSONArray().put(JSONObject().put("type", "text").put("text", value)))
      .put("isError", isError)

  private fun fail(message: String) = text(message, isError = true)

  private fun shellText(res: ShellResult, timeoutSec: Int): JSONObject {
    val out = truncate(formatResult(res))
    if (res.exitCode == 0) return text(out.ifBlank { "(no output, exit 0)" })
    val note = if (res.exitCode == 124) {
      "[timed out after ${timeoutSec}s. Pass a larger timeout_seconds, or run it in the background with output to a file]"
    } else {
      "[exit ${res.exitCode}]"
    }
    return fail(if (out.isBlank()) note else out.trimEnd() + "\n" + note)
  }

  fun call(name: String, args: JSONObject): JSONObject {
    if (definitionNames.none { it == name }) return fail("Unknown tool: $name. Available: ${definitionNames.joinToString()}")
    if (name == "device_status") return status()
    if (!shell.ensureConnected()) return fail(NOT_CONNECTED)
    return try {
      when (name) {
        "device_shell" -> runShell(args)
        "device_list_dir" -> listDir(args)
        "device_read_file" -> readFile(args)
        "device_write_file" -> writeFile(args)
        "device_edit_file" -> editFile(args)
        "device_search" -> search(args)
        "device_logcat" -> logcat(args)
        "device_screenshot" -> screenshot()
        else -> fail("Unknown tool: $name")
      }
    } catch (t: Throwable) {
      fail("$name failed: ${t.message ?: t.javaClass.simpleName}. Call device_status to check the connection.")
    }
  }

  private fun status(): JSONObject {
    val connected = shell.ensureConnected()
    val st = shell.status()
    val obj = JSONObject().put("connected", connected)
    if (!connected) {
      obj.put("last_error", st["lastError"] ?: JSONObject.NULL).put("next_step", NOT_CONNECTED)
      return text(obj.toString(2))
    }
    val probe = shell.exec(
      "echo model=\$(getprop ro.product.manufacturer) \$(getprop ro.product.model); " +
        "echo android=\$(getprop ro.build.version.release) sdk \$(getprop ro.build.version.sdk); " +
        "echo abi=\$(getprop ro.product.cpu.abi); " +
        "echo screen=\$(wm size 2>/dev/null | tail -n 1 | sed 's/.*: //'); " +
        "echo battery=\$(dumpsys battery 2>/dev/null | sed -n 's/^ *level: //p')%; " +
        "echo storage_free=\$(df -h /data 2>/dev/null | tail -n 1 | awk '{print \$4}'); " +
        "[ -x /data/local/tmp/re-tools/bin/git ] && echo developer_tools=installed || echo developer_tools=not installed",
      15,
    )
    obj.put("user", st["uid"]?.toString()?.substringBefore(" gid") ?: "uid=2000(shell)")
    probe.stdout.lineSequence().forEach { line ->
      val i = line.indexOf('=')
      if (i > 0) obj.put(line.substring(0, i), line.substring(i + 1).trim())
    }
    return text(obj.toString(2))
  }

  private fun runShell(args: JSONObject): JSONObject {
    val cmd = args.optString("command").trim()
    if (cmd.isEmpty()) return fail("Missing 'command'.")
    val timeout = args.optInt("timeout_seconds", DEFAULT_TIMEOUT_SEC).coerceIn(1, MAX_TIMEOUT_SEC)
    val cwd = args.optString("cwd").trim()
    val full = if (cwd.isEmpty()) cmd else "cd ${quote(cwd)} || exit 1\n$cmd"
    return shellText(shell.exec(full, timeout), timeout)
  }

  private fun listDir(args: JSONObject): JSONObject {
    val path = args.optString("path").ifBlank { "/sdcard" }
    // Trailing slash: list the target of /sdcard and other symlinks, not the link itself.
    val dir = if (path.endsWith("/")) path else "$path/"
    return shellText(shell.exec("ls -lA ${quote(dir)}", 30), 30)
  }

  private fun readFile(args: JSONObject): JSONObject {
    val path = args.optString("path").trim()
    if (path.isEmpty()) return fail("Missing 'path'.")
    val q = quote(path)
    val offset = args.optInt("offset", 1).coerceAtLeast(1)
    val limit = args.optInt("limit", 400).coerceIn(1, 2000)
    val meta = shell.exec("[ -f $q ] || { echo missing; exit 0; }; [ -r $q ] || { echo denied; exit 0; }; wc -l < $q; head -c 8000 $q | tr -d '\\000' | wc -c; head -c 8000 $q | wc -c", 20)
    val lines = meta.stdout.trim().lines().map { it.trim() }
    when (lines.firstOrNull()) {
      "missing" -> return fail("$path does not exist or is not a file. Use device_list_dir on its parent, or device_search.")
      "denied" -> return fail("$path exists but uid 2000 may not read it. Another app's private data under /data/data needs root.")
    }
    if (lines.size >= 3 && lines[1] != lines[2]) {
      return fail("$path is a binary file. Inspect it with device_shell: `file`, `xxd | head`, `strings`, or `sqlite3`.")
    }
    // wc -l counts newlines, so a last line without one is not included.
    val total = lines.firstOrNull()?.toIntOrNull() ?: 0
    val res = shell.exec("sed -n '$offset,${offset + limit - 1}p' $q", 30)
    if (res.exitCode != 0) return shellText(res, 30)
    if (res.stdout.isEmpty()) return text(if (total == 0 && offset == 1) "(empty file)" else "(no lines at offset $offset; the file has about $total)")
    val last = offset + limit - 1
    val more = if (total > last) "\n[lines $offset-$last of $total. Continue with offset=${last + 1}]" else ""
    return text(truncate(res.stdout.trimEnd('\n')) + more)
  }

  private fun writeFile(args: JSONObject): JSONObject {
    val path = args.optString("path").trim()
    if (path.isEmpty()) return fail("Missing 'path'.")
    if (!args.has("content")) return fail("Missing 'content'. Pass an empty string to create an empty file.")
    writeBytes(path, args.optString("content"))?.let { return it }
    return text("Wrote ${args.optString("content").length} characters to $path")
  }

  /** Pushed over adb's file protocol: a shell argument is capped at 128 KB. Null on success. */
  private fun writeBytes(path: String, content: String): JSONObject? {
    val parent = path.substringBeforeLast('/', "")
    if (parent.isNotEmpty()) {
      val made = shell.exec("mkdir -p ${quote(parent)}", 15)
      if (made.exitCode != 0) return shellText(made, 15)
    }
    val bytes = content.toByteArray(Charsets.UTF_8)
    shell.push(bytes, path)
    val check = shell.exec("wc -c < ${quote(path)}", 15)
    if (check.stdout.trim() != bytes.size.toString()) {
      return fail("Write to $path could not be verified (expected ${bytes.size} bytes, found ${check.stdout.trim().ifEmpty { "nothing" }}). ${check.stderr.trim()}")
    }
    return null
  }

  private fun editFile(args: JSONObject): JSONObject {
    val path = args.optString("path").trim()
    val old = args.optString("old_text")
    val new = args.optString("new_text")
    if (path.isEmpty() || old.isEmpty()) return fail("'path' and a non-empty 'old_text' are required.")
    if (!args.has("new_text")) return fail("Missing 'new_text'. Pass an empty string to delete old_text.")
    if (old == new) return fail("old_text and new_text are the same.")
    val res = shell.exec("cat ${quote(path)}", 30)
    if (res.exitCode != 0) return shellText(res, 30)
    val content = res.stdout
    // A lossy decode would corrupt the file when it is written back.
    val size = shell.exec("wc -c < ${quote(path)}", 15).stdout.trim()
    if (size != content.toByteArray(Charsets.UTF_8).size.toString()) {
      return fail("$path is not plain UTF-8 text, so it can't be edited safely with this tool.")
    }
    val count = content.split(old).size - 1
    val all = args.optBoolean("replace_all", false)
    if (count == 0) return fail("old_text was not found in $path. Read the file again and copy the text exactly, including whitespace.")
    if (count > 1 && !all) return fail("old_text appears $count times in $path. Include more surrounding lines, or set replace_all.")
    writeBytes(path, content.replace(old, new))?.let { return it }
    return text("Replaced $count occurrence${if (count == 1) "" else "s"} in $path")
  }

  private fun search(args: JSONObject): JSONObject {
    val path = args.optString("path").ifBlank { "/sdcard" }.let { if (it.endsWith("/")) it else "$it/" }
    val name = args.optString("name").trim()
    val needle = args.optString("text")
    val max = args.optInt("max_results", 100).coerceIn(1, 500)
    if (name.isEmpty() && needle.isEmpty()) return fail("Pass 'name' (a glob such as *.json), 'text' (to search inside files), or both.")
    val cmd = if (needle.isEmpty()) {
      "find ${quote(path)} -iname ${quote(name)} 2>/dev/null | head -n $max"
    } else {
      val include = if (name.isEmpty()) "" else "--include=${quote(name)} "
      "grep -rnIiF $include-- ${quote(needle)} ${quote(path)} 2>/dev/null | cut -c 1-300 | head -n $max"
    }
    val res = shell.exec(cmd, 60)
    if (res.exitCode == 124) return fail(truncate(res.stdout) + "\n[search timed out after 60s; use a more specific path]")
    if (res.stdout.isBlank()) return text("No matches under $path")
    val hits = res.stdout.trimEnd().lines().size
    return text(truncate(res.stdout.trimEnd()) + if (hits >= max) "\n[stopped at $max results]" else "")
  }

  private fun logcat(args: JSONObject): JSONObject {
    val lines = args.optInt("lines", 200).coerceIn(1, 2000)
    val level = args.optString("level", "W").uppercase().take(1).let { if (it.isNotEmpty() && it in "VDIWEF") it else "W" }
    val pkg = args.optString("package").trim()
    val grep = args.optString("contains")
    if (pkg.isNotEmpty() && !Regex("[A-Za-z0-9._]+").matches(pkg)) return fail("'$pkg' is not a package name.")
    val cmd = StringBuilder()
    var filter = ""
    if (pkg.isNotEmpty()) {
      // By uid, not pid: a crashed app has no pid, and its last words are the point.
      cmd.append("U=\$(pm list packages -U $pkg | sed -n 's/^package:$pkg uid:\\([0-9]*\\).*/\\1/p' | head -n 1); ")
      cmd.append("[ -n \"\$U\" ] || { echo 'Package $pkg is not installed' >&2; exit 1; }; ")
      filter = "--uid=\$U "
    }
    cmd.append("logcat -d -v time $filter'*:$level'")
    if (grep.isNotEmpty()) cmd.append(" | grep -iF -- ${quote(grep)}")
    cmd.append(" | tail -n $lines")
    val res = shell.exec(cmd.toString(), 30)
    if (res.exitCode == 0 && res.stdout.isBlank()) return text("No log lines at level $level or above. Try level \"I\" or \"D\".")
    return shellText(res, 30)
  }

  private fun screenshot(): JSONObject {
    // base64 on the device: shell output is decoded as text, which would mangle PNG bytes.
    val res = shell.exec("screencap -p | base64", 60)
    val data = res.stdout.filterNot { it.isWhitespace() }
    if (res.exitCode == 124) return fail("The phone took too long to capture the screen. Try again in a moment.")
    if (res.exitCode != 0 || !data.startsWith("iVBOR")) {
      return fail("Could not capture the screen. It may be off, locked, or showing protected content. ${res.stderr.trim()}")
    }
    return JSONObject()
      .put("content", JSONArray().put(JSONObject().put("type", "image").put("data", data).put("mimeType", "image/png")))
      .put("isError", false)
  }

  private class Prop(val name: String, val type: String, val description: String, val required: Boolean = false)

  private fun tool(name: String, description: String, readOnly: Boolean, vararg props: Prop): JSONObject {
    val properties = JSONObject()
    props.forEach { properties.put(it.name, JSONObject().put("type", it.type).put("description", it.description)) }
    return JSONObject()
      .put("name", name)
      .put("description", description)
      .put("annotations", JSONObject().put("readOnlyHint", readOnly))
      .put(
        "inputSchema",
        JSONObject()
          .put("type", "object")
          .put("properties", properties)
          .put("required", JSONArray(props.filter { it.required }.map { it.name })),
      )
  }

  private val toolList = listOf(
    tool("device_status", "Check that phone access works, and get the model, Android version, screen size, battery and free storage. Call this before other device tools.", true),
    tool(
      "device_shell",
      "Run a shell command on the phone as uid 2000 (mksh + toybox). For pm, am, dumpsys, settings, content, cmd, and files the app sandbox can't reach. Prefer the dedicated tools for reading, editing and searching files.",
      false,
      Prop("command", "string", "Command to run", true),
      Prop("cwd", "string", "Directory to run in"),
      Prop("timeout_seconds", "integer", "Kill the command after this long. Default 60, maximum 600"),
    ),
    tool("device_list_dir", "List a directory on the phone with sizes and dates.", true, Prop("path", "string", "Absolute path. Default /sdcard")),
    tool(
      "device_read_file",
      "Read a text file on the phone. Long files are paged: the result says which offset comes next.",
      true,
      Prop("path", "string", "Absolute path", true),
      Prop("offset", "integer", "First line to read, from 1"),
      Prop("limit", "integer", "Number of lines. Default 400, maximum 2000"),
    ),
    tool(
      "device_write_file",
      "Create or overwrite a text file on the phone. Parent folders are created. To change part of a file, use device_edit_file.",
      false,
      Prop("path", "string", "Absolute path", true),
      Prop("content", "string", "The full file content", true),
    ),
    tool(
      "device_edit_file",
      "Replace exact text in a file on the phone. Fails when old_text is missing or not unique, so nothing changes by accident.",
      false,
      Prop("path", "string", "Absolute path", true),
      Prop("old_text", "string", "Exact text to replace, including whitespace", true),
      Prop("new_text", "string", "Replacement text", true),
      Prop("replace_all", "boolean", "Replace every occurrence"),
    ),
    tool(
      "device_search",
      "Find files on the phone by name, or by the text inside them. Case-insensitive.",
      true,
      Prop("path", "string", "Directory to search. Default /sdcard"),
      Prop("name", "string", "Filename glob, e.g. *.json"),
      Prop("text", "string", "Literal text to find inside files"),
      Prop("max_results", "integer", "Default 100, maximum 500"),
    ),
    tool(
      "device_logcat",
      "Read recent Android logs, for example to find out why an app crashed.",
      true,
      Prop("package", "string", "Only this app, e.g. com.example.app"),
      Prop("level", "string", "Lowest level: V, D, I, W, E or F. Default W"),
      Prop("contains", "string", "Only lines containing this text"),
      Prop("lines", "integer", "Default 200, maximum 2000"),
    ),
    tool("device_screenshot", "Take a screenshot of the phone and look at it.", true),
  )

  private val definitionNames = toolList.map { it.getString("name") }

  fun definitions(): JSONArray = JSONArray(toolList)
}
