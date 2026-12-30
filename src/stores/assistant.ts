import { create } from "zustand"
import StandaloneRuntime from "../../modules/standalone-runtime"
import type { AssistantOptions, PhoneControlStatus, PhoneMode } from "../../modules/standalone-runtime/src/StandaloneRuntimeModule"
import { quickVariant } from "../lib/session-model"
import { useCatalog } from "./catalog"
import { BUILT_IN_ID, useConnections } from "./connections"
import { useSettings } from "./settings"
import { useStandalone } from "./standalone"

interface AssistantState {
  /** Null until it has been read. */
  status: PhoneControlStatus | null
  refresh: () => Promise<void>
  /** Restarts the engine when phone control goes on or off, because it only reads its tools when it starts. Throws with a reason to show. */
  setMode: (mode: PhoneMode) => Promise<void>
  setUnattended: (on: boolean) => Promise<void>
  setSkipApprovals: (on: boolean) => Promise<void>
  setSpeak: (speak: boolean) => Promise<void>
  setQuickThinking: (on: boolean) => Promise<void>
  setSkipAnimations: (on: boolean) => Promise<void>
  /** Throws with a reason to show. */
  calibrate: () => Promise<PhoneControlStatus | null>
  retest: () => Promise<void>
}

/** Phone control, and the assistant panel that opens over other apps. */
export const useAssistant = create<AssistantState>((set, get) => ({
  status: null,

  refresh: async () => {
    if (!StandaloneRuntime) return
    set({ status: await StandaloneRuntime.getPhoneControl() })
  },

  setMode: async (mode) => {
    if (!StandaloneRuntime) return
    const before = get().status?.mode
    const status = await StandaloneRuntime.setPhoneControl(mode)
    set({ status })
    if ((before === "off") !== (status.mode === "off")) {
      await useStandalone.getState().startServer(useStandalone.getState().infiniteActiveProxy)
      await useCatalog.getState().load(useConnections.getState().activeConnection?.directory)
    }
  },

  setUnattended: async (on) => {
    if (!StandaloneRuntime) return
    set({ status: await StandaloneRuntime.setPhoneUnattended(on) })
  },

  setSkipApprovals: async (on) => {
    await share({ skipApprovals: on })
    await get().refresh()
  },

  setSpeak: async (speak) => {
    await share({ speak })
    await get().refresh()
  },

  setQuickThinking: async (on) => {
    await share({ quickThinking: on })
    await get().refresh()
  },

  setSkipAnimations: async (on) => {
    await share({ skipAnimations: on })
    await get().refresh()
  },

  calibrate: async () => {
    if (!StandaloneRuntime) return null
    const status = await StandaloneRuntime.calibratePhoneControl()
    set({ status })
    return status
  },

  retest: async () => {
    if (!StandaloneRuntime) return
    set({ status: await StandaloneRuntime.forgetPhoneVision() })
  },
}))

async function share(options: AssistantOptions) {
  await StandaloneRuntime?.setAssistantOptions(JSON.stringify(options)).catch(() => {})
}

interface PhoneChat {
  session: string
  directory?: string
  agent?: string
  model?: { providerID: string; modelID: string; variant?: string }
}

/**
 * Before a message goes to the phone's own engine: an earlier Stop no longer
 * applies, and if this chat uses the phone, native code carries it on in the
 * bar over other apps.
 */
export async function preparePhoneControl(chat: PhoneChat) {
  if (!StandaloneRuntime || useAssistant.getState().status?.mode === "off") return
  if (useConnections.getState().activeConnection?.id !== BUILT_IN_ID) return
  const { model } = chat
  const quick = model && quickVariant(useCatalog.getState().providers.find((p) => p.id === model.providerID)?.models.find((m) => m.id === model.modelID)?.variants)
  await StandaloneRuntime.preparePhoneControl(JSON.stringify({ ...chat, quick })).catch(() => {})
}

/** Put a chat of this phone's engine in a small window over other apps, and make room for them. */
export async function floatChat(chat: PhoneChat & { title?: string }) {
  if (!StandaloneRuntime) return
  const { model } = chat
  const quick = model && quickVariant(useCatalog.getState().providers.find((p) => p.id === model.providerID)?.models.find((m) => m.id === model.modelID)?.variants)
  await StandaloneRuntime.floatChat(JSON.stringify({ ...chat, quick }))
}

/** True when the user switched approvals off for the phone's own engine and that is where this chat runs. */
export function skipsApprovals(): boolean {
  return useAssistant.getState().status?.skipApprovals === true && useConnections.getState().activeConnection?.id === BUILT_IN_ID
}

let shared = ""

/**
 * Keep native code up to date. The panel and the notifications work while this
 * app is closed, so they can't ask it which model or folder to use.
 */
function sync() {
  const onPhone = useConnections.getState().activeConnection?.id === BUILT_IN_ID
  const { projectDir, workDir, loaded } = useStandalone.getState()
  const { notifications, loaded: settingsLoaded } = useSettings.getState()
  const { model, providers } = useCatalog.getState()
  const quick = quickVariant(providers.find((p) => p.id === model?.providerID)?.models.find((m) => m.id === model?.modelID)?.variants)
  const options: AssistantOptions = {
    // Another server's models mean nothing to the phone's engine.
    ...(onPhone && model ? { model: { ...model, ...(quick ? { variant: quick } : {}) } } : {}),
    ...(loaded ? { directory: projectDir || workDir } : {}),
    ...(settingsLoaded ? { alerts: notifications } : {}),
  }
  const next = JSON.stringify(options)
  if (next === shared || next === "{}") return
  shared = next
  void share(options)
}

export function startAssistantSync() {
  if (!StandaloneRuntime) return
  for (const store of [useConnections, useStandalone, useSettings, useCatalog]) (store as { subscribe: (l: () => void) => () => void }).subscribe(sync)
  sync()
  void useAssistant.getState().refresh().catch(() => {})
}
