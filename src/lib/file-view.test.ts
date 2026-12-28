import { test } from "node:test"
import assert from "node:assert/strict"
import { joinPath, languageOf, MAX_LINES, parentPath, sortEntries, viewableText } from "./file-view.ts"
import type { FileEntry } from "./sdk"

const entry = (name: string, type: "file" | "directory" = "file"): FileEntry => ({ name, path: name, absolute: `/${name}`, type, ignored: false })

test("folders come first and numbers sort naturally", () => {
  const names = sortEntries([entry("img10"), entry("src", "directory"), entry("img2"), entry("Api", "directory")]).map((e) => e.name)
  assert.deepEqual(names, ["Api", "src", "img2", "img10"])
})

test("paths join and climb without stray slashes", () => {
  assert.equal(joinPath("", "a"), "a")
  assert.equal(joinPath("a/b", "c"), "a/b/c")
  assert.equal(parentPath("a/b/c"), "a/b")
  assert.equal(parentPath("a"), "")
})

test("binary is refused and long files are cut", () => {
  assert.equal(viewableText("PNG\u0000\u0001"), null)
  assert.deepEqual(viewableText("hi"), { text: "hi", truncated: false })
  const long = viewableText("x\n".repeat(MAX_LINES + 10))
  assert.ok(long?.truncated && long.text.split("\n").length === MAX_LINES)
  assert.ok(viewableText("y".repeat(500_000))?.truncated)
})

test("language comes from the extension", () => {
  assert.equal(languageOf("a/b.TSX"), "tsx")
  assert.equal(languageOf("Makefile"), undefined)
})
