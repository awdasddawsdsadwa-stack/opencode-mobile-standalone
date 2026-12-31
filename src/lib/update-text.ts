/** Which texts tell how far an update is. Keys, so banner and Settings say the same. */
export interface UpdateTexts {
  title: string
  body: string
  /** The button, when there is something to do. */
  action: string | null
  values: Record<string, string | number>
}

const mb = (bytes: number) => Math.round(bytes / 1_000_000)

export function updateText(
  update: { available: { version: string } | null; phase: string; done: number; total: number; error: string | null },
  current: string,
): UpdateTexts {
  const version = update.available?.version ?? ""
  switch (update.phase) {
    case "downloading": {
      if (!update.total) return { title: "update.downloading", body: "update.connecting", action: null, values: { version, percent: 0 } }
      const percent = Math.floor((update.done / update.total) * 100)
      return { title: "update.downloading", body: "update.downloadingBody", action: null, values: { version, percent, done: mb(update.done), total: mb(update.total) } }
    }
    case "ready":
    case "installing":
      return { title: "update.ready", body: "update.readyBody", action: "update.install", values: { version } }
    case "failed":
      return { title: "update.failed", body: "update.failedBody", action: "common.retry", values: { version, reason: update.error ?? "" } }
    default:
      return { title: "update.available", body: "update.body", action: "update.action", values: { version, current } }
  }
}
