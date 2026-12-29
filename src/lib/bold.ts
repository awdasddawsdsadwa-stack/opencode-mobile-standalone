/**
 * Split text on `**bold**` that a markdown parser left alone. Models often put
 * a stray space inside the asterisks, which markdown doesn't count as bold,
 * and readers then see the asterisks.
 */
export function splitBold(text: string): Array<{ text: string; bold: boolean }> {
  const out: Array<{ text: string; bold: boolean }> = []
  let last = 0
  for (const match of text.matchAll(/\*\*(?!\*)([^*\n]*[^*\s][^*\n]*)\*\*(?!\*)/g)) {
    const inner = match[1]
    const before = text.slice(last, match.index) + (inner.match(/^\s*/)?.[0] ?? "")
    if (before) out.push({ text: before, bold: false })
    out.push({ text: inner.trim(), bold: true })
    last = match.index + match[0].length
    const trailing = inner.match(/\s*$/)?.[0] ?? ""
    if (trailing) out.push({ text: trailing, bold: false })
  }
  if (last < text.length || out.length === 0) out.push({ text: text.slice(last), bold: false })
  return out
}
