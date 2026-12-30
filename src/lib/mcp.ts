export type McpStatus = "connected" | "pending" | "disabled" | "failed" | "needs_auth"

export interface McpServer {
  name: string
  status: McpStatus
  error?: string
  /** What to sign in to, when it asks for that. */
  integrationID?: string
}

export interface McpInput {
  name: string
  url: string
  headers: Record<string, string>
}

const LOCAL = /^https?:\/\/(localhost|127\.\d+\.\d+\.\d+|\[::1\])([:/]|$)/i

/**
 * What apps give people to paste: an address, or a piece of settings such as
 * {"mcpServers":{"name":{"url":"…","headers":{…}}}}. Null when it is neither.
 */
export function readMcpInput(text: string): McpInput | null {
  const input = text.trim()
  if (/^https?:\/\/\S+$/i.test(input)) return { name: nameFor(input), url: input, headers: {} }
  const from = input.indexOf("{")
  if (from < 0) return null
  let value: unknown
  try {
    value = JSON.parse(input.slice(from, input.lastIndexOf("}") + 1))
  } catch {
    return null
  }
  return find(value, "")
}

function find(value: unknown, name: string): McpInput | null {
  if (!value || typeof value !== "object" || Array.isArray(value)) return null
  const o = value as Record<string, unknown>
  const url = [o.url, o.serverUrl, o.httpUrl].find((u): u is string => typeof u === "string" && /^https?:\/\//i.test(u))
  if (url) {
    const headers = Object.fromEntries(Object.entries((o.headers as Record<string, unknown>) ?? {}).filter((e): e is [string, string] => typeof e[1] === "string"))
    return { name: name || nameFor(url), url, headers }
  }
  for (const [key, inner] of Object.entries(o)) {
    const found = find(inner, ["mcpServers", "mcp", "servers"].includes(key) ? "" : key)
    if (found) return found
  }
  return null
}

function nameFor(url: string): string {
  const host = /^https?:\/\/(\[[^\]]*\]|[^/:?#]+)/i.exec(url)?.[1] ?? ""
  if (LOCAL.test(url)) return "local-app"
  const parts = host.split(".").filter((p) => !["www", "mcp", "api", "web"].includes(p))
  return (parts.length > 1 ? parts[parts.length - 2] : parts[0]) || "server"
}

/** Why a server isn't there, for people. The engine's own words go to those who want them. */
export function explainMcp(server: McpServer, target: string): string {
  switch (server.status) {
    case "connected":
      return "Connected"
    case "pending":
      return "Connecting…"
    case "disabled":
      return "Off"
    case "needs_auth":
      return "Needs you to sign in"
    case "failed":
      if (/ECONNREFUSED|unable to connect|ENOTFOUND|EHOSTUNREACH/i.test(server.error ?? ""))
        return LOCAL.test(target) ? "Not running. Open that app and it connects by itself" : "Can't be reached. Check the address and your internet"
      if (/timed? ?out/i.test(server.error ?? "")) return "Didn't answer in time"
      if (/40[13]|unauthori[sz]ed|forbidden/i.test(server.error ?? "")) return "It refused the access token"
      if (/404/.test(server.error ?? "")) return "Nothing there. Check the end of the address, often /mcp"
      return server.error?.slice(0, 160) || "Didn't connect"
  }
}
