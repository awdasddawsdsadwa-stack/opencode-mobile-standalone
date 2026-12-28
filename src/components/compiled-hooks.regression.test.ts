import { test } from "node:test"
import assert from "node:assert/strict"
import fs from "node:fs"
import path from "node:path"
import { createRequire } from "node:module"

// The app is built with the React Compiler (app.json, experiments.reactCompiler).
// It caches expressions, and `return { a: useRef(null) }` gets cached whole: the
// hook runs on the first render and is skipped on the next, which crashes the
// screen with "Should have a queue". The source looks fine and lint passes, so
// this compiles every file the way the build does and checks the result.
const require = createRequire(import.meta.url)
const babel = require("@babel/core")
const root = path.join(import.meta.dirname, "..", "..")

function sources(dir: string): string[] {
  return fs.readdirSync(dir, { withFileTypes: true }).flatMap((entry) => {
    const full = path.join(dir, entry.name)
    if (entry.isDirectory()) return sources(full)
    return /\.tsx?$/.test(entry.name) && !/\.test\.|\.d\.ts$/.test(entry.name) ? [full] : []
  })
}

function conditionalHooks(code: string, filename: string): string[] {
  const options = { filename, babelrc: false, configFile: false }
  const compiled = babel.transformSync(code, { ...options, parserOpts: { plugins: ["typescript", "jsx"] }, plugins: ["babel-plugin-react-compiler"] })
  const found: string[] = []
  babel.traverse(babel.parseSync(compiled.code, { ...options, parserOpts: { plugins: ["typescript", "jsx"] } }), {
    CallExpression(call: any) {
      const callee = call.node.callee
      const name = callee.type === "MemberExpression" ? callee.property.name : callee.name
      if (!/^use[A-Z]/.test(name ?? "")) return
      const owner = call.getFunctionParent()
      for (let p = call; p !== owner; p = p.parentPath) {
        const parent = p.parentPath
        // The test of an `if` and the left side of `a() || b` always run.
        const branch = parent.isIfStatement() || parent.isConditionalExpression() ? p.key !== "test" : parent.isLogicalExpression() && p.key === "right"
        if (branch) {
          found.push(name)
          break
        }
      }
    },
  })
  return found
}

test("no hook becomes conditional once the React Compiler has run", () => {
  const problems = ["app", "src"]
    .flatMap((dir) => sources(path.join(root, dir)))
    .flatMap((file) => conditionalHooks(fs.readFileSync(file, "utf8"), file).map((hook) => `${path.relative(root, file)}: ${hook}`))
  assert.deepEqual(problems, [])
})

test("the check catches the pattern that crashed the home screen", () => {
  const code = `import { useRef } from "react"\nexport function useSheets() { return { a: useRef(null), b: useRef(null) } }`
  assert.deepEqual(conditionalHooks(code, "x.tsx"), ["useRef", "useRef"])
})
