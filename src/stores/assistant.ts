import { create } from "zustand"
import StandaloneRuntime from "../../modules/standalone-runtime"
import type { AssistantOptions, PhoneControlStatus } from "../../modules/standalone-runtime/src/StandaloneRuntimeModule"
import { useCatalog } from "./catalog"
import { BUILT_IN_ID, useConnections } from "./connections"
import { useSettings } from "./settings"
import { useStandalone } from "./standalone"

interface AssistantState {
  /** Null until it has been read. */
  status: PhoneControlStatus | null
  refresh: () => Promise<void>
  /** Restarts the engine, which only reads its tools when it starts. Throws with a reason to show. */
  setEnabled: (on: boolean) => Promise<void>
  setSpeak: (speak: boolean) => Promise<void>
  retest: () => Promise<void>
}

/** Phone control, and the assistant panel that opens over other apps. */
export const useAssistant = create<AssistantState>((set, get) => ({
  status: null,

  refresh: async () => {
    if (!StandaloneRuntime) return
    set({ status: await StandaloneRuntime.getPhoneControl() })
  },

  setEnabled: async (on) => {
    if (!StandaloneRuntime) return
    const before = get().status?.enabled
    const status = await StandaloneRuntime.setPhoneControl(on)
    set({ status })
    if (before !== status.enabled) {
      await useStandalone.getState().startServer(useStandalone.getState().infiniteActiveProxy)
      await useCatalog.getState().load(useConnections.getState().activeConnection?.directory)
    }
  },

  setSpeak: async (speak) => {
    await share({ speak })
    await get().refresh()
  },

  retest: async () => {
    if (!StandaloneRuntime) return
    set({ status: await StandaloneRuntime.forgetPhoneVision() })
  },
}))

async function share(options: AssistantOptions) {
  await StandaloneRuntime?.setAssistantOptions(JSON.stringify(options)).catch(() => {})
}

/** Before a message goes to the phone's own engine: an earlier Stop no longer applies. */
export async function preparePhoneControl(model?: { providerID: string; modelID: string }) {
  if (!StandaloneRuntime || !useAssistant.getState().status?.enabled) return
  if (useConnections.getState().activeConnection?.id !== BUILT_IN_ID) return
  await StandaloneRuntime.preparePhoneControl(model ? `${model.providerID}/${model.modelID}` : "").catch(() => {})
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
  const { model, variant } = useCatalog.getState()
  const options: AssistantOptions = {
    // Another server's models mean nothing to the phone's engine.
    ...(onPhone && model ? { model: { ...model, ...(variant ? { variant } : {}) } } : {}),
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
