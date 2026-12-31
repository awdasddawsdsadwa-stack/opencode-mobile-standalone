/** Models that run on the user's own computer: Ollama, LM Studio, and anything else that speaks OpenAI's API. */

export interface LocalModel {
  id: string
  /** Null when the server doesn't say. */
  tools: boolean | null
  sees: boolean
  context: number
}

export interface LocalServer {
  kind: "ollama" | "other"
  /** Without a path, such as http://192.168.1.20:11434 */
  address: string
  models: LocalModel[]
}

export const OLLAMA_PORT = 11434
export const LM_STUDIO_PORT = 1234
/** What the setup steps have the PC use. More needs more memory than most have. */
const CONTEXT = 32768

/** What people type: with or without http, port or path. Null when it can't be an address. */
export function cleanAddress(text: string): string | null {
  const m = /^(https?:\/\/)?(\[[0-9a-f:]+\]|[a-z0-9.-]+)(?::(\d{1,5}))?(?:\/.*)?$/i.exec(text.trim())
  if (!m) return null
  const secure = m[1]?.toLowerCase() === "https://"
  const port = m[3] ? Number(m[3]) : secure ? null : OLLAMA_PORT
  if (port !== null && (port < 1 || port > 65535)) return null
  return `${secure ? "https" : "http"}://${m[2].toLowerCase()}${port === null ? "" : `:${port}`}`
}

export function providerID(server: Pick<LocalServer, "kind" | "address">): string {
  if (isThisPhone(server.address)) return "pc-phone"
  if (server.kind === "ollama") return "pc-ollama"
  return server.address.endsWith(`:${LM_STUDIO_PORT}`) ? "pc-lmstudio" : "pc-models"
}

/** A model server in another app here, such as Termux. */
export function isThisPhone(address: string): boolean {
  return /^https?:\/\/(localhost|127\.\d+\.\d+\.\d+|\[::1\])(:|$)/i.test(address)
}

/** The user's own computers first: they are few, and were added on purpose. */
export function ownFirst<T extends { id: string }>(providers: readonly T[]): T[] {
  const own = (p: T) => p.id.startsWith("pc-")
  return [...providers.filter(own), ...providers.filter((p) => !own(p))]
}

export function providerName(id: string): string {
  if (id === "pc-phone") return "On this phone"
  return id === "pc-ollama" ? "Ollama on my PC" : id === "pc-lmstudio" ? "LM Studio on my PC" : "Models on my PC"
}

type Get = (url: string, body?: unknown) => Promise<unknown>

/** Ask the server at [address] what it has. Throws with a reason to show. */
export async function readServer(address: string, get: Get): Promise<LocalServer> {
  const tags = (await get(`${address}/api/tags`).catch(() => null)) as { models?: Array<{ name?: string; model?: string }> } | null
  if (Array.isArray(tags?.models)) {
    const names = tags.models.flatMap((m) => m.model ?? m.name ?? [])
    const models = await Promise.all(names.map((id) => describe(address, id, get)))
    return { kind: "ollama", address, models: models.filter((m): m is LocalModel => m !== null) }
  }
  // LM Studio's own list says more than OpenAI's.
  const own = (await get(`${address}/api/v0/models`).catch(() => null)) as { data?: StudioModel[] } | null
  if (Array.isArray(own?.data) && own.data.some((m) => m.type)) {
    const models = own.data.flatMap((m) =>
      m.id && m.type !== "embeddings"
        ? [{ id: m.id, tools: m.capabilities ? m.capabilities.includes("tool_use") : null, sees: m.type === "vlm", context: Math.min(m.loaded_context_length ?? m.max_context_length ?? CONTEXT, CONTEXT) }]
        : [],
    )
    return { kind: "other", address, models }
  }
  const list = (await get(`${address}/v1/models`)) as { data?: Array<{ id?: string; meta?: { n_ctx?: number } }> } | null
  if (!Array.isArray(list?.data)) throw new Error("Something answers there, but it isn't Ollama or LM Studio.")
  return {
    kind: "other",
    address,
    models: list.data.flatMap((m) => (m.id && !/embed/i.test(m.id) ? [{ id: m.id, tools: null, sees: /vl\b|vision|llava/i.test(m.id), context: Math.min(m.meta?.n_ctx ?? CONTEXT, CONTEXT) }] : [])),
  }
}

interface StudioModel {
  id?: string
  type?: string
  capabilities?: string[]
  max_context_length?: number
  loaded_context_length?: number
}

async function describe(address: string, id: string, get: Get): Promise<LocalModel | null> {
  const info = (await get(`${address}/api/show`, { model: id }).catch(() => null)) as { capabilities?: string[]; model_info?: Record<string, unknown> } | null
  const can = info?.capabilities
  // Embedding models can't chat. An older Ollama doesn't say what a model can do.
  if (can && !can.includes("completion")) return null
  const most = Object.entries(info?.model_info ?? {}).find(([key]) => key.endsWith(".context_length"))?.[1]
  return { id, tools: can ? can.includes("tools") : null, sees: can?.includes("vision") ?? false, context: typeof most === "number" ? Math.min(most, CONTEXT) : CONTEXT }
}

/** OpenCode's own instructions and tools take about 7,000 tokens before the user has said a word. */
export const LEAST_CONTEXT = 16384

/** How much this Ollama really lets a model remember, which its own settings decide. Null when it can't say. */
export async function loadedContext(address: string, id: string, get: Get): Promise<number | null> {
  // Without a prompt this only loads the model.
  await get(`${address}/api/generate`, { model: id, stream: false })
  return runningContext(address, id, get)
}

/** The same for a model that is loaded already. Null when it isn't, or can't say. */
export async function runningContext(address: string, id: string, get: Get): Promise<number | null> {
  if (!address.endsWith(`:${LM_STUDIO_PORT}`)) {
    const ollama = await contextInOllama(address, id, get)
    if (ollama !== null) return ollama
  }
  const studio = (await get(`${address}/api/v0/models`).catch(() => null)) as { data?: StudioModel[] } | null
  return (Array.isArray(studio?.data) ? studio.data : []).find((m) => m.id === id)?.loaded_context_length ?? null
}

async function contextInOllama(address: string, id: string, get: Get): Promise<number | null> {
  const running = (await get(`${address}/api/ps`).catch(() => null)) as { models?: Array<{ name?: string; model?: string; context_length?: number }> } | null
  return (Array.isArray(running?.models) ? running.models : []).find((m) => m.model === id || m.name === id)?.context_length ?? null
}

/** Where models could be on the computers whose OpenCode the user already connected to, such as over Tailscale. */
export function addressesOf(servers: ReadonlyArray<{ url: string }>): string[] {
  const hosts = servers.flatMap((x) => /^https?:\/\/(\[[^\]]+\]|[^/:?#]+)/i.exec(x.url)?.[1] ?? []).filter((h) => !/^(localhost|127\.|\[::1\])/i.test(h))
  return [...new Set(hosts)].flatMap((h) => [`http://${h}:${OLLAMA_PORT}`, `http://${h}:${LM_STUDIO_PORT}`])
}

/** The engine's settings for these models. */
export function providerConfig(server: LocalServer, key: string) {
  return {
    name: providerName(providerID(server)),
    npm: "@ai-sdk/openai-compatible",
    options: {
      baseURL: `${server.address}/v1`,
      // Some clients refuse to start without one, and these servers ignore it.
      apiKey: key.trim() || "local",
      // Loading a large model can take minutes before the first word.
      timeout: false,
    },
    models: Object.fromEntries(
      server.models.map((m) => [
        m.id,
        {
          name: m.id.replace(/:latest$/, ""),
          tool_call: m.tools ?? true,
          attachment: m.sees,
          modalities: { input: m.sees ? ["text", "image"] : ["text"], output: ["text"] },
          limit: { context: m.context, output: Math.min(8192, Math.floor(m.context / 2)) },
        },
      ]),
    ),
  }
}
