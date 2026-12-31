import { test } from "node:test"
import assert from "node:assert/strict"
import { EMPTY_FOR_MS, retryDelay, settle } from "./catalog-policy.ts"

test("an engine that is still starting doesn't empty the list", () => {
  assert.deepEqual(settle({ fresh: [], kept: ["a"], emptyForMs: 0 }), { providers: ["a"], settled: false })
  assert.deepEqual(settle({ fresh: null, kept: ["a"], emptyForMs: 0 }), { providers: ["a"], settled: false })
})

test("no answer never means there are no models", () => {
  assert.equal(settle({ fresh: null, kept: [], emptyForMs: EMPTY_FOR_MS * 9 }).settled, false)
})

test("an engine that keeps saying none is believed", () => {
  assert.deepEqual(settle({ fresh: [], kept: ["a"], emptyForMs: EMPTY_FOR_MS }), { providers: [], settled: true })
})

test("models are shown at once", () => {
  assert.deepEqual(settle({ fresh: ["b"], kept: ["a"], emptyForMs: 0 }), { providers: ["b"], settled: true })
})

test("it doesn't ask all the time", () => {
  assert.equal(retryDelay(0), 1500)
  assert.equal(retryDelay(50), 15_000)
})
