import { describe, it } from "node:test"
import assert from "node:assert/strict"
import { classifyOpenCodeError, parseProxyList } from "./infinite.ts"

describe("infinite helpers", () => {
  it("classifies rotation, rate-limit, and noop errors", () => {
    assert.equal(classifyOpenCodeError("Usage limit reached for free tier"), "rotate")
    assert.equal(classifyOpenCodeError("insufficient_quota"), "rotate")
    assert.equal(classifyOpenCodeError("HTTP 429 Too Many Requests"), "ask")
    assert.equal(classifyOpenCodeError("context_length_exceeded"), "noop")
    assert.equal(classifyOpenCodeError("invalid_api_key"), "noop")
  })

  it("parses plain-text proxy lists and deduplicates entries", () => {
    const raw = `
      # comment
      1.2.3.4:8080
      http://1.2.3.4:8080
      https://5.6.7.8:3128
      not-a-proxy
    `
    assert.deepEqual(parseProxyList(raw), ["http://1.2.3.4:8080", "http://5.6.7.8:3128"])
  })

  it("parses Geonode JSON proxy responses", () => {
    const raw = JSON.stringify({
      data: [
        { ip: "9.10.11.12", port: "8000" },
        { ip: "9.10.11.12", port: "8000" },
        { ip: "13.14.15.16", port: 8080 },
      ],
    })
    assert.deepEqual(parseProxyList(raw), ["http://9.10.11.12:8000", "http://13.14.15.16:8080"])
  })
})
