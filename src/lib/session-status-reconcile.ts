/**
 * What to change so the app agrees with the engine about which chats are
 * working. Events are missed while Android has the app paused, and all of them
 * when it closed the app, so both directions happen: a finished chat still
 * marked busy, and a working chat with no Stop button.
 *
 * `before` is the state from when the engine was asked. A chat whose status has
 * changed since then heard from the engine more recently and is left alone.
 */
export function statusCorrections<S extends { type: string }>(
  before: Record<string, S>,
  current: Record<string, S>,
  running: ReadonlySet<string>,
  /** False when only some projects answered: then a chat that isn't listed may still be working. */
  complete: boolean,
): { busy: string[]; idle: string[] } {
  const untouched = (id: string) => before[id] === current[id]
  return {
    busy: [...running].filter((id) => untouched(id) && (current[id]?.type ?? "idle") === "idle"),
    idle: complete ? Object.keys(current).filter((id) => untouched(id) && current[id].type !== "idle" && !running.has(id)) : [],
  }
}

/**
 * Only for servers that can't say what is running. Decide whether a session the client believes is "busy" has actually
 * finished, based on the tail of its message history.
 *
 * Why this exists (issue #123): `sessionStatus`/`sending` are SSE-driven —
 * the server's busy -> idle `session.status` event is the only thing that
 * normally clears them. If the network drops while a session is busy and
 * that busy -> idle event fires DURING the outage, it is lost: SSE reconnect
 * resumes the stream from "now", it does not replay missed events. Without a
 * resync, the UI shows a stuck 'processing' spinner forever even though the
 * server finished long ago.
 *
 * Heuristic: idle iff the most recent message is an assistant message that
 * has terminated — either it completed normally (`time.completed` set) or it
 * ended in error (`error` set; the server still finalizes the message on
 * error, it just never gets a successful `time.completed`). Anything else —
 * the last message is a user prompt still awaiting a reply, or an assistant
 * message that hasn't finished streaming — means the run may still be in
 * progress server-side. Callers MUST treat that as "still busy" and leave the
 * local state alone: this heuristic only ever clears a stale busy flag, it
 * never forces a session busy that the server hasn't reported as such, so a
 * genuinely still-busy session is never clobbered.
 */
export function isSessionActuallyIdle(
  messages:
    | readonly { role?: unknown; time?: { completed?: unknown } | null; error?: unknown; finish?: unknown }[]
    | null
    | undefined,
): boolean {
  if (!messages || messages.length === 0) return false
  const last = messages[messages.length - 1]
  if (last.role !== "assistant") return false
  // Each step of a run is its own completed message. After this one the agent goes on.
  if (last.finish === "tool-calls" && !last.error) return false
  return Boolean(last.time?.completed) || Boolean(last.error)
}
