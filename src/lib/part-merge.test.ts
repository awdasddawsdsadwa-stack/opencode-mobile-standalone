import { test } from "node:test"
import assert from "node:assert/strict"
import { upsertPart } from "./part-merge.ts"
import { toMessageWithParts, V2EventTranslator } from "./v2-shape.ts"
import type { Part } from "./sdk"

const text = (id: string, value: string): Part => ({ id, messageID: "m", type: "text", text: value })

test("text grows but never shrinks", () => {
  const start = [text("a", "Hello wor")]
  assert.equal(upsertPart(start, text("a", "Hel")), start)
  assert.equal(upsertPart(start, text("a", "Hello world"))[0].text, "Hello world")
  // The server trims trailing space when a part ends.
  assert.equal(upsertPart([text("a", "Done. ")], text("a", "Done."))[0].text, "Done.")
})

test("tools always take the newest state", () => {
  const tool = (status: "running" | "completed"): Part => ({ id: "t", messageID: "m", type: "tool", state: { status } })
  assert.equal(upsertPart([tool("running")], tool("completed"))[0].state?.status, "completed")
})

test("saved and live versions of a 2.x message share part ids", () => {
  const [saved] = toMessageWithParts([
    {
      id: "msg_1",
      type: "assistant",
      time: { created: 1 },
      content: [
        { type: "reasoning", text: "Hm" },
        { type: "text", text: "Let me" },
        { type: "tool", id: "call_1", name: "read", state: { status: "running" } },
      ],
    },
  ])
  const live = new V2EventTranslator()
  const at = (type: string, data: object) =>
    live
      .translate({ id: "e", type, created: 1, data: { sessionID: "s", assistantMessageID: "msg_1", ...data } } as never)
      .flatMap((e) => (e.type === "message.part.updated" ? [e.properties.part as Part] : []))
  const events = [
    ...at("session.reasoning.delta", { ordinal: 0, delta: "Hmm" }),
    ...at("session.text.delta", { ordinal: 0, delta: "Let me look" }),
    ...at("session.tool.success", { id: "call_1", name: "read" }),
  ]
  const merged = events.reduce(upsertPart, saved.parts)
  assert.equal(merged.length, 3, "nothing is shown twice")
  assert.equal(merged[1].text, "Let me look")
})
