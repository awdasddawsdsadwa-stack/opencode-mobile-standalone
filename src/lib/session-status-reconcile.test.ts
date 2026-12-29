import { test } from "node:test"
import assert from "node:assert/strict"
import { isSessionActuallyIdle, statusCorrections } from "./session-status-reconcile.ts"
import type { Message } from "./sdk.ts"

const userMsg = (id: string, overrides: Partial<Message> = {}): Message => ({
  id,
  sessionID: "s1",
  role: "user",
  time: { created: 1 },
  ...overrides,
})

const assistantMsg = (id: string, overrides: Partial<Message> = {}): Message => ({
  id,
  sessionID: "s1",
  role: "assistant",
  time: { created: 1 },
  ...overrides,
})

test("no messages -> still busy (nothing to reconcile from)", () => {
  assert.equal(isSessionActuallyIdle(undefined), false)
  assert.equal(isSessionActuallyIdle(null), false)
  assert.equal(isSessionActuallyIdle([]), false)
})

test("last message is a completed assistant reply -> idle (the missed-event case)", () => {
  const messages = [userMsg("u1"), assistantMsg("a1", { time: { created: 1, completed: 5 } })]
  assert.equal(isSessionActuallyIdle(messages), true)
})

test("last message is an assistant reply that errored out -> idle", () => {
  const messages = [userMsg("u1"), assistantMsg("a1", { error: { message: "boom" } })]
  assert.equal(isSessionActuallyIdle(messages), true)
})

test("last message is a user prompt awaiting a reply -> still busy", () => {
  const messages = [assistantMsg("a1", { time: { created: 1, completed: 5 } }), userMsg("u2")]
  assert.equal(isSessionActuallyIdle(messages), false)
})

test("last message is an assistant reply still streaming (no completed, no error) -> still busy", () => {
  const messages = [userMsg("u1"), assistantMsg("a1")]
  assert.equal(isSessionActuallyIdle(messages), false)
})

test("a follow-up user prompt after a completed assistant reply -> still busy again", () => {
  // Server queued a second turn: the previous reply completed, but a new user
  // message was appended after it, so the run may be in progress again.
  const messages = [
    userMsg("u1"),
    assistantMsg("a1", { time: { created: 1, completed: 5 } }),
    userMsg("u2"),
  ]
  assert.equal(isSessionActuallyIdle(messages), false)
})

test("a finished step that called tools is not the end of the run", () => {
  const step = { time: { created: 1, completed: 5 }, finish: "tool-calls" }
  assert.equal(isSessionActuallyIdle([userMsg("u1"), assistantMsg("a1", step)]), false)
  assert.equal(isSessionActuallyIdle([userMsg("u1"), assistantMsg("a1", { ...step, error: { message: "boom" } })]), true)
})

const busy = { type: "busy" }
const idle = { type: "idle" }

test("a chat that is working gets its Stop button back after the app was closed", () => {
  assert.deepEqual(statusCorrections({}, {}, new Set(["a"]), true), { busy: ["a"], idle: [] })
  const wrong = { a: idle }
  assert.deepEqual(statusCorrections(wrong, wrong, new Set(["a"]), true), { busy: ["a"], idle: [] })
})

test("a chat that finished while away stops spinning", () => {
  const seen = { a: busy, b: { type: "retry" }, c: busy }
  assert.deepEqual(statusCorrections(seen, seen, new Set(["c"]), true), { busy: [], idle: ["a", "b"] })
  assert.deepEqual(statusCorrections(seen, seen, new Set(["c"]), false).idle, [], "not when a project didn't answer")
})

test("news that arrived while asking wins over the answer", () => {
  assert.deepEqual(statusCorrections({ a: busy }, { a: idle }, new Set(["a"]), true), { busy: [], idle: [] })
  assert.deepEqual(statusCorrections({}, { a: busy }, new Set(), true), { busy: [], idle: [] })
})
