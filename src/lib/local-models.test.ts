import { test } from "node:test"
import assert from "node:assert/strict"
import { addressesOf, cleanAddress, ownFirst, loadedContext, providerConfig, providerID, readServer, runningContext } from "./local-models.ts"

test("addresses are understood the way people type them", () => {
  for (const typed of ["192.168.1.20", "192.168.1.20:11434", " http://192.168.1.20:11434/ ", "http://192.168.1.20:11434/v1"]) assert.equal(cleanAddress(typed), "http://192.168.1.20:11434", typed)
  assert.equal(cleanAddress("my-pc.local:1234"), "http://my-pc.local:1234")
  assert.equal(cleanAddress("https://pc.tail1.ts.net"), "https://pc.tail1.ts.net")
  for (const no of ["", "two words", "1.2.3.4:99999", "ftp://x"]) assert.equal(cleanAddress(no), null, no)
})

test("Ollama says what each model can do, and embedding models are left out", async () => {
  const show: Record<string, unknown> = {
    "qwen3:8b": { capabilities: ["completion", "tools"], model_info: { "qwen3.context_length": 262144 } },
    "gemma3:4b": { capabilities: ["completion", "vision"], model_info: { "gemma3.context_length": 8192 } },
    "nomic:latest": { capabilities: ["embedding"] },
  }
  const server = await readServer("http://pc:11434", async (url, body) => (url.endsWith("/api/tags") ? { models: Object.keys(show).map((model) => ({ model })) } : show[(body as { model: string }).model]))
  assert.deepEqual(server.models, [
    { id: "qwen3:8b", tools: true, sees: false, context: 32768 },
    { id: "gemma3:4b", tools: false, sees: true, context: 8192 },
  ])
  assert.equal(providerID(server), "pc-ollama")
  const config = providerConfig(server, "")
  assert.equal(config.options.baseURL, "http://pc:11434/v1")
  assert.deepEqual(config.models["gemma3:4b"].modalities.input, ["text", "image"])
})

test("LM Studio is read through OpenAI's API", async () => {
  const get = async (url: string) => {
    if (!url.endsWith("/v1/models")) throw new Error("404")
    return { data: [{ id: "qwen2.5-vl-7b" }, { id: "text-embedding-nomic" }] }
  }
  const server = await readServer("http://pc:1234", get)
  assert.deepEqual(server.models.map((m) => [m.id, m.sees]), [["qwen2.5-vl-7b", true]])
  assert.equal(providerID(server), "pc-lmstudio")
  await assert.rejects(readServer("http://pc:80", async () => ({ hi: 1 })), /isn't Ollama/)
})

test("LM Studio's own list says which models can use tools", async () => {
  const data = [
    { id: "a", type: "llm", capabilities: ["tool_use"], max_context_length: 131072, loaded_context_length: 4096 },
    { id: "b", type: "vlm", capabilities: [], max_context_length: 131072 },
    { id: "c", type: "llm" },
    { id: "e", type: "embeddings" },
  ]
  const get = async (url: string) => {
    if (url.endsWith("/api/v0/models")) return { data }
    throw new Error("404")
  }
  const server = await readServer("http://pc:1234", get)
  assert.deepEqual(server.models.map((m) => [m.id, m.tools, m.sees]), [["a", true, false], ["b", false, true], ["c", null, false]])
  assert.equal(await runningContext("http://pc:1234", "a", get), 4096)
  assert.equal(await runningContext("http://pc:1234", "b", get), null)
})

test("saved servers are places to look, and the real context is read", async () => {
  assert.deepEqual(addressesOf([{ url: "http://100.64.0.9:4096" }, { url: "http://127.0.0.1:4097" }, { url: "http://100.64.0.9:5000/x" }]), ["http://100.64.0.9:11434", "http://100.64.0.9:1234"])
  const calls: string[] = []
  const get = async (url: string) => {
    calls.push(url)
    return url.endsWith("/api/ps") ? { models: [{ model: "a", context_length: 4096 }] } : {}
  }
  assert.equal(await loadedContext("http://pc", "a", get), 4096)
  assert.equal(await loadedContext("http://pc", "b", get), null)
  assert.equal(calls[0], "http://pc/api/generate")
})

test("a model on this phone is named so, with the context llama-server gives it", async () => {
  const server = await readServer("http://127.0.0.1:8080", async (url) => {
    if (!url.endsWith("/v1/models")) throw new Error("404")
    return { data: [{ id: "dory", meta: { n_ctx: 12288 } }] }
  })
  assert.equal(server.models[0].context, 12288)
  assert.equal(providerID(server), "pc-phone")
})

test("the user's own models come first in the list", () => {
  assert.deepEqual(ownFirst([{ id: "opencode" }, { id: "pc-ollama" }, { id: "openai" }]).map((p) => p.id), ["pc-ollama", "opencode", "openai"])
})
