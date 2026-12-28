import { test } from "node:test"
import assert from "node:assert/strict"
import { StreamBatcher } from "./stream-batcher.ts"

function setup() {
  const box = { state: "", writes: 0 }
  const batcher = new StreamBatcher<string>((fold) => {
    box.state = fold(box.state)
    box.writes++
  }, 5)
  return { box, batcher }
}

test("a burst becomes one ordered write", async () => {
  const { box, batcher } = setup()
  for (const c of "hello") batcher.push((s) => s + c)
  assert.equal(box.writes, 0)
  await new Promise((r) => setTimeout(r, 20))
  assert.deepEqual(box, { state: "hello", writes: 1 })
})

test("flush applies at once and leaves no timer behind", async () => {
  const { box, batcher } = setup()
  batcher.push((s) => s + "a")
  batcher.flush()
  batcher.flush()
  await new Promise((r) => setTimeout(r, 15))
  assert.deepEqual(box, { state: "a", writes: 1 })
})

test("clear drops queued updates", async () => {
  const { box, batcher } = setup()
  batcher.push((s) => s + "a")
  batcher.clear()
  await new Promise((r) => setTimeout(r, 15))
  assert.equal(box.writes, 0)
})
