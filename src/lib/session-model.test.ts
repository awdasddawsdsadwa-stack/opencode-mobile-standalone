import { test } from "node:test"
import assert from "node:assert/strict"
import { readFileSync } from "node:fs"
import { lastUsedModel, quickVariant } from "./session-model.ts"

test("a chat opens with the model it last used", () => {
  const a = { role: "assistant", providerID: "p", modelID: "old" }
  assert.deepEqual(lastUsedModel([a, { role: "user" }]), { providerID: "p", modelID: "old" })
  assert.deepEqual(lastUsedModel([a, { role: "user", model: { providerID: "p", modelID: "new" } }]), { providerID: "p", modelID: "new" })
  assert.equal(lastUsedModel([{ role: "user" }]), null)
})

test("the assistant thinks as little as the model allows", () => {
  assert.equal(quickVariant({ low: {}, high: {}, max: {} }), "low")
  assert.equal(quickVariant({ minimal: {}, low: {} }), "minimal")
  assert.equal(quickVariant({ high: {} }), undefined)
  assert.equal(quickVariant(undefined), undefined)
})

test("new messages never change the model the user picked", () => {
  // The chat used to copy the model from the newest message on every change, so
  // a pick was gone before it could be used.
  const screen = readFileSync(new URL("../../app/session/[id].tsx", import.meta.url), "utf8")
  const effect = screen.slice(screen.indexOf("// Start from the model"))
  const deps = effect.slice(effect.indexOf("}, ["), effect.indexOf("])") + 1)
  assert.equal(deps, "}, [currentSession?.id, hasMessages]")
  assert.match(effect.slice(0, 600), /picked\[/)
})

test("sending never bypasses the picked model while the list is loading", () => {
  for (const file of ["../../app/index.tsx", "../../app/session/[id].tsx"]) {
    const source = readFileSync(new URL(file, import.meta.url), "utf8")
    assert.match(source, /sendMessage\(text, modelToSend\(\),/, file)
  }
})

test("a tap picks a model even while the search keyboard is open", () => {
  assert.match(readFileSync(new URL("../components/chat/ModelPicker.tsx", import.meta.url), "utf8"), /keyboardShouldPersistTaps="handled"/)
})
