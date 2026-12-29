interface Speed {
  turns: number
  aiMs: number
  phoneMs: number
}

const seconds = (ms: number) => (ms < 9_950 ? (ms / 1000).toFixed(1) : String(Math.round(ms / 1000)))

/** Where the last task's time went, so it is clear whether the AI or the phone is slow. */
export function lastTask(speed: Speed | null | undefined): string | undefined {
  if (!speed || speed.turns === 0) return undefined
  return `Last task: the AI thought for ${seconds(speed.aiMs)} s between ${speed.turns} ${speed.turns === 1 ? "action" : "actions"}, and the phone needed ${seconds(speed.phoneMs)} s.`
}

/** What calibration found, in words. */
export function calibrationResult(status: {
  skipAnimations: boolean
  calibration?: { readMs: number; reactionMs: number; animationMs: number; corrected: boolean } | null
}): string {
  const c = status.calibration
  if (!c) return ""
  return [
    `Your phone reacts to a tap in ${seconds(c.reactionMs)} s, and reading the screen takes ${seconds(c.readMs)} s.`,
    c.corrected ? "Taps were landing in the wrong place. That is corrected now." : "Taps land exactly where they should.",
    status.skipAnimations ? `Animations are now skipped while the AI works, which saves about ${seconds(c.animationMs)} s per screen. They come back when it's done.` : "",
  ]
    .filter(Boolean)
    .join("\n\n")
}
