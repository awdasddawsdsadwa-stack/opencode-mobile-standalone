// Who makes room for the keyboard:
// - iOS: KeyboardAvoidingView, with this established offset.
// - Android: MainActivity, from the real IME insets (plugins/withKeyboardInsets.js).
//   JS must not add to it. React Native's own keyboard height leaves out the
//   navigation bar and is measured once, when the keyboard first appears, so
//   padding by it left the composer half covered.
export const IOS_KEYBOARD_VERTICAL_OFFSET = 90

export function keyboardVerticalOffset(platform: string): number {
  return platform === "ios" ? IOS_KEYBOARD_VERTICAL_OFFSET : 0
}

/** Space under the composer: clear of the navigation bar, or just off the keyboard that covers it. */
export function composerBottomPadding(keyboardVisible: boolean, insetBottom: number): number {
  return keyboardVisible ? 8 : insetBottom + 10
}
