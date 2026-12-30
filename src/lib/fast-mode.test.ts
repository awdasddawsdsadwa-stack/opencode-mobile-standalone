import { test } from "node:test"
import assert from "node:assert/strict"
import { fastTwin } from "./fast-mode.ts"

test("fast mode is offered only where there is a fast twin, both ways", () => {
  const models = [{ id: "astra" }, { id: "astra-fast" }, { id: "luna" }, { id: "alone-fast" }]
  assert.deepEqual(fastTwin("astra", models), { on: false, other: "astra-fast" })
  assert.deepEqual(fastTwin("astra-fast", models), { on: true, other: "astra" })
  assert.equal(fastTwin("luna", models), null)
  assert.equal(fastTwin("alone-fast", models), null)
  assert.equal(fastTwin(undefined, models), null)
})
