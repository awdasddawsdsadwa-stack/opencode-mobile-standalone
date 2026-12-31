import { AppState } from "react-native"
import { retryDelay, settle } from "../lib/catalog-policy"
import { ownFirst } from "../lib/local-models"
import { create } from "zustand"
import { useConnections } from "./connections"
import type { Agent, Command } from "../lib/sdk"
import { chooseModelSelection } from "../lib/model-selection"
import { useSettings } from "./settings"

export interface ProviderModel {
  id: string
  name: string
  reasoning: boolean
  attachment: boolean
  /** False for one that can only chat. */
  tool_call?: boolean
  limit?: { context: number; output: number }
  variants?: Record<string, { reasoningEffort?: string }>
}

export interface Provider {
  id: string
  name: string
  connected: boolean
  models: ProviderModel[]
}

interface ModelSelection {
  providerID: string
  modelID: string
}

function sameModel(left: ModelSelection | null, right: ModelSelection | null) {
  return left?.providerID === right?.providerID && left?.modelID === right?.modelID
}

interface CatalogState {
  /** What the user picked in each chat since the app started. Wins over what the chat used before. */
  picked: Record<string, { model: ModelSelection; variant: string | null }>
  agents: Agent[]
  commands: Command[]
  providers: Provider[]
  defaults: Record<string, string>
  // Current selections
  agent: string // agent name, e.g. "build"
  model: ModelSelection | null
  variant: string | null // model variant for reasoning effort (e.g. "low", "medium", "high")
  loaded: boolean

  // Actions
  load: (directory?: string) => Promise<void>
  setAgent: (name: string) => void
  setModel: (selection: ModelSelection | null) => void
  /** The user picked this model: remember it for this chat, for new chats and for later launches. */
  chooseModel: (selection: ModelSelection, sessionID?: string) => void
  setVariant: (variant: string | null, sessionID?: string) => void
  cycleAgent: (direction?: 1 | -1) => void
}

/**
 * The model to send with. Right after the app opens the list of models is still
 * loading, and sending without one would quietly use the engine's default
 * instead of the model the user picked last.
 */
export function modelToSend(): ModelSelection | undefined {
  const { model, loaded } = useCatalog.getState()
  return model ?? (loaded ? undefined : (useSettings.getState().lastModel ?? undefined))
}

/**
 * Wait until the engine lists a provider that was just saved. It reads its
 * settings by itself, but on a slow phone that takes a while. False when it
 * doesn't come.
 */
export async function waitForProvider(id: string, timeoutMs = 30_000): Promise<boolean> {
  const end = Date.now() + timeoutMs
  for (;;) {
    await new Promise((r) => setTimeout(r, 1500))
    await useCatalog.getState().load(useConnections.getState().activeConnection?.directory)
    if (useCatalog.getState().providers.some((p) => p.id === id)) return true
    if (Date.now() >= end) return false
  }
}

// The server the list came from: models of one don't stand in for another's.
let listedFrom: string | null = null
let emptySince: number | null = null
let tries = 0
let retry: ReturnType<typeof setTimeout> | null = null

export const useCatalog = create<CatalogState>((set, get) => ({
  agents: [],
  picked: {},
  commands: [],
  providers: [],
  defaults: {},
  agent: "",
  model: null,
  variant: null,
  loaded: false,

  load: async (directory) => {
    const connState = useConnections.getState()
    const client = directory
      ? (connState.clientForDirectory(directory) ?? connState.client)
      : connState.client
    if (!client) return
    const server = connState.activeConnection?.id ?? null

    const [agentResult, commandResult, providerResult] = await Promise.all([
      client.agent.list().catch(() => null),
      client.command.list().catch(() => null),
      client.provider.list().catch(() => null),
    ])

    // The user switched servers while this one was thinking.
    if ((useConnections.getState().activeConnection?.id ?? null) !== server) return
    const sameServer = listedFrom === server
    if (!sameServer) {
      emptySince = null
      tries = 0
    }

    const agents = Array.isArray(agentResult) ? agentResult : sameServer ? get().agents : []
    const commands = Array.isArray(commandResult) ? commandResult : sameServer ? get().commands : []

    // Parse provider response: { all: [...], default: {...}, connected: [...] }
    const raw = providerResult
    const connected = new Set(Array.isArray(raw?.connected) ? raw.connected : [])
    const defaults = raw?.default || {}
    const fresh: Provider[] | null = Array.isArray(raw?.all)
      ? raw.all
          .filter((p) => connected.has(p.id))
          .map((p) => ({
            id: p.id,
            name: p.name || p.id,
            connected: connected.has(p.id),
            models: Object.values(p.models || {})
              .filter((m) => m.status !== "deprecated")
              .map((m) => ({
                id: m.id,
                name: m.name || m.id,
                reasoning: m.reasoning ?? false,
                attachment: m.attachment ?? false,
                tool_call: m.tool_call,
                limit: m.limit,
                variants: m.variants,
              })),
          }))
          .filter((p) => p.models.length > 0)
      : null

    if (fresh?.length || !fresh) emptySince = null
    else emptySince ??= Date.now()
    const { providers, settled } = settle({ fresh, kept: sameServer ? get().providers : [], emptyForMs: emptySince ? Date.now() - emptySince : 0 })
    listedFrom = server
    if (retry) clearTimeout(retry)
    retry = null
    if (settled) tries = 0
    // In the background nobody waits for it, and coming back loads it anyway.
    else if (AppState.currentState === "active") retry = setTimeout(() => void get().load(directory), retryDelay(tries++))

    // Filter out hidden agents
    const visible = agents.filter((a) => !a.hidden)

    // Default agent
    const current = get().agent
    // Reset a stale agent that doesn't exist in this project (e.g. after
    // switching projects) instead of keeping a name the server will reject.
    const agent = current && visible.some((a) => a.name === current) ? current : visible[0]?.name || ""

    // Default model: keep valid existing selection; otherwise prefer connected
    // provider defaults, then first connected model; agent model is last fallback.
    const existing = get().model ?? useSettings.getState().lastModel
    const defaultAgent = visible[0]
    const model = chooseModelSelection({
      providers,
      defaults,
      existing,
      agentModel: defaultAgent?.model || null,
    })
    const known = settled || providers.length > 0

    set((state) => ({
      agents: visible,
      commands,
      providers: ownFirst(providers),
      defaults,
      agent,
      model: known ? model : state.model,
      variant: !known || sameModel(state.model, model) ? state.variant : null,
      loaded: known,
    }))
  },

  setAgent: (name) => {
    const match = get().agents.find((a) => a.name === name)
    if (!match) return
    const model = match.model || get().model
    set((state) => ({
      agent: name,
      model,
      variant: sameModel(state.model, model) ? state.variant : null,
    }))
  },

  setModel: (selection) =>
    set((state) => ({
      model: selection,
      variant: sameModel(state.model, selection) ? state.variant : null,
    })),

  chooseModel: (selection, sessionID) => {
    get().setModel(selection)
    if (sessionID) set((state) => ({ picked: { ...state.picked, [sessionID]: { model: selection, variant: state.variant } } }))
    void useSettings.getState().setLastModel(selection).catch(() => {})
  },

  setVariant: (variant, sessionID) =>
    set((state) => ({
      variant,
      ...(sessionID && state.model ? { picked: { ...state.picked, [sessionID]: { model: state.model, variant } } } : {}),
    })),

  cycleAgent: (direction = 1) => {
    const { agents, agent } = get()
    const primary = agents.filter((a) => a.mode === "primary" || a.mode === "all")
    if (primary.length < 2) return
    const idx = primary.findIndex((a) => a.name === agent)
    const next = (idx + direction + primary.length) % primary.length
    get().setAgent(primary[next].name)
  },
}))
