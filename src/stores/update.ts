import { AppState, Linking } from "react-native"
import { create } from "zustand"
import StandaloneRuntime from "../../modules/standalone-runtime"
import { checkForUpdate, dismissUpdate, type AvailableUpdate } from "../lib/update-check"

/** What the phone reports while it gets a new version of this app. */
export interface UpdateProgress {
  phase: "idle" | "downloading" | "ready" | "installing" | "failed"
  done: number
  total: number
  error: string | null
}

interface UpdateState extends UpdateProgress {
  available: AvailableUpdate | null
  /** The banner was closed for this version; Settings still offers it. */
  hidden: boolean
  check: (force?: boolean) => Promise<AvailableUpdate | null>
  /** Download, then let Android ask to install. Or ask again when it is already here. */
  start: () => void
  dismiss: () => void
}

const IDLE: UpdateProgress = { phase: "idle", done: 0, total: 0, error: null }

// Android only shows its question while the app is on screen.
let installWhenOpen = false

export const useUpdate = create<UpdateState>((set, get) => ({
  ...IDLE,
  available: null,
  hidden: true,

  check: async (force = false) => {
    const [all, banner] = [await checkForUpdate({ force, ignoreDismissed: true }), await checkForUpdate()]
    set({ available: all, hidden: banner === null })
    return all
  },

  start: () => {
    const { available, phase } = get()
    if (!available || phase === "downloading") return
    if (phase === "ready" || phase === "installing") return void StandaloneRuntime?.installUpdate().catch(() => {})
    set({ hidden: false, phase: "downloading", done: 0, total: 0, error: null })
    void (async () => {
      // The saved answer can be hours old, and its file replaced by a newer one.
      const newest = (await get().check(true)) ?? available
      if (get().phase !== "downloading") return
      if (!StandaloneRuntime || !newest.url.endsWith(".apk")) {
        set(IDLE)
        return void Linking.openURL(newest.url)
      }
      set({ available: newest, hidden: false })
      installWhenOpen = true
      await StandaloneRuntime.downloadUpdate(newest.url, newest.version).catch((err: unknown) => set({ phase: "failed", error: String(err) }))
    })()
  },

  dismiss: () => {
    const { available, phase } = get()
    installWhenOpen = false
    if (phase !== "idle") {
      set(IDLE)
      void StandaloneRuntime?.cancelUpdate().catch(() => {})
    }
    if (available) void dismissUpdate(available.version)
    set({ hidden: true })
  },
}))

function installIfOpen() {
  if (!installWhenOpen || useUpdate.getState().phase !== "ready" || AppState.currentState !== "active") return
  installWhenOpen = false
  void StandaloneRuntime?.installUpdate().catch(() => {})
}

StandaloneRuntime?.addListener?.("onUpdate", (next: UpdateProgress) => {
  useUpdate.setState(next)
  installIfOpen()
})
AppState.addEventListener("change", installIfOpen)
