import { test } from "node:test"
import assert from "node:assert/strict"
import { fromIntegrations, fromV1Providers, sortProviders } from "./provider-auth.ts"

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

test("connected first, then common ones; search reaches the rest", () => {
  const list = fromV1Providers([{ id: "zeta", name: "Zeta" }, { id: "openai", name: "OpenAI" }, { id: "anthropic", name: "Anthropic" }, { id: "rare", name: "Rare" }], ["zeta"])
  assert.deepEqual(sortProviders(list, "").map((p) => p.id), ["zeta", "anthropic", "openai"])
  assert.deepEqual(sortProviders(list, "RAR").map((p) => p.id), ["rare"])
})
