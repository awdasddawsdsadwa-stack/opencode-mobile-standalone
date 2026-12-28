// Pure helpers for the Files screen.
import type { FileEntry } from "./sdk"

export const MAX_LINES = 1500

/** Folders first, then files, each in natural order (img2 before img10). */
export function sortEntries(entries: FileEntry[]): FileEntry[] {
  const compare = new Intl.Collator(undefined, { numeric: true, sensitivity: "base" }).compare
  return [...entries].sort((a, b) => (a.type === b.type ? compare(a.name, b.name) : a.type === "directory" ? -1 : 1))
}

export function joinPath(dir: string, name: string): string {
  return dir ? `${dir}/${name}` : name
}

export function parentPath(path: string): string {
  return path.includes("/") ? path.slice(0, path.lastIndexOf("/")) : ""
}

/** Text ready to show, or null for binary content. */
export function viewableText(content: string): { text: string; truncated: boolean } | null {
  if (content.slice(0, 8000).includes("\u0000")) return null
  const lines = content.split("\n")
  const truncated = lines.length > MAX_LINES
  // One minified line can be megabytes, which would freeze the text layout.
  const text = (truncated ? lines.slice(0, MAX_LINES).join("\n") : content).slice(0, 400_000)
  return { text, truncated: truncated || text.length < content.length }
}

const LANGUAGES: Record<string, string> = {
  ts: "typescript", tsx: "tsx", js: "javascript", jsx: "jsx", mjs: "javascript", cjs: "javascript", py: "python", rs: "rust",
  kt: "kotlin", java: "java", json: "json", html: "html", css: "css", sh: "bash", yml: "yaml", yaml: "yaml", go: "go",
  rb: "ruby", swift: "swift", sql: "sql", xml: "xml", toml: "toml",
}

export function languageOf(path: string): string | undefined {
  return LANGUAGES[path.slice(path.lastIndexOf(".") + 1).toLowerCase()]
}
