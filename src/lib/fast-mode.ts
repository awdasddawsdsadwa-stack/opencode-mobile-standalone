interface Model {
  id: string
  name?: string
}

/**
 * Providers sell a faster version of a model as a model of its own, with
 * "-fast" behind its name. Null when this one has no such twin.
 */
export function fastTwin(modelID: string | undefined, models: readonly Model[] | undefined): { on: boolean; other: string } | null {
  if (!modelID || !models) return null
  const on = modelID.endsWith("-fast")
  const other = on ? modelID.slice(0, -"-fast".length) : `${modelID}-fast`
  return models.some((m) => m.id === other) ? { on, other } : null
}
