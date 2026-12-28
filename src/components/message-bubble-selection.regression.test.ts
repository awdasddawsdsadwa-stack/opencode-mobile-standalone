import { test } from "node:test"
import assert from "node:assert/strict"
import { readFileSync } from "node:fs"
import { fileURLToPath } from "node:url"
import path from "node:path"

// Same approach as wide-content-scroll.regression.test.ts: this repo's test
// runtime is node:test with no React Native renderer, so assert on the real
// component source instead of skipping component-level coverage.
//
// The reported regression: dragging sideways inside a code block selected the
// message instead of scrolling it, and holding a message popped a menu. Both
// came from the bubble being a touchable: upstream long-pressed USER bubbles
// only (for Edit), selection support widened that to every bubble, and a slow
// horizontal drag inside a bubble stays inside its bounds — so the touchable
// keeps the press. Message actions are now buttons under the message and the
// bubble itself is a plain View with no press handling at all.

const here = path.dirname(fileURLToPath(import.meta.url))
const read = (rel: string) => readFileSync(path.join(here, rel), "utf8")

test("the bubble has no press or long-press of its own", () => {
  const src = read("chat/MessageBubble.tsx")
  assert.match(src, /<View\s+style=\{\[\s+s\.bubble,/)
  assert.doesNotMatch(src, /onLongPress/, "holding a message must not pop anything")
  assert.doesNotMatch(src, /activeOpacity/, "the bubble is not a touchable")
  assert.doesNotMatch(src, /<TouchableOpacity\s+[^>]*style=\{\[\s+s\.bubble/, "the bubble must be a plain View")
  assert.doesNotMatch(src, /onPress=\{onLongPress|handleMessageLongPress/, "no long-press handler left")
})

test("message actions are labelled buttons under the message", () => {
  const src = read("chat/MessageBubble.tsx")
  assert.match(src, /onSelectText\?: \(messageID: string\) => void/)
  assert.match(src, /onEdit\?: \(messageID: string\) => void/)
  assert.match(src, /\{onSelectText && hasSelectableContent\(parts\) && \(/)
  assert.match(src, /\{isUser && onEdit && \(/)

  // Every action is an IconButton, which carries a spoken label and a full
  // touch target, and acts on this message by id.
  for (const [id, handler] of [
    ["message-copy", "void copy()"],
    ["message-select-text", "onSelectText(message.id)"],
    ["message-edit", "onEdit(message.id)"],
  ]) {
    const line = src.split("\n").find((l) => l.includes(`testID={\`${id}-\${message.id}\`}`))
    assert.ok(line, `${id} button exists`)
    assert.ok(line.includes("<IconButton"), `${id} is an IconButton`)
    assert.ok(line.includes(`onPress={() => ${handler}}`), `${id} calls its handler`)
    assert.match(line, /label=\{/, `${id} has an accessible label`)
  }

  // Below the content, so a drag that starts in a code block never lands on them.
  assert.ok(src.indexOf("<ToolGroup") < src.indexOf("message-copy"))
})

test("a multi-step answer has one set of actions, under its last step", () => {
  const src = read("chat/MessageBubble.tsx")
  assert.match(src, /message\.finish !== "tool-calls"/)
})

test("message text is not inline-selectable on Android", () => {
  const src = read("chat/MessageBubble.tsx")
  assert.match(src, /selectable=\{Platform\.OS === "ios"\}/)
  // No always-on selectable anywhere in the bubble body.
  const code = src
    .split("\n")
    .filter((line) => !line.trim().startsWith("//"))
    .join("\n")
    .replace(/\{\/\*[\s\S]*?\*\/\}/g, "") // JSX block comments mention selection
    .replaceAll('selectable={Platform.OS === "ios"}', "")
    .replaceAll("selectable={false}", "")
  assert.ok(!code.includes("selectable"), "bubble text selects only through the sheet on Android")
})

test("the session screen wires the buttons to single-implementation handlers", () => {
  const src = readFileSync(path.join(here, "..", "..", "app", "session", "[id].tsx"), "utf8")
  assert.match(src, /onSelectText=\{openSelectTextSheet\}/)
  assert.match(src, /onEdit=\{startEditFlow\}/)
  assert.doesNotMatch(src, /handleMessageLongPress/, "the long-press action sheet is gone")
  assert.doesNotMatch(src, /type AlertButton/, "unused with the sheet removed")
  assert.doesNotMatch(src, /import \{ hasSelectableContent, messagePartsToSelectableText \}/)
  // No half-migrated leftover: the sheet text and the revert flow each live in
  // exactly one place, shared by the buttons.
  assert.doesNotMatch(src, /setTextSheet\(sheetText\)/)
  assert.equal(src.split("revertToMessage(").length - 1, 1, "the revert flow must exist once, in startEditFlow")
})
