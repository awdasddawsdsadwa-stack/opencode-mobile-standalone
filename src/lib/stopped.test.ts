import { test } from "node:test"
import assert from "node:assert/strict"
import { wasStopped } from "./stopped.ts"

test("Stop is told apart from real problems", () => {
  for (const m of ["Step interrupted", "Aborted", "The operation was aborted", "The operation was aborted."]) assert.ok(wasStopped(m), m)
  for (const m of ["No credit", "Connection aborted by server", "Rate limit reached"]) assert.ok(!wasStopped(m), m)
})
