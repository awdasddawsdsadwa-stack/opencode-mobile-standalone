/**
 * What an answer to "which models are there?" means. Right after it starts, the
 * engine can answer with an empty list, or not at all. Taking that at its word
 * told people to add a provider they already had.
 */

/** This long an engine has to keep saying "none" before the app believes it. */
export const EMPTY_FOR_MS = 20_000

export function settle<T>(input: { fresh: T[] | null; kept: T[]; emptyForMs: number }): { providers: T[]; settled: boolean } {
  const { fresh, kept, emptyForMs } = input
  if (fresh?.length) return { providers: fresh, settled: true }
  if (fresh && emptyForMs >= EMPTY_FOR_MS) return { providers: [], settled: true }
  return { providers: kept, settled: false }
}

/** Ask again soon at first, then less often. */
export const retryDelay = (tries: number) => Math.min(15_000, 1_500 * 1.5 ** tries)
