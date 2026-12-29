package expo.modules.standaloneruntime

import org.json.JSONArray
import org.json.JSONObject

/** One MCP server: the protocol, and helpers for describing and answering tools. No Android APIs. */
abstract class McpTools(private val serverName: String, private val instructions: String) {
  protected abstract val toolList: List<JSONObject>

  protected abstract fun run(name: String, args: JSONObject): JSONObject

  fun definitions(): JSONArray = JSONArray(toolList)

  fun call(name: String, args: JSONObject): JSONObject {
    val names = toolList.map { it.getString("name") }
    if (name !in names) return fail("Unknown tool: $name. Available: ${names.joinToString()}")
    return run(name, args)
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
          .put("serverInfo", JSONObject().put("name", serverName).put("version", "2.0.0"))
          .put("instructions", instructions)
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

  protected fun text(value: String, isError: Boolean = false): JSONObject =
    JSONObject()
      .put("content", JSONArray().put(JSONObject().put("type", "text").put("text", value)))
      .put("isError", isError)

  protected fun fail(message: String) = text(message, isError = true)

  protected class Prop(val name: String, val type: String, val description: String, val required: Boolean = false)

  protected fun tool(name: String, description: String, readOnly: Boolean, vararg props: Prop): JSONObject {
    val properties = JSONObject()
    props.forEach {
      val prop = JSONObject().put("type", it.type).put("description", it.description)
      // Some providers reject an array without an item type.
      if (it.type == "array") prop.put("items", ITEMS[it.name]?.let { json -> JSONObject(json) } ?: JSONObject().put("type", "string"))
      properties.put(it.name, prop)
    }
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

  private companion object {
    val ITEMS = mapOf(
      "steps" to """{"type":"object"}""",
      "fingers" to """{"type":"array","items":{"type":"array","items":{"type":"number"}}}""",
    )
    val PROTOCOLS = setOf("2024-11-05", "2025-03-26", "2025-06-18", "2025-11-25")
  }
}
