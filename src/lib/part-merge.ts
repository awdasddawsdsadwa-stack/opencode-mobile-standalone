import type { Part } from "./sdk"

/**
 * Put a streamed part into a message's part list.
 *
 * Opening a chat mid-answer gives us a snapshot that is ahead of the stream:
 * the stream only carries text from the moment we connected. Text therefore
 * never shrinks here; the final event has the whole text and always wins.
 */
export function upsertPart(parts: Part[], part: Part): Part[] {
  const index = parts.findIndex((p) => p.id === part.id)
  if (index < 0) return [...parts, part]
  const existing = parts[index]
  const streamed = part.type === "text" || part.type === "reasoning"
  if (streamed && (existing.text ?? "").trimEnd().length > (part.text ?? "").length) return parts
  const next = parts.slice()
  next[index] = part
  return next
}
