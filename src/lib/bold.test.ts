import { test } from "node:test"
import assert from "node:assert/strict"
import { splitBold } from "./bold.ts"

const show = (s: string) => splitBold(s).map((p) => (p.bold ? `<b>${p.text}</b>` : p.text)).join("")

test("leftover bold is found, and stray spaces move outside it", () => {
  assert.equal(show(" **already exists** inside"), " <b>already exists</b> inside")
  assert.equal(show("** already exists** inside"), " <b>already exists</b> inside")
  assert.equal(show("a **b **c and **d**"), "a <b>b</b> c and <b>d</b>")
})

test("other asterisks are left alone", () => {
  for (const s of ["2 ** 8", "a * b * c", "****", "** **", "*one*", "unclosed **bold", ""]) assert.equal(show(s), s)
  assert.equal(splitBold("plain").length, 1)
})
