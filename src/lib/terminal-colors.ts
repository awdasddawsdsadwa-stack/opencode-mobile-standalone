import type { Theme } from "./theme"

/** xterm.js colours from the app's theme. The sixteen basic ones keep their meaning and stay readable on the background. */
export function terminalColors(t: Theme) {
  return {
    background: t.background,
    foreground: t.textStrong,
    cursor: t.textBase,
    cursorAccent: t.background,
    selectionBackground: t.borderWeak,
    black: t.textStrong,
    red: t.error,
    green: t.success,
    yellow: t.warning,
    blue: t.interactive,
    magenta: t.interactive,
    cyan: t.success,
    white: t.textWeak,
    brightBlack: t.textWeak,
    brightRed: t.error,
    brightGreen: t.success,
    brightYellow: t.warning,
    brightBlue: t.interactive,
    brightMagenta: t.interactive,
    brightCyan: t.success,
    brightWhite: t.textStrong,
  }
}
