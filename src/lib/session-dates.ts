import type { Session } from "./sdk"

export type DateGroup = "today" | "yesterday" | "week" | "month" | "older"

/** Which heading a chat belongs under, by calendar day rather than elapsed hours. */
export function dateGroup(timestamp: number, now: number = Date.now()): DateGroup {
  const midnight = new Date(now)
  midnight.setHours(0, 0, 0, 0)
  const daysAgo = (days: number) => {
    const d = new Date(midnight)
    d.setDate(d.getDate() - days)
    return d.getTime()
  }
  if (timestamp >= midnight.getTime()) return "today"
  if (timestamp >= daysAgo(1)) return "yesterday"
  if (timestamp >= daysAgo(7)) return "week"
  if (timestamp >= daysAgo(30)) return "month"
  return "older"
}

export type SidebarRow = { type: "header"; group: DateGroup } | { type: "session"; session: Session }

/** Newest-first rows with date headings, filtered by title or project folder. */
export function sidebarRows(sessions: Session[], query: string, now: number = Date.now()): SidebarRow[] {
  const q = query.trim().toLowerCase()
  const matches = sessions
    .filter((s) => !q || (s.title ?? "").toLowerCase().includes(q) || (s.directory ?? "").toLowerCase().includes(q))
    .sort((a, b) => b.time.updated - a.time.updated)
  const rows: SidebarRow[] = []
  let current: DateGroup | null = null
  for (const session of matches) {
    const group = dateGroup(session.time.updated, now)
    if (group !== current) {
      rows.push({ type: "header", group })
      current = group
    }
    rows.push({ type: "session", session })
  }
  return rows
}
