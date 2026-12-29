// Pure settings helpers extracted from stores/settings.ts so the clamp + the
// forward-compatible merge (the upgrade path: stored data from an older app
// version that predates a newer notification category) are unit-testable without
// pulling in zustand / expo-secure-store.

export function clampPageSize(size: number): number {
  return Math.max(10, Math.min(200, size))
}

/**
 * Merge stored settings over defaults. Stored values win, but any top-level field
 * or notification category missing from storage falls back to its default — so a
 * user upgrading to a build with a new setting gets that setting's default rather
 * than `undefined`. Defaults are passed in to keep this module dependency-free.
 */
export function mergeStoredSettings<T extends { notifications: Record<string, boolean> }>(
  defaults: T,
  parsed: Partial<T>,
): T {
  return {
    ...defaults,
    ...parsed,
    notifications: { ...defaults.notifications, ...parsed.notifications },
  }
}

/**
 * "Finished" notifications used to be off unless switched on, and the whole
 * settings object is stored whenever anything changes, so a stored `false` says
 * nothing about what the user wants. Turn them on once; `alertsVersion` keeps
 * a later choice.
 */
export function enableFinishedAlerts<T extends { notifications: Record<string, boolean>; alertsVersion?: number }>(settings: T, storedVersion: number | undefined): T {
  if ((storedVersion ?? 0) >= ALERTS_VERSION) return settings
  return { ...settings, alertsVersion: ALERTS_VERSION, notifications: { ...settings.notifications, completed: true } }
}

export const ALERTS_VERSION = 2
