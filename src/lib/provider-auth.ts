// Provider sign-in state, shaped the same for opencode 1.x and 2.x.
export interface ProviderAuth {
  id: string
  name: string
  connected: boolean
  /** Whether pasting an API key works. Others need a browser sign-in on the server. */
  acceptsKey: boolean
  /** Set when the app can remove the key again (2.x). */
  credentialID?: string
}

export interface V2Integration {
  id: string
  name: string
  methods?: Array<{ type: string }>
  connections?: Array<{ type?: string; id?: string; credentialID?: string }>
}

export function fromIntegrations(items: V2Integration[]): ProviderAuth[] {
  return items
    .filter((i) => !i.id.startsWith("mcp_"))
    .map((i) => {
      const saved = i.connections?.find((c) => c.credentialID ?? c.id)
      return {
        id: i.id,
        name: i.name || i.id,
        connected: (i.connections?.length ?? 0) > 0,
        acceptsKey: Boolean(i.methods?.some((m) => m.type === "key")),
        credentialID: saved?.credentialID ?? saved?.id,
      }
    })
}

export function fromV1Providers(all: Array<{ id: string; name: string }>, connected: string[]): ProviderAuth[] {
  const on = new Set(connected)
  return all.map((p) => ({ id: p.id, name: p.name || p.id, connected: on.has(p.id), acceptsKey: true }))
}

// Shown first when nothing is typed; everything else is one search away.
const COMMON = ["opencode", "anthropic", "openai", "google", "openrouter", "deepseek", "groq", "mistral", "xai", "github-copilot"]

export function sortProviders(list: ProviderAuth[], query: string): ProviderAuth[] {
  const q = query.trim().toLowerCase()
  const rank = (p: ProviderAuth) => {
    const i = COMMON.indexOf(p.id)
    return (p.connected ? 0 : 1000) + (i < 0 ? COMMON.length : i)
  }
  return list
    .filter((p) => (q ? p.name.toLowerCase().includes(q) || p.id.includes(q) : p.connected || COMMON.includes(p.id)))
    .sort((a, b) => rank(a) - rank(b) || a.name.localeCompare(b.name))
}
