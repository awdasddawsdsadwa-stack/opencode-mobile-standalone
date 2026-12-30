// Provider sign-in state, shaped the same for opencode 1.x and 2.x.
export interface ProviderAuth {
  id: string
  name: string
  connected: boolean
  /** Whether pasting an API key works. Others need a browser sign-in on the server. */
  acceptsKey: boolean
  /** Ways to sign in on the provider's own page, best first. */
  signIns?: SignInMethod[]
  /** Set when the app can remove the key again (2.x). */
  credentialID?: string
}

export interface SignInMethod {
  id: string
  label: string
}

/** A sign-in the engine is waiting on. */
export interface SignInAttempt {
  attemptID: string
  url: string
  instructions: string
  /** When the browser couldn't reach the engine, the address it ended up at can be pasted instead. */
  paste: boolean
  expires: number
}

/** The code in "Enter code: ABCD-1234", for methods that show one. */
export function signInCode(instructions: string): string | null {
  return /code:?\s+([A-Z0-9]{3,}(?:-[A-Z0-9]{3,})+)/i.exec(instructions)?.[1] ?? null
}

// The newest ChatGPT sign-in is known to refuse some Business accounts, so the one that works for most goes first.
const SIGN_IN_ORDER = ["chatgpt-browser", "chatgpt-token-sharing", "chatgpt-headless"]

export interface V2Integration {
  id: string
  name: string
  methods?: Array<{ type: string; id?: string; label?: string; form?: unknown }>
  connections?: Array<{ type?: string; id?: string; credentialID?: string }>
}

/** One that needs a form filled in first can't be started from here. */
export function signInMethods(i: V2Integration): SignInMethod[] {
  return (i.methods ?? [])
    .flatMap((m) => (m.type === "oauth" && m.id && !m.form ? [{ id: m.id, label: m.label || i.name || i.id }] : []))
    .sort((a, b) => SIGN_IN_ORDER.indexOf(a.id) - SIGN_IN_ORDER.indexOf(b.id))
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
        signIns: signInMethods(i),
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
