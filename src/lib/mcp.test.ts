import { test } from "node:test"
import assert from "node:assert/strict"
import { explainMcp, readMcpInput } from "./mcp.ts"

test("an address or a piece of settings can be pasted", () => {
  assert.deepEqual(readMcpInput(" http://127.0.0.1:8090/mcp "), { name: "local-app", url: "http://127.0.0.1:8090/mcp", headers: {} })
  assert.equal(readMcpInput("https://web.rustudio.org/mcp/abc")?.name, "rustudio")
  assert.deepEqual(readMcpInput('{"mcpServers":{"studio":{"type":"http","url":"https://x.io/mcp","headers":{"Authorization":"Bearer t"}}}}'), {
    name: "studio",
    url: "https://x.io/mcp",
    headers: { Authorization: "Bearer t" },
  })
  assert.equal(readMcpInput('"studio": {"url": "https://x.io/mcp"}')?.url, "https://x.io/mcp")
  for (const nothing of ["", "hello", "{", '{"mcpServers":{"a":{"command":"npx"}}}']) assert.equal(readMcpInput(nothing), null, nothing)
})

test("a closed app is told apart from a wrong address", () => {
  const down = { name: "a", status: "failed" as const, error: "Version negotiation probe failed: ECONNREFUSED: Unable to connect." }
  assert.match(explainMcp(down, "http://localhost:8090/mcp"), /Open that app/)
  assert.match(explainMcp(down, "https://x.io/mcp"), /Check the address/)
  assert.match(explainMcp({ name: "a", status: "needs_auth", error: "Unauthorized" }, ""), /sign in/)
})
