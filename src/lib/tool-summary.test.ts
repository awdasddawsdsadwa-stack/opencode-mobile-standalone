import { test } from "node:test"
import assert from "node:assert/strict"
import { deviceCallsIn, messageBlocks, toolCounts, toolError, toolInfo } from "./tool-summary.ts"
import type { Part } from "./sdk"

const tool = (name: string, input: unknown = {}, extra: object = {}): Part => ({
  id: `${name}-${Math.random()}`,
  messageID: "m",
  type: "tool",
  tool: name,
  state: { status: "completed", input, ...extra },
})
const text = (value: string): Part => ({ id: value, messageID: "m", type: "text", text: value })

test("1.x and 2.x names and argument keys read the same", () => {
  assert.deepEqual(toolInfo(tool("bash", { command: "ls  -la\n" })), toolInfo(tool("shell", { command: "ls -la" })))
  assert.deepEqual(toolInfo(tool("read", { filePath: "/a/b.ts" })), toolInfo(tool("read", { path: "/a/b.ts" })))
  assert.equal(toolInfo(tool("read", { path: "/a/b.ts" })).target, "b.ts")
  assert.equal(toolInfo(tool("task", { description: "Look" })).kind, toolInfo(tool("subagent", { description: "Look" })).kind)
})

test("device tools are recognised directly and inside execute scripts", () => {
  assert.equal(toolInfo(tool("android_device_device_shell", { command: "pm list" })).target, "pm list")
  const script = tool("execute", { code: 'const a = await tools.android_device.device_status({}); return tools["android_device"]["device_screenshot"]({})' })
  assert.equal(toolInfo(script).kind, "device")
  assert.equal(toolInfo(script).target, "phone status")
  assert.deepEqual(deviceCallsIn("tools.other.device_shell({})"), [])
  assert.equal(toolInfo(tool("execute", { code: "return 1" })).kind, "run")
})

test("errors are read from both server versions", () => {
  assert.equal(toolError(tool("bash", {}, { error: "plain" })), "plain")
  assert.equal(toolError(tool("shell", {}, { error: { message: "object" } })), "object")
  assert.equal(toolError(tool("shell")), undefined)
})

test("blocks keep the agent's order and group adjacent tools", () => {
  const blocks = messageBlocks([text("first"), tool("read"), tool("grep"), text("then"), tool("edit"), text("  ")])
  assert.deepEqual(blocks.map((b) => (b.type === "tools" ? b.tools.length : b.type)), ["text", 2, "text", 1])
})

test("missing or odd input never throws", () => {
  for (const input of [undefined, null, "text", 3, []]) assert.equal(toolInfo(tool("read", input)).target, "")
  assert.equal(toolInfo({ id: "x", messageID: "m", type: "tool" }).status, "pending")
})

test("counts follow first use", () => {
  assert.deepEqual(toolCounts([tool("read"), tool("bash"), tool("read")]), [
    { kind: "read", count: 2 },
    { kind: "run", count: 1 },
  ])
})

test("phone control reads as what it did", () => {
  assert.equal(toolInfo(tool("phone_open", { app: "Clock" })).target, "open Clock")
  assert.equal(toolInfo(tool("phone_tap", { element: 3 })).target, "tap")
  assert.equal(toolInfo(tool("execute", { code: 'return await tools.phone.open({ app: "Clock" })' })).target, "open Clock")
  assert.equal(toolInfo(tool("execute", { code: "return await tools.phone.screen({})" })).kind, "device")
})
