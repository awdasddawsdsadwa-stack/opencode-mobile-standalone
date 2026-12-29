import { create } from "zustand"
import * as SecureStore from "expo-secure-store"
import * as Crypto from "expo-crypto"
import { PermissionsAndroid, Platform } from "react-native"
import StandaloneRuntime, {
  type AdbDiscoveryState,
  type AdbStatus,
  type LocalServerStatus,
  type RuntimeInfo,
  type McpConfigItem,
  type SkillItem,
  type WorkspaceList,
  type DevToolsStatus,
} from "../../modules/standalone-runtime"
import type { ServerApi } from "../lib/api-detect"
import { DEFAULT_PROXY_LIST_URL, fetchProxyCandidates } from "../lib/infinite"
import { probeServer } from "../lib/sdk"
import { BUILT_IN_ID, useConnections } from "./connections"

const STANDALONE_PREFS_KEY = "opencode_standalone_prefs"
export const STANDALONE_CONNECTION_URL = "http://127.0.0.1:4096"

/** What the user needs to know about the engine on this phone. */
export type EngineState = "unavailable" | "starting" | "ready" | "stopped" | "failed"

interface StandalonePrefs {
  port: number
  /** Folder the engine starts in. Empty means the app's own workspace. */
  workDir: string
  /** Project the user last worked in on this phone. */
  projectDir: string
  useAdbForServer: boolean
  infiniteEnabled: boolean
  infiniteProxyListUrl: string
  infiniteCustomProxies: string
  setupCompleted: boolean
  /** The user answered the background prompt on the home screen. */
  backgroundAsked: boolean
  /** The start-up card with Android's permissions was answered. */
  permissionsAsked: boolean
  serverPassword: string
}

const DEFAULT_PREFS: StandalonePrefs = {
  port: 4096,
  workDir: "",
  projectDir: "",
  useAdbForServer: false,
  infiniteEnabled: false,
  infiniteProxyListUrl: DEFAULT_PROXY_LIST_URL,
  infiniteCustomProxies: "",
  setupCompleted: false,
  backgroundAsked: false,
  permissionsAsked: false,
  serverPassword: "",
}

interface StandaloneState extends StandalonePrefs {
  loaded: boolean
  booting: boolean
  engine: EngineState
  workspaces: WorkspaceList | null
  devTools: DevToolsStatus | null
  /** Null until checked. False when Android may restrict the app off screen. */
  backgroundAllowed: boolean | null
  runtimeInfo: RuntimeInfo | null
  serverStatus: LocalServerStatus | null
  serverLogs: string[]
  adbDiscovery: AdbDiscoveryState
  adbStatus: AdbStatus
  infiniteActiveProxy: string | null
  infiniteRotationsCount: number
  infiniteLastEvent: string | null
  mcps: McpConfigItem[]
  skills: SkillItem[]
  busy: boolean
  error: string | null

  load: (skipRefresh?: boolean) => Promise<void>
  refreshStatus: () => Promise<void>
  updatePrefs: (patch: Partial<StandalonePrefs>) => Promise<void>
  markSetupCompleted: () => Promise<void>
  /** Start the engine if needed. Leaves an active remote server alone unless `activate` is set. */
  ensureBuiltInServerRunning: (options?: { activate?: boolean }) => Promise<boolean>
  startServer: (proxyUrl?: string | null) => Promise<LocalServerStatus | null>
  stopServer: () => Promise<void>
  rotateProxyAndRestart: () => Promise<string | null>
  loadWorkspaces: () => Promise<void>
  /** Create a project folder and return its path. */
  createProject: (name: string, shared: boolean) => Promise<string>
  refreshDevTools: () => Promise<void>
  installDevTools: () => Promise<void>
  startShizukuNotificationSetup: () => Promise<void>
  stopShizukuNotificationSetup: () => Promise<void>
  startAdbDiscovery: () => Promise<void>
  stopAdbDiscovery: () => Promise<void>
  pairAdb: (host: string, port: number, code: string) => Promise<boolean>
  connectAdb: (host: string, port: number) => Promise<AdbStatus>
  disconnectAdb: () => Promise<void>
  /** True when phone access came back without pairing again. */
  turnOnPhoneAccess: () => Promise<boolean>
  requestBackground: () => Promise<void>
  execShell: (command: string, useAdb: boolean) => Promise<{ exitCode: number; stdout: string; stderr: string }>
  loadExtensions: () => Promise<void>
  saveMcp: (name: string, type: "remote" | "local", target: string, enabled: boolean) => Promise<void>
  deleteMcp: (name: string) => Promise<void>
  saveSkill: (name: string, content: string) => Promise<void>
  deleteSkill: (name: string) => Promise<void>
}

type Startup = { ok: true; api: ServerApi } | { ok: false; reason: string }

/**
 * Wait until our server answers as opencode, with our password. Checking the
 * response matters: 1.x answers 401 without credentials, and 2.x serves its web
 * page for unknown routes, so "got a 200" would accept anything on the port.
 */
async function waitUntilReady(port: number, password: string, timeoutMs = 90_000): Promise<Startup> {
  const deadline = Date.now() + timeoutMs
  let delayMs = 100
  while (Date.now() < deadline) {
    try {
      const { api } = await probeServer({ baseUrl: `http://127.0.0.1:${port}`, auth: { username: "opencode", password } })
      return { ok: true, api }
    } catch {
      // Not listening yet.
    }
    // Don't sit out the timeout when the process is already gone for good.
    const status = await StandaloneRuntime?.getServerStatus().catch(() => null)
    if (status && !status.running && !status.restarting && status.lastError) return { ok: false, reason: status.lastError }
    await new Promise((r) => setTimeout(r, delayMs))
    delayMs = Math.min(500, Math.round(delayMs * 1.5))
  }
  return { ok: false, reason: "The engine did not answer in time" }
}

function generateLocalPassword(): string {
  return Crypto.randomUUID().replace(/-/g, "")
}

const messageOf = (e: unknown) => (e instanceof Error ? e.message : String(e))

let startup: Promise<boolean> | null = null

/** Start (or restart) the engine, wait until it answers, and connect the app to it. */
async function launchEngine(restart: boolean, activate: boolean): Promise<boolean> {
  const native = StandaloneRuntime
  if (!native) return false
  const { setState: set, getState: get } = useStandalone
  // Coming back to a healthy engine is only a check; don't flash "starting".
  const wasReady = !restart && get().engine === "ready"
  set(wasReady ? { booting: true } : { booting: true, engine: "starting", error: null })
  try {
    if (!get().loaded) await get().load(true)
    if (!get().serverPassword) await get().updatePrefs({ serverPassword: generateLocalPassword() })
    const { port, workDir, projectDir, useAdbForServer, serverPassword, infiniteActiveProxy } = get()

    const info = await native.getRuntimeInfo()
    if (!info.binaryFound) {
      // Not a failure to retry: this build has no engine for this processor.
      set({ runtimeInfo: info, engine: "unavailable" })
      return false
    }
    const current = await native.getServerStatus()
    if (wasReady && !current.running) set({ engine: "starting" })
    if (restart || !current.running) {
      await native.startLocalServer(port, workDir, infiniteActiveProxy, useAdbForServer, serverPassword)
    }
    const result = await waitUntilReady(port, serverPassword)
    await get().refreshStatus()
    if (!result.ok) {
      set({ engine: "failed", error: result.reason })
      return false
    }
    set({ engine: "ready", error: null })
    const { activeConnection, connectBuiltInLocal } = useConnections.getState()
    if (activate || !activeConnection || activeConnection.id === BUILT_IN_ID) {
      await connectBuiltInLocal(port, serverPassword, projectDir || workDir || undefined, result.api)
    }
    return true
  } catch (e) {
    set({ engine: "failed", error: messageOf(e) })
    return false
  } finally {
    set({ booting: false })
  }
}

export const useStandalone = create<StandaloneState>((set, get) => ({
  ...DEFAULT_PREFS,
  loaded: false,
  booting: false,
  engine: StandaloneRuntime ? "starting" : "unavailable",
  workspaces: null,
  devTools: null,
  backgroundAllowed: null,
  runtimeInfo: null,
  serverStatus: null,
  serverLogs: [],
  adbDiscovery: { running: false, pairDevices: [], connectDevices: [] },
  adbStatus: { connected: false, host: null, port: null, uid: null, lastError: null },
  infiniteActiveProxy: null,
  infiniteRotationsCount: 0,
  infiniteLastEvent: null,
  mcps: [],
  skills: [],
  busy: false,
  error: null,

  load: async (skipRefresh = false) => {
    let nextPrefs: StandalonePrefs = { ...DEFAULT_PREFS }
    try {
      const raw = await SecureStore.getItemAsync(STANDALONE_PREFS_KEY)
      if (raw) {
        const parsed = JSON.parse(raw) as Partial<StandalonePrefs>
        nextPrefs = { ...DEFAULT_PREFS, ...parsed }
      }
    } catch {
      // Use defaults
    }
    if (!nextPrefs.serverPassword) {
      nextPrefs.serverPassword = generateLocalPassword()
      await SecureStore.setItemAsync(STANDALONE_PREFS_KEY, JSON.stringify(nextPrefs)).catch(() => {})
    }
    set({ ...nextPrefs, loaded: true })
    if (!skipRefresh) await get().refreshStatus()
  },

  updatePrefs: async (patch) => {
    const current = get()
    const next = { ...DEFAULT_PREFS }
    for (const key of Object.keys(DEFAULT_PREFS) as Array<keyof StandalonePrefs>) {
      Object.assign(next, { [key]: patch[key] ?? current[key] })
    }
    set(next)
    await SecureStore.setItemAsync(STANDALONE_PREFS_KEY, JSON.stringify(next))
  },

  markSetupCompleted: async () => {
    await get().updatePrefs({ setupCompleted: true })
  },

  refreshStatus: async () => {
    if (!StandaloneRuntime) return
    try {
      const [runtimeInfo, serverStatus, serverLogs, adbStatus, adbDiscovery, backgroundAllowed] = await Promise.all([
        StandaloneRuntime.getRuntimeInfo(),
        StandaloneRuntime.getServerStatus(),
        StandaloneRuntime.getServerLogs(150),
        StandaloneRuntime.getAdbStatus(),
        StandaloneRuntime.getAdbDiscoveryState(),
        StandaloneRuntime.isBackgroundAllowed(),
      ])
      set({ runtimeInfo, serverStatus, serverLogs, adbStatus, adbDiscovery, backgroundAllowed })
    } catch (e) {
      set({ error: messageOf(e) })
    }
  },

  ensureBuiltInServerRunning: ({ activate = false } = {}) => {
    if (!StandaloneRuntime) return Promise.resolve(false)
    // Several screens ask for this at launch; they all get the same attempt.
    startup ??= launchEngine(false, activate).finally(() => {
      startup = null
    })
    return startup
  },

  startServer: async (proxyUrl = null) => {
    if (!StandaloneRuntime) return null
    await startup
    set({ busy: true, infiniteActiveProxy: proxyUrl })
    try {
      await launchEngine(true, false)
      return get().serverStatus
    } finally {
      set({ busy: false })
    }
  },

  stopServer: async () => {
    if (!StandaloneRuntime) return
    set({ busy: true, error: null })
    try {
      await StandaloneRuntime.stopLocalServer()
      set({ engine: "stopped" })
      await get().refreshStatus()
    } catch (e) {
      set({ error: messageOf(e) })
    } finally {
      set({ busy: false })
    }
  },

  rotateProxyAndRestart: async () => {
    const { infiniteProxyListUrl, infiniteCustomProxies, infiniteActiveProxy, infiniteRotationsCount } = get()
    set({ busy: true, infiniteLastEvent: "Fetching exit-IP proxies..." })
    try {
      const candidates = await fetchProxyCandidates(infiniteProxyListUrl, infiniteCustomProxies)
      const nextProxy = candidates.find((p) => p !== infiniteActiveProxy) ?? candidates[0] ?? null
      if (!nextProxy) {
        set({ infiniteLastEvent: "No working proxy candidates found" })
        return null
      }
      set({
        infiniteActiveProxy: nextProxy,
        infiniteRotationsCount: infiniteRotationsCount + 1,
        infiniteLastEvent: `Rotated exit proxy to ${nextProxy}`,
      })
      await get().stopServer()
      await get().startServer(nextProxy)
      return nextProxy
    } catch (e) {
      set({ infiniteLastEvent: messageOf(e) })
      return null
    } finally {
      set({ busy: false })
    }
  },

  loadWorkspaces: async () => {
    if (!StandaloneRuntime) return
    try {
      set({ workspaces: await StandaloneRuntime.listWorkspaces() })
    } catch (e) {
      set({ error: messageOf(e) })
    }
  },

  createProject: async (name, shared) => {
    if (!StandaloneRuntime) throw new Error("Only available on Android")
    const path = await StandaloneRuntime.createWorkspace(name, shared)
    await get().loadWorkspaces()
    return path
  },

  refreshDevTools: async () => {
    if (!StandaloneRuntime) return
    set({ devTools: await StandaloneRuntime.getDevToolsStatus().catch(() => null) })
  },

  installDevTools: async () => {
    if (!StandaloneRuntime) return
    set({ busy: true, error: null })
    try {
      set({ devTools: await StandaloneRuntime.installDevTools() })
    } catch (e) {
      set({ error: messageOf(e) })
      throw e
    } finally {
      set({ busy: false })
    }
  },

  startShizukuNotificationSetup: async () => {
    if (!StandaloneRuntime) return
    if (Platform.OS === "android" && Platform.Version >= 33) {
      await PermissionsAndroid.request(PermissionsAndroid.PERMISSIONS.POST_NOTIFICATIONS).catch(() => {})
    }
    await StandaloneRuntime.startAdbPairingNotification()
    await get().refreshStatus()
    await StandaloneRuntime.openDeveloperSettings()
  },

  stopShizukuNotificationSetup: async () => {
    if (!StandaloneRuntime) return
    await StandaloneRuntime.stopAdbPairingNotification()
    await get().refreshStatus()
  },

  startAdbDiscovery: async () => {
    if (!StandaloneRuntime) return
    await StandaloneRuntime.startAdbDiscovery()
    await get().refreshStatus()
  },

  stopAdbDiscovery: async () => {
    if (!StandaloneRuntime) return
    await StandaloneRuntime.stopAdbDiscovery()
    await get().refreshStatus()
  },

  pairAdb: async (host, port, code) => {
    if (!StandaloneRuntime) return false
    set({ busy: true, error: null })
    try {
      const ok = await StandaloneRuntime.pairAdb(host, port, code)
      await get().refreshStatus()
      return ok
    } catch (e) {
      set({ error: messageOf(e) })
      return false
    } finally {
      set({ busy: false })
    }
  },

  connectAdb: async (host, port) => {
    if (!StandaloneRuntime) {
      return { connected: false, host: null, port: null, uid: null, lastError: "Android only" }
    }
    set({ busy: true, error: null })
    try {
      const adbStatus = await StandaloneRuntime.connectAdb(host, port)
      set({ adbStatus })
      return adbStatus
    } catch (e) {
      const msg = messageOf(e)
      set({ error: msg })
      return { connected: false, host: null, port: null, uid: null, lastError: msg }
    } finally {
      set({ busy: false })
    }
  },

  disconnectAdb: async () => {
    if (!StandaloneRuntime) return
    await StandaloneRuntime.disconnectAdb()
    await get().refreshStatus()
  },

  turnOnPhoneAccess: async () => {
    if (!StandaloneRuntime) return false
    const adbStatus = await StandaloneRuntime.turnOnPhoneAccess()
    set({ adbStatus })
    return adbStatus.connected
  },

  requestBackground: async () => {
    await get().updatePrefs({ backgroundAsked: true })
    await StandaloneRuntime?.requestBackground()
  },

  loadExtensions: async () => {
    if (!StandaloneRuntime) return
    try {
      const res = await StandaloneRuntime.getMcpsAndSkills()
      set({ mcps: res.mcps, skills: res.skills })
    } catch (e) {
      set({ error: messageOf(e) })
    }
  },

  saveMcp: async (name, type, target, enabled) => {
    if (!StandaloneRuntime) return
    await StandaloneRuntime.saveMcpConfig(name, type, target, enabled)
    await get().loadExtensions()
  },

  deleteMcp: async (name) => {
    if (!StandaloneRuntime) return
    await StandaloneRuntime.deleteMcpConfig(name)
    await get().loadExtensions()
  },

  saveSkill: async (name, content) => {
    if (!StandaloneRuntime) return
    await StandaloneRuntime.saveSkill(name, content)
    await get().loadExtensions()
  },

  deleteSkill: async (name) => {
    if (!StandaloneRuntime) return
    await StandaloneRuntime.deleteSkill(name)
    await get().loadExtensions()
  },

  execShell: async (command, useAdb) => {
    if (!StandaloneRuntime) {
      throw new Error("StandaloneRuntime unavailable")
    }
    return StandaloneRuntime.execCommand(command, get().workDir, useAdb)
  },
}))

// Remember which project is open on this phone, so the next launch starts there.
useConnections.subscribe(({ activeConnection }, previous) => {
  if (activeConnection?.id !== BUILT_IN_ID || previous.activeConnection?.id !== BUILT_IN_ID) return
  const directory = activeConnection.directory ?? ""
  if (directory === (previous.activeConnection.directory ?? "")) return
  void useStandalone.getState().updatePrefs({ projectDir: directory }).catch(() => {})
})
