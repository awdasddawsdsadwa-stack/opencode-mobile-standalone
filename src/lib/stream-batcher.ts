/**
 * Folds bursts of streamed updates into one store write.
 *
 * Models emit 50-200 tokens a second. Writing the store for each one
 * re-renders the message and re-parses its markdown every time, which is what
 * made long answers stutter. Updates queue here and land together at about
 * 20 fps, in order.
 */
export class StreamBatcher<S> {
  private queue: Array<(state: S) => S> = []
  private timer: ReturnType<typeof setTimeout> | null = null
  private apply: (fold: (state: S) => S) => void
  private intervalMs: number

  constructor(apply: (fold: (state: S) => S) => void, intervalMs = 48) {
    this.apply = apply
    this.intervalMs = intervalMs
  }

  push(op: (state: S) => S): void {
    this.queue.push(op)
    if (this.timer === null) this.timer = setTimeout(() => this.flush(), this.intervalMs)
  }

  /** Apply everything now. Call before anything that depends on current state. */
  flush(): void {
    if (this.timer !== null) clearTimeout(this.timer)
    this.timer = null
    if (this.queue.length === 0) return
    const ops = this.queue
    this.queue = []
    this.apply((state) => ops.reduce((next, op) => op(next), state))
  }

  /** Drop what is queued, e.g. when another session is opened. */
  clear(): void {
    if (this.timer !== null) clearTimeout(this.timer)
    this.timer = null
    this.queue = []
  }
}
