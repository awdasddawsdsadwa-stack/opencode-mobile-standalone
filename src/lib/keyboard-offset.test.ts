import { test } from "node:test"
import assert from "node:assert/strict"
import { readFileSync } from "node:fs"
import { composerBottomPadding, IOS_KEYBOARD_VERTICAL_OFFSET, keyboardVerticalOffset } from "./keyboard-offset.ts"

const read = (path: string) => readFileSync(new URL(`../../${path}`, import.meta.url), "utf8")

test("only iOS uses KeyboardAvoidingView's offset", () => {
  assert.equal(keyboardVerticalOffset("ios"), IOS_KEYBOARD_VERTICAL_OFFSET)
  assert.equal(keyboardVerticalOffset("android"), 0)
})

test("the composer clears the navigation bar, and sits close to an open keyboard", () => {
  assert.equal(composerBottomPadding(false, 48), 58)
  assert.equal(composerBottomPadding(false, 0), 10)
  assert.equal(composerBottomPadding(true, 48), 8)
})

test("Android makes room for the keyboard natively on every version, and nothing in JS adds to it", () => {
  for (const file of ["android/app/src/main/java/cc/agentlabs/opencode/MainActivity.kt", "plugins/withKeyboardInsets.js"]) {
    const source = read(file)
    assert.match(source, /setOnApplyWindowInsetsListener/)
    assert.match(source, /Type\.ime\(\)/)
    assert.doesNotMatch(source, /VANILLA_ICE_CREAM/, `${file} must not limit this to some versions`)
  }
  for (const screen of ["app/index.tsx", "app/session/[id].tsx", "app/terminal.tsx"]) {
    assert.doesNotMatch(read(screen), /keyboardPadding|endCoordinates/, screen)
  }
})

test("no form sits in a separate Android window, where the keyboard would cover it", () => {
  // A <Modal> is its own window and never gets MainActivity's keyboard padding.
  assert.doesNotMatch(read("src/components/ui.tsx"), /\bModal\b/)
})
