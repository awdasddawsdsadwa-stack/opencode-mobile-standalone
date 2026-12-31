import { requireOptionalNativeModule } from "expo-modules-core"

export interface RuntimeInfo {
  binaryFound: boolean
  binaryPath: string | null
  nativeLibDir: string
  workspaceDir: string
  arch: string
  sdkInt: number
}

export interface LocalServerStatus {
  running: boolean
  port: number
  pid: number | null
  workDir: string
  proxyUrl: string | null
  url: string | null
  startedAt: number | null
  viaDeviceShell?: boolean
  /** Crashed, and about to be started again by the service. */
  restarting?: boolean
  lastError: string | null
}

export interface AdbEndpoint {
  name: string
  host: string
  port: number
  type: "pair" | "connect"
}

export interface AdbDiscoveryState {
  running: boolean
  pairDevices: AdbEndpoint[]
  connectDevices: AdbEndpoint[]
}

export interface AdbStatus {
  connected: boolean
  host: string | null
  port: number | null
  uid: string | null
  /** Tools run in their own process, so they work while the app is paused. */
  background?: boolean
  paired?: boolean
  usbDebugging?: boolean
  lastError: string | null
}

export interface EgressInfo {
  isCellular: boolean
  deviceShellConnected: boolean
  warpReachable: boolean
  warpProxy: string | null
  warpExitIp: string | null
  warpLatencyMs: number | null
}

export interface AirplaneCycleResult {
  ok: boolean
  oldIp: string | null
  newIp: string | null
  changed: boolean
  error: string | null
}

export interface WarpRestartResult {
  ok: boolean
  exitIp: string | null
  error: string | null
}

export interface ProxyProbeResult {
  proxy: string | null
  exitIp: string | null
  latencyMs: number | null
  testedCount: number
  failedProxies: string[]
}

export interface ShellExecResult {
  exitCode: number
  stdout: string
  stderr: string
}

export interface McpConfigItem {
  name: string
  type: "remote" | "local"
  target: string
  enabled: boolean
}

export interface SkillItem {
  name: string
  content: string
}

export interface McpsAndSkillsResult {
  mcps: McpConfigItem[]
  skills: SkillItem[]
}

export interface WorkspaceProject {
  name: string
  path: string
  /** In shared storage, so other apps and the device shell can see it. */
  shared: boolean
  modifiedAt: number
}

export interface WorkspaceList {
  root: string
  sharedRoot: string
  /** Whether the user allowed access to shared storage. */
  fileAccess: boolean
  projects: WorkspaceProject[]
}

export interface DevToolsStatus {
  bundled: boolean
  connected: boolean
  installed: boolean
}

/** ask: a chat asks the user the first time it wants to use the phone. */
export type PhoneMode = "off" | "ask" | "always"

export interface PhoneControlStatus {
  mode: PhoneMode
  /** Pays, deletes and installs without asking. */
  unattended: boolean
  /** Tool approvals on the phone's own engine are given automatically. */
  skipApprovals: boolean
  /** Not off, and able to show the bar with the Stop button. */
  ready: boolean
  /** The phone access helper is running. */
  helper: boolean
  /** Whether the current model can see screenshots. Null until it has been tested. */
  vision: boolean | null
  speak: boolean
  isDefaultAssistant: boolean
  /** Chats use their model's lightest thinking for as long as they use the phone. */
  quickThinking: boolean
  /** The phone's animations are off while the agent works, and back on afterwards. */
  skipAnimations: boolean
  /** What was measured. Null until calibrated. */
  calibration?: { at: number; readMs: number; reactionMs: number; animationMs: number; corrected: boolean } | null
  /** Where the time of the last task went. */
  speed?: { turns: number; aiMs: number; phoneMs: number } | null
}

/** What Android has to allow for voice, alerts and the bar over other apps. */
export interface PermissionStatus {
  notifications: boolean
  microphone: boolean
  overlay: boolean
}

/** What the assistant panel and native notifications need to know while this app isn't running. */
export interface AssistantOptions {
  model?: { providerID: string; modelID: string; variant?: string }
  directory?: string
  speak?: boolean
  alerts?: Record<string, boolean>
  skipApprovals?: boolean
  quickThinking?: boolean
  skipAnimations?: boolean
}

/** Another maker's assistant that runs in a terminal of its own. */
export type ProgramId = "claude-code" | "codex"

export interface CodexPicture {
  path: string
  time: number
  size: number
}

export interface ProgramState {
  /** "none" is not downloaded yet, "unsupported" is a build without its helpers. */
  phase: "unsupported" | "none" | "downloading" | "unpacking" | "ready" | "failed"
  done: number
  total: number
  error: string | null
  /** The version on this phone. */
  version: string | null
  running: boolean
  exitCode: number | null
}

interface StandaloneRuntimeNative {
  /** Changes come as "onProgram" events, which also have the id. */
  getProgram(id: ProgramId): Promise<ProgramState>
  /** Also gets a newer version. */
  installProgram(id: ProgramId): Promise<void>
  cancelProgram(id: ProgramId): Promise<void>
  /** Also its sign-in, chats and settings when everything is true. */
  removeProgram(id: ProgramId, everything: boolean): Promise<void>
  startProgram(id: ProgramId, workDir: string, resume: boolean): Promise<void>
  closeProgram(id: ProgramId): Promise<void>
  /** Text and then Enter. */
  sendProgram(id: ProgramId, text: string): Promise<void>
  /** Exactly these keys. */
  keyProgram(id: ProgramId, keys: string): Promise<void>
  /** What the terminal shows, as text. */
  readTerminal(): Promise<string>
  /** The pictures Codex made, newest first. */
  codexPictures(): Promise<CodexPicture[]>
  /** Copies one of them to the phone's gallery. */
  saveCodexPicture(path: string): Promise<void>
  /** The installed version, as Android knows it. */
  readonly appVersion: string | null
  /** Progress comes as "onUpdate" events. */
  downloadUpdate(url: string, version: string): Promise<void>
  /** Android asks the user first. */
  installUpdate(): Promise<void>
  cancelUpdate(): Promise<void>
  getRuntimeInfo(): Promise<RuntimeInfo>
  startLocalServer(
    port: number,
    workDir: string,
    proxyUrl: string | null,
    useAdbShell: boolean,
    serverPassword: string | null,
  ): Promise<LocalServerStatus>
  stopLocalServer(): Promise<LocalServerStatus>
  getServerStatus(): Promise<LocalServerStatus>
  getServerLogs(limit: number): Promise<string[]>
  execCommand(command: string, workDir: string, useAdb: boolean): Promise<ShellExecResult>
  startAdbDiscovery(): Promise<boolean>
  stopAdbDiscovery(): Promise<boolean>
  startAdbPairingNotification(): Promise<boolean>
  stopAdbPairingNotification(): Promise<boolean>
  openDeveloperSettings(): Promise<boolean>
  getAdbDiscoveryState(): Promise<AdbDiscoveryState>
  pairAdb(host: string, port: number, pairingCode: string): Promise<boolean>
  connectAdb(host: string, port: number): Promise<AdbStatus>
  disconnectAdb(): Promise<boolean>
  /** Switch phone access on again without pairing, if this phone was paired before. */
  turnOnPhoneAccess(): Promise<AdbStatus>
  /** Keeps phone access running when Wi-Fi drops. Needs phone access. */
  enableUsbDebugging(): Promise<AdbStatus>
  isBackgroundAllowed(): Promise<boolean>
  requestBackground(): Promise<boolean>
  openAppSettings(): Promise<boolean>
  getAdbStatus(): Promise<AdbStatus>
  pushFileAdb(localPath: string, remotePath: string): Promise<boolean>
  pullFileAdb(remotePath: string, localPath: string): Promise<boolean>
  getMcpsAndSkills(): Promise<McpsAndSkillsResult>
  saveMcpConfig(name: string, type: "remote" | "local", target: string, enabled: boolean, headers: Record<string, string> | null): Promise<boolean>
  /** One of the user's own computers. JSON of the engine's provider settings, or null to remove it. */
  saveProviderConfig(id: string, json: string | null): Promise<boolean>
  getLocalProviders(): Promise<Array<{ id: string; address: string; models: number }>>
  /** Addresses on the user's own network where one of the ports is open. */
  findOnNetwork(ports: number[]): Promise<string[]>
  deleteMcpConfig(name: string): Promise<boolean>
  saveSkill(name: string, content: string): Promise<boolean>
  deleteSkill(name: string): Promise<boolean>
  setAgentBusy(busy: boolean): Promise<void>
  getPhoneControl(): Promise<PhoneControlStatus>
  /** Going to or from off, the engine has to restart before it knows. */
  setPhoneControl(mode: PhoneMode): Promise<PhoneControlStatus>
  setPhoneUnattended(on: boolean): Promise<PhoneControlStatus>
  /** Takes the screen for some seconds, on a test page of our own. Rejects with a reason to show. */
  calibratePhoneControl(): Promise<PhoneControlStatus>
  /** JSON of AssistantOptions. */
  setAssistantOptions(json: string): Promise<void>
  /** Call before a chat sends something, since it may use the phone. JSON of session, directory, agent and model. */
  preparePhoneControl(json: string): Promise<boolean>
  forgetPhoneVision(): Promise<PhoneControlStatus>
  /** Keep a chat in a small window over other apps. JSON of session, title, directory, agent, model. False when Android's permission page opened instead. */
  floatChat(json: string): Promise<boolean>
  getPermissions(): Promise<PermissionStatus>
  /** Android's page for "Display over other apps". */
  openOverlaySettings(): Promise<boolean>
  /** The phone's own voice pop-up. Null when closed without a word, rejects when the phone has none. */
  dictate(): Promise<string | null>
  /** The store page of Google's voice typing. */
  installVoiceTyping(): Promise<boolean>
  openAssistant(listen: boolean): Promise<void>
  /** False when Android's settings page was opened for the user to choose. */
  makeDefaultAssistant(): Promise<boolean>
  addAssistantTile(): Promise<boolean>
  clearAlert(sessionId: string): Promise<void>
  listWorkspaces(): Promise<WorkspaceList>
  createWorkspace(name: string, shared: boolean): Promise<string>
  hasFileAccess(): Promise<boolean>
  requestFileAccess(): Promise<boolean>
  getDevToolsStatus(): Promise<DevToolsStatus>
  installDevTools(): Promise<DevToolsStatus>
  startTerminalSession(useAdb: boolean, workDir: string): Promise<string>
  sendTerminalInput(sessionId: string, data: string): Promise<boolean>
  stopTerminalSession(sessionId: string): Promise<boolean>
  getDirectExitIp(timeoutMs: number): Promise<string | null>
  findWorkingProxy(candidates: string[], excludedIps: string[], timeoutMs: number): Promise<ProxyProbeResult>
  getEgressInfo(warpProxyUrl: string): Promise<EgressInfo>
  cycleAirplaneMode(oldIp: string | null): Promise<AirplaneCycleResult>
  restartWarpApp(): Promise<WarpRestartResult>
  resetWarpRegistration(): Promise<WarpRestartResult>
  addListener?: (eventName: string, listener: (event: any) => void) => { remove: () => void }
}

const native = requireOptionalNativeModule<StandaloneRuntimeNative>("StandaloneRuntime")

export default native
