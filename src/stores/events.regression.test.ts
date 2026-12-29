import { test } from "node:test"
import assert from "node:assert/strict"
import { readFileSync } from "node:fs"

// The event stream has no replay, so every gap needs the same full catch-up.
// Doing only part of it left steps missing from the open chat, and a working
// chat without its Stop button.
const source = readFileSync(new URL("./events.ts", import.meta.url), "utf8")
const body = (start: string, end: string) => source.slice(source.indexOf(start), source.indexOf(end, source.indexOf(start)))

test("catching up covers status, prompts and the open chat's messages", () => {
  const catchUp = body("function catchUp()", "\n}")
  for (const call of ["resyncStatuses()", "refreshAllPending()", "refreshMessages()"]) assert.ok(catchUp.includes(call), call)
})

test("it runs on every new stream, and on return to the app before anything can skip it", () => {
  assert.match(source, /if \(!resynced\) \{\s*resynced = true\s*catchUp\(\)/)
  const resume = source.slice(source.indexOf("  reconnectNow: () => {"))
  assert.ok(resume.indexOf("catchUp()") < resume.indexOf('get().transport === "live"'), "a stream that looks alive must not skip it")
})
