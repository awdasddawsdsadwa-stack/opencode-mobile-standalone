// How tool calls read in the chat. opencode 1.x and 2.x use different names
// and argument keys for the same tools (bash/shell, task/subagent,
// filePath/path), and 2.x runs MCP tools through an `execute` script, so
// everything is normalised here once. Pure: no React, no i18n.
import { nameOf } from "./path-utils.ts"
import type { Part } from "./sdk"

export type ToolKind =
  | "read"
  | "search"
  | "edit"
  | "write"
  | "run"
  | "web"
  | "agent"
  | "todo"
  | "question"
  | "skill"
  | "device"
  | "other"

export interface ToolInfo {
  kind: ToolKind
  /** What it acted on: a file name, a command, a URL. Empty when there is nothing useful to show. */
  target: string
  status: "pending" | "running" | "completed" | "error"
  error?: string
}

const KINDS: Record<string, ToolKind> = {
  read: "read",
  list: "search",
  glob: "search",
  grep: "search",
  codesearch: "search",
  edit: "edit",
  multiedit: "edit",
  apply_patch: "edit",
  patch: "edit",
  write: "write",
  bash: "run",
  shell: "run",
  execute: "run",
  webfetch: "web",
  websearch: "web",
  task: "agent",
  subagent: "agent",
  todowrite: "todo",
  todoread: "todo",
  question: "question",
  skill: "skill",
}

export const DEVICE_SERVER = "android_device"
/** Phone control: looking at the screen and touching it. */
export const PHONE_SERVER = "phone"

type Fields = Record<string, unknown>

export function toolInput(part: Part): Fields {
  const input = part.state?.input
  return typeof input === "object" && input !== null ? (input as Fields) : {}
}

export function stringField(input: Fields, ...keys: string[]): string | undefined {
  for (const key of keys) {
    const value = input[key]
    if (typeof value === "string" && value.length > 0) return value
  }
  return undefined
}

/** The file a tool acted on, whichever key this server version uses. */
export function filePathOf(input: Fields): string | undefined {
  return stringField(input, "filePath", "path", "file_path")
}

/** opencode 1.x reports tool errors as a plain string, 2.x as an object. */
export function toolError(part: Part): string | undefined {
  const error: unknown = part.state?.error
  if (typeof error === "string") return error || undefined
  if (typeof error === "object" && error !== null) return stringField(error as Fields, "message")
  return undefined
}

function oneLine(text: string): string {
  return text.replace(/\s+/g, " ").trim()
}

/** Phone tools called by a 2.x `execute` script, e.g. ["device_shell"]. */
export function deviceCallsIn(code: string): string[] {
  const calls = code.matchAll(/tools\s*(?:\.\s*(?:android_device|phone)|\[\s*["'](?:android_device|phone)["']\s*\])\s*(?:\.\s*(\w+)|\[\s*["'](\w+)["']\s*\])/g)
  return [...new Set([...calls].map((m) => m[1] ?? m[2]))]
}

const DEVICE_TARGETS: Record<string, string> = {
  device_status: "phone status",
  device_screenshot: "screenshot",
  device_logcat: "logs",
  setup: "getting ready",
  screen: "looking",
  steps: "several steps",
  ask: "asking you",
}

export function toolInfo(part: Part): ToolInfo {
  const name = part.tool ?? ""
  const input = toolInput(part)
  const status = part.state?.status ?? "pending"
  const error = toolError(part)

  // 1.x prefixes MCP tools with the server name.
  const server = [DEVICE_SERVER, PHONE_SERVER].find((s) => name.startsWith(`${s}_`))
  const code = stringField(input, "code") ?? ""
  const calls = name === "execute" ? deviceCallsIn(code) : server ? [name.slice(server.length + 1)] : []
  if (calls.length > 0) {
    const app = calls[0] === "open" ? (stringField(input, "app", "url") ?? code.match(/\b(?:app|url)["']?\s*:\s*["'`]([^"'`]+)/)?.[1]) : undefined
    const detail = (app && `open ${app}`) ?? stringField(input, "command", "path", "package") ?? DEVICE_TARGETS[calls[0]] ?? calls[0].replace(/^device_/, "").replace(/_/g, " ")
    return { kind: "device", target: oneLine(detail), status, error }
  }

  const kind = KINDS[name] ?? "other"
  let target = ""
  switch (kind) {
    case "read":
    case "edit":
    case "write": {
      const path = filePathOf(input)
      target = path ? nameOf(path) || path : ""
      break
    }
    case "search":
      target = stringField(input, "pattern", "query") ?? filePathOf(input) ?? ""
      break
    case "run":
      target = name === "execute" ? "a script" : oneLine(stringField(input, "command") ?? "")
      break
    case "web":
      target = stringField(input, "query") ?? hostOf(stringField(input, "url") ?? "")
      break
    case "agent":
      target = stringField(input, "description") ?? ""
      break
    case "skill":
      target = stringField(input, "name", "id") ?? ""
      break
    case "other":
      target = part.state?.title ?? name.replace(/_/g, " ")
      break
  }
  return { kind, target, status, error }
}

function hostOf(url: string): string {
  return url.replace(/^https?:\/\//, "").replace(/\/.*$/, "")
}

export type MessageBlock =
  | { type: "text"; key: string; text: string }
  | { type: "reasoning"; key: string; text: string }
  | { type: "tools"; key: string; tools: Part[] }

/**
 * Split a message into blocks in the order the agent produced them. Tool
 * calls next to each other form one block, so a run of ten reads is one line.
 */
export function messageBlocks(parts: Part[]): MessageBlock[] {
  const blocks: MessageBlock[] = []
  for (const part of parts) {
    const last = blocks[blocks.length - 1]
    if (part.type === "tool") {
      if (last?.type === "tools") last.tools.push(part)
      else blocks.push({ type: "tools", key: part.id, tools: [part] })
    } else if ((part.type === "text" || part.type === "reasoning") && part.text?.trim()) {
      if (last?.type === part.type) last.text += `\n\n${part.text}`
      else blocks.push({ type: part.type, key: part.id, text: part.text })
    }
  }
  return blocks
}

/** Tool counts by kind, in first-use order, for "Read 3 files, ran 2 commands". */
export function toolCounts(tools: Part[]): Array<{ kind: ToolKind; count: number }> {
  const counts = new Map<ToolKind, number>()
  for (const tool of tools) {
    const { kind } = toolInfo(tool)
    counts.set(kind, (counts.get(kind) ?? 0) + 1)
  }
  return [...counts].map(([kind, count]) => ({ kind, count }))
}

/** Images a tool returned, e.g. a screenshot. 1.x calls them attachments. */
export function toolImages(part: Part): string[] {
  const state = part.state as (Part["state"] & { attachments?: unknown }) | undefined
  const list = state?.images ?? state?.attachments
  if (!Array.isArray(list)) return []
  return list.flatMap((item: Fields) =>
    typeof item?.url === "string" && String(item.mime ?? "").startsWith("image/") ? [item.url] : [],
  )
}
