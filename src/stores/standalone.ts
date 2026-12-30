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

const DEAD_PROXY_TTL_MS = 10 * 60 * 1000
const deadProxies = new Map<string, number>()
const exhaustedExitIps = new Set<string>()
let directExitIpCache: string | null = null

function pruneDeadProxies() {
  const now = Date.now()
  for (const [proxy, expiresAt] of deadProxies.entries()) {
    if (expiresAt <= now) deadProxies.delete(proxy)
  }
  if (exhaustedExitIps.size > 50) exhaustedExitIps.clear()
}

const STANDALONE_PREFS_KEY = "opencode_standalone_prefs"
export const STANDALONE_CONNECTION_URL = "http://127.0.0.1:4096"

/** What the user needs to know about the engine on this phone. */
export type EngineState = "unavailable" | "starting" | "ready" | "stopped" | "failed"

export type EgressMode = "auto" | "warp" | "airplane" | "proxy"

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
  infiniteMode: EgressMode
  infiniteWarpProxyUrl: string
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
  infiniteMode: "auto",
  infiniteWarpProxyUrl: "http://127.0.0.1:40000",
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
  infiniteExitIp: string | null
  infiniteLatencyMs: number | null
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
  restartWarpApp: () => Promise<boolean>
  resetWarpRegistration: () => Promise<boolean>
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
  saveMcp: (name: string, type: "remote" | "local", target: string, enabled: boolean, headers?: Record<string, string>) => Promise<void>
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
  infiniteExitIp: null,
  infiniteLatencyMs: null,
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
    set({ busy: true, infiniteActiveProxy: proxyUrl, ...(proxyUrl ? {} : { infiniteExitIp: null, infiniteLatencyMs: null }) })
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

  resetWarpRegistration: async () => {
    if (!StandaloneRuntime) return false
    set({ busy: true, infiniteLastEvent: "Clearing WARP data (pm clear) & relaunching..." })
    try {
      const res = await StandaloneRuntime.resetWarpRegistration()
      if (res.ok) {
        // The engine keeps the proxy it was started with, so only a restart really makes it go direct.
        if (get().infiniteActiveProxy) await get().startServer(null)
        set({
          infiniteLastEvent: "WARP reset & reopened — approve onboarding/VPN prompt to get a new registration.",
        })
        return true
      }
      set({ infiniteLastEvent: res.error || "Failed to reset WARP registration" })
      return false
    } catch (e) {
      set({ infiniteLastEvent: messageOf(e) })
      return false
    } finally {
      set({ busy: false })
    }
  },

  restartWarpApp: async () => {
    if (!StandaloneRuntime) return false
    set({ busy: true, infiniteLastEvent: "Restarting Cloudflare WARP app via Device Shell..." })
    try {
      const res = await StandaloneRuntime.restartWarpApp()
      if (res.ok) {
        directExitIpCache = res.exitIp ?? directExitIpCache
        set({
          // With a proxy in use, that address is not the one the engine is seen with.
          ...(get().infiniteActiveProxy ? {} : { infiniteExitIp: res.exitIp }),
          infiniteLastEvent: res.exitIp ? `Restarted WARP app · IP ${res.exitIp}` : "Restarted WARP app",
        })
        return true
      }
      set({ infiniteLastEvent: res.error || "Failed to restart WARP app" })
      return false
    } catch (e) {
      set({ infiniteLastEvent: messageOf(e) })
      return false
    } finally {
      set({ busy: false })
    }
  },

  rotateProxyAndRestart: async () => {
    const {
      infiniteMode,
      infiniteWarpProxyUrl,
      infiniteProxyListUrl,
      infiniteCustomProxies,
      infiniteActiveProxy,
      infiniteExitIp,
      infiniteRotationsCount,
    } = get()
    set({ busy: true, infiniteLastEvent: "Checking egress options..." })
    try {
      // Remember exhausted exit IPs & dead proxies in module-level sets so we don't loop back.
      if (infiniteActiveProxy) deadProxies.set(infiniteActiveProxy, Date.now() + DEAD_PROXY_TTL_MS)
      if (infiniteExitIp) exhaustedExitIps.add(infiniteExitIp)
      pruneDeadProxies()

      if (StandaloneRuntime && (infiniteMode === "auto" || infiniteMode === "warp" || infiniteMode === "airplane")) {
        const egress = await StandaloneRuntime.getEgressInfo(infiniteWarpProxyUrl).catch(() => null)

        // 1) Local WARP / WireGuard proxy (127.0.0.1:40000) — fast, stable SSE streaming
        if ((infiniteMode === "auto" || infiniteMode === "warp") && egress?.warpReachable && egress.warpProxy) {
          const isNewIp = !egress.warpExitIp || !exhaustedExitIps.has(egress.warpExitIp)
          if (isNewIp || infiniteMode === "warp") {
            const lat = egress.warpLatencyMs != null ? `${egress.warpLatencyMs}ms` : "local"
            set({
              infiniteActiveProxy: egress.warpProxy,
              infiniteExitIp: egress.warpExitIp,
              infiniteLatencyMs: egress.warpLatencyMs,
              infiniteRotationsCount: infiniteRotationsCount + 1,
              infiniteLastEvent: `Using WARP proxy ${egress.warpProxy} · ${lat}${egress.warpExitIp ? ` · IP ${egress.warpExitIp}` : ""}`,
            })
            await get().stopServer()
            await get().startServer(egress.warpProxy)
            return egress.warpProxy
          }
        }

        // 2) Airplane-mode toggle via Device Shell (uid 2000) — fresh native carrier IP on cellular
        // On Wi-Fi it would only cut the connection and come back with the same address.
        if (infiniteMode === "airplane" && egress && !egress.isCellular) {
          set({ infiniteLastEvent: "Switch to mobile data first. On Wi-Fi this can't change your address." })
          return null
        }
        if (infiniteMode !== "warp" && egress?.isCellular && egress.deviceShellConnected) {
          set({ infiniteLastEvent: "Cycling Airplane mode via Device Shell for a fresh carrier IP..." })
          const cycle = await StandaloneRuntime.cycleAirplaneMode(directExitIpCache ?? infiniteExitIp)
          if (cycle.ok && cycle.newIp) {
            directExitIpCache = cycle.newIp
            set({
              infiniteActiveProxy: null,
              infiniteExitIp: cycle.newIp,
              infiniteLatencyMs: null,
              infiniteRotationsCount: infiniteRotationsCount + 1,
              infiniteLastEvent: cycle.changed
                ? `Carrier IP rotated: ${cycle.oldIp ?? "?"} → ${cycle.newIp}`
                : `Reconnected cellular · IP ${cycle.newIp}`,
            })
            await get().stopServer()
            await get().startServer(null)
            return `direct:${cycle.newIp}`
          }
          if (infiniteMode === "airplane") {
            set({ infiniteLastEvent: cycle.error || "Airplane mode toggle failed" })
            return null
          }
        }

        if (infiniteMode === "warp") {
          set({ infiniteLastEvent: `No WARP proxy listening at ${infiniteWarpProxyUrl}. Start a local WARP proxy or switch mode to Auto.` })
          return null
        }
        if (infiniteMode === "airplane") {
          set({ infiniteLastEvent: "Connect Device Shell (Wireless ADB) first to toggle Airplane mode." })
          return null
        }
      }

      set({ infiniteLastEvent: "Fetching HTTPS proxy lists..." })

      const excludedProxies = Array.from(deadProxies.keys())
      const [candidates, directIp] = await Promise.all([
        fetchProxyCandidates(infiniteProxyListUrl, infiniteCustomProxies, excludedProxies),
        directExitIpCache
          ? Promise.resolve(directExitIpCache)
          : StandaloneRuntime
            ? StandaloneRuntime.getDirectExitIp(3500).catch(() => null)
            : Promise.resolve(null),
      ])
      if (directIp) directExitIpCache = directIp

      if (candidates.length === 0) {
        set({ infiniteLastEvent: "No fresh proxy candidates found. Add your own proxy or try again." })
        return null
      }

      if (!StandaloneRuntime) {
        set({ infiniteLastEvent: "Native proxy verifier is only available on Android." })
        return null
      }

      const excludedIps = Array.from(
        new Set([...(directExitIpCache ? [directExitIpCache] : []), ...Array.from(exhaustedExitIps)]),
      )
      set({ infiniteLastEvent: `Testing ${Math.min(candidates.length, 80)} proxies for live HTTPS...` })

      const probe = await StandaloneRuntime.findWorkingProxy(candidates.slice(0, 80), excludedIps, 3500)
      const now = Date.now()
      for (const bad of probe.failedProxies) {
        deadProxies.set(bad, now + DEAD_PROXY_TTL_MS)
      }

      if (!probe.proxy || !probe.exitIp) {
        set({
          infiniteLastEvent: `Tested ${probe.testedCount} proxies — none passed HTTPS check. Try again or add your own.`,
        })
        return null
      }

      const latencyLabel = probe.latencyMs != null ? `${probe.latencyMs}ms` : "verified"
      set({
        infiniteActiveProxy: probe.proxy,
        infiniteExitIp: probe.exitIp,
        infiniteLatencyMs: probe.latencyMs,
        infiniteRotationsCount: infiniteRotationsCount + 1,
        infiniteLastEvent: `Verified ${probe.proxy} · ${latencyLabel} · IP ${probe.exitIp} (tested ${probe.testedCount})`,
      })
      await get().stopServer()
      await get().startServer(probe.proxy)
      return probe.proxy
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

  saveMcp: async (name, type, target, enabled, headers) => {
    if (!StandaloneRuntime) return
    await StandaloneRuntime.saveMcpConfig(name, type, target, enabled, headers ?? null)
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
