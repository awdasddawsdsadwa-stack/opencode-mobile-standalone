import { test } from "node:test"
import assert from "node:assert/strict"
import { updateText } from "./update-text.ts"

const base = { available: { version: "0.5.8" }, phase: "idle", done: 0, total: 0, error: null }

test("a download shows how far it is, and has nothing to tap", () => {
  const text = updateText({ ...base, phase: "downloading", done: 58_500_000, total: 117_000_000 }, "0.5.7")
  assert.equal(text.action, null)
  assert.deepEqual(text.values, { version: "0.5.8", percent: 50, done: 59, total: 117 })
})

test("before the size is known it says it is connecting", () => {
  assert.equal(updateText({ ...base, phase: "downloading" }, "0.5.7").body, "update.connecting")
})

test("the install question can be asked again", () => {
  assert.equal(updateText({ ...base, phase: "installing" }, "0.5.7").action, "update.install")
  assert.equal(updateText({ ...base, phase: "failed", error: "x" }, "0.5.7").action, "common.retry")
})
