interface ModelRef {
  providerID: string
  modelID: string
}

/** The model a chat last used, newest message first. */
export function lastUsedModel(
  messages: readonly { role: string; providerID?: string; modelID?: string; model?: ModelRef }[],
): ModelRef | null {
  for (let i = messages.length - 1; i >= 0; i--) {
    const m = messages[i]
    if (m.role === "assistant" && m.providerID && m.modelID) return { providerID: m.providerID, modelID: m.modelID }
    if (m.role === "user" && m.model) return m.model
  }
  return null
}

/**
 * The lightest thinking a model offers. The assistant panel takes many small
 * steps, and thinking hard about each one is most of the wait.
 */
export function quickVariant(variants: Record<string, unknown> | undefined): string | undefined {
  return ["none", "minimal", "low"].find((name) => variants && name in variants)
}
