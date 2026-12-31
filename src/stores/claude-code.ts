import { create } from "zustand"
import StandaloneRuntime, { type ClaudeCodeState } from "../../modules/standalone-runtime"

interface ClaudeCodeStore extends ClaudeCodeState {
  /** Why the last button press didn't work. */
  problem: string | null
}

/** Claude Code as the native side reports it. Buttons call the native side and wait for the report. */
export const useClaudeCode = create<ClaudeCodeStore>(() => ({
  phase: "unsupported",
  done: 0,
  total: 0,
  error: null,
  version: null,
  running: false,
  exitCode: null,
  problem: null,
}))

export async function refreshClaudeCode() {
  const state = await StandaloneRuntime?.getClaudeCode?.().catch(() => null)
  if (state) useClaudeCode.setState(state)
}

export async function claudeCode(action: (native: NonNullable<typeof StandaloneRuntime>) => Promise<unknown>) {
  if (!StandaloneRuntime) return
  useClaudeCode.setState({ problem: null })
  try {
    await action(StandaloneRuntime)
  } catch (e) {
    useClaudeCode.setState({ problem: e instanceof Error ? e.message : String(e) })
  }
  await refreshClaudeCode()
}

export function startClaudeCodeSync() {
  const sub = StandaloneRuntime?.addListener?.("onClaudeCode", (state: ClaudeCodeState) => useClaudeCode.setState(state))
  void refreshClaudeCode()
  return () => sub?.remove()
}
