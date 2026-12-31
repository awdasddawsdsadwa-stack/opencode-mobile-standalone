import { create } from "zustand"
import StandaloneRuntime, { type ProgramId, type ProgramState } from "../../modules/standalone-runtime"

interface Program extends ProgramState {
  /** Why the last button press didn't work. */
  problem: string | null
}

type Native = NonNullable<typeof StandaloneRuntime>

export const PROGRAMS: { id: ProgramId; title: string }[] = [
  { id: "claude-code", title: "Claude Code" },
  { id: "codex", title: "Codex" },
]

const unknown: Program = { phase: "unsupported", done: 0, total: 0, error: null, version: null, running: false, exitCode: null, problem: null }

/** The programs as the native side reports them. Buttons call the native side and wait for the report. */
export const usePrograms = create<Record<ProgramId, Program>>(() => ({ "claude-code": unknown, codex: unknown }))

export function updateProgram(id: ProgramId, change: Partial<Program>) {
  usePrograms.setState((all) => ({ [id]: { ...all[id], ...change } }))
}

async function refresh(id: ProgramId) {
  const state = await StandaloneRuntime?.getProgram?.(id).catch(() => null)
  if (state) updateProgram(id, state)
}

export async function program(id: ProgramId, action: (native: Native) => Promise<unknown>) {
  if (!StandaloneRuntime) return
  updateProgram(id, { problem: null })
  try {
    await action(StandaloneRuntime)
  } catch (e) {
    updateProgram(id, { problem: e instanceof Error ? e.message : String(e) })
  }
  await refresh(id)
}

export function startProgramSync() {
  const sub = StandaloneRuntime?.addListener?.("onProgram", ({ id, ...state }: ProgramState & { id: ProgramId }) => updateProgram(id, state))
  for (const { id } of PROGRAMS) void refresh(id)
  return () => sub?.remove()
}
