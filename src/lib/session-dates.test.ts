import { test } from "node:test"
import assert from "node:assert/strict"
import { dateGroup, sidebarRows } from "./session-dates.ts"
import type { Session } from "./sdk"

const now = new Date(2026, 5, 15, 9, 0).getTime()
const at = (day: number, hour = 12) => new Date(2026, 5, day, hour).getTime()
const session = (id: string, updated: number, directory = "/p/app"): Session =>
  ({ id, title: `Chat ${id}`, directory, time: { created: updated, updated } }) as Session

test("groups go by calendar day", () => {
  assert.equal(dateGroup(at(15, 1), now), "today")
  assert.equal(dateGroup(at(14, 23), now), "yesterday") // 10 hours ago
  assert.equal(dateGroup(at(9), now), "week")
  assert.equal(dateGroup(at(1), now), "month")
  assert.equal(dateGroup(new Date(2025, 0, 1).getTime(), now), "older")
})

test("rows are newest first with one heading per group", () => {
  const rows = sidebarRows([session("a", at(1)), session("b", at(15, 8)), session("c", at(15, 7))], "", now)
  assert.deepEqual(rows.map((r) => (r.type === "header" ? r.group : r.session.id)), ["today", "b", "c", "month", "a"])
})

test("search matches titles and folders", () => {
  const list = [session("a", at(15), "/p/shop"), session("b", at(15), "/p/blog")]
  assert.deepEqual(sidebarRows(list, " SHOP ", now).filter((r) => r.type === "session").length, 1)
  assert.deepEqual(sidebarRows(list, "zzz", now), [])
})
