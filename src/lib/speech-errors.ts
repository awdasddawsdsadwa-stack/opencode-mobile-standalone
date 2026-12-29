/**
 * Which speech-recognition "error" events are actually errors.
 *
 * The Android module fires an error event for outcomes that are not
 * failures: "no-speech" (the user simply said nothing) and "aborted"
 * (the documented outcome of calling abort()). Events are module-global,
 * so a screen unmounting and calling abort() in cleanup broadcasts
 * "aborted" to every OTHER mounted session screen's listener. That's how
 * backing out of a subagent view produced a "Voice input failed" alert
 * on the parent screen with the mic never touched.
 */
export function isBenignSpeechError(code: string | undefined): boolean {
  return code === "no-speech" || code === "aborted"
}

/** Worth trying another voice service: this one is missing, broken or can't do the language. */
export function isServiceProblem(code: string | undefined): boolean {
  return code !== "not-allowed" && code !== "speech-timeout" && !isBenignSpeechError(code)
}

export interface VoiceAttempt {
  /** Undefined means the phone's default service. */
  service?: string
  /** Longer dictation, which not every service supports. */
  continuous: boolean
}

const PREFERRED = ["com.google.android.googlequicksearchbox", "com.google.android.tts"]

/** Every way to listen on this phone, best first: its default, then the others in their simplest form. */
export function voiceAttempts(services: readonly string[]): VoiceAttempt[] {
  const rank = (s: string) => (PREFERRED.includes(s) ? PREFERRED.indexOf(s) : PREFERRED.length)
  return [{ continuous: true }, ...[...new Set(services)].sort((a, b) => rank(a) - rank(b)).map((service) => ({ service, continuous: false }))]
}
