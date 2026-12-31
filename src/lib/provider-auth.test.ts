import { test } from "node:test"
import assert from "node:assert/strict"
import { signInCode, fromIntegrations, fromV1Providers, sortProviders } from "./provider-auth.ts"

test("integrations become providers; MCP servers are left out", () => {
  const list = fromIntegrations([
    { id: "anthropic", name: "Anthropic", methods: [{ type: "key" }], connections: [{ type: "credential", id: "cred_1" }] },
    { id: "device-only", name: "X", methods: [{ type: "oauth" }], connections: [] },
    { id: "mcp_123", name: "android_device" },
  ])
  assert.deepEqual(list.map((p) => [p.id, p.connected, p.acceptsKey, p.credentialID]), [
    ["anthropic", true, true, "cred_1"],
    ["device-only", false, false, undefined],
  ])
})

test("connected first, then common ones, then everything else by name", () => {
  const list = fromV1Providers([{ id: "zeta", name: "Zeta" }, { id: "openai", name: "OpenAI" }, { id: "anthropic", name: "Anthropic" }, { id: "rare", name: "Rare" }, { id: "abc", name: "Abc" }], ["zeta"])
  assert.deepEqual(sortProviders(list, "").map((p) => p.id), ["zeta", "anthropic", "openai", "abc", "rare"])
  assert.deepEqual(sortProviders(list, "RAR").map((p) => p.id), ["rare"])
})

test("ChatGPT sign-ins are offered best first, and ones that need a form are left out", () => {
  const [openai] = fromIntegrations([
    { id: "openai", name: "OpenAI", methods: [{ type: "key" }, { type: "oauth", id: "chatgpt-token-sharing", label: "a" }, { type: "oauth", id: "chatgpt-browser", label: "b" }, { type: "oauth", id: "x", label: "c", form: [] }], connections: [] },
  ])
  assert.deepEqual(openai.signIns?.map((m) => m.id), ["chatgpt-browser", "chatgpt-token-sharing"])
  assert.equal(openai.acceptsKey, true)
})

test("the code to type over is found in the instructions", () => {
  assert.equal(signInCode("Enter code: UZIW-JNJI5"), "UZIW-JNJI5")
  assert.equal(signInCode("Complete authorization in your browser. This window will close automatically."), null)
})
