/** The engine reports the user pressing Stop as an error. It isn't one, so it shouldn't look like one. */
export function wasStopped(message: string): boolean {
  return /^(step interrupted|(message|request|operation)?\s*aborted|the (operation|request) was aborted)\b/i.test(message.trim())
}
