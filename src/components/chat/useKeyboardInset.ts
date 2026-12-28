import { useEffect, useState } from "react"
import { Keyboard, Platform, useWindowDimensions } from "react-native"
import { useSafeAreaInsets } from "react-native-safe-area-context"
import { jsKeyboardPaddingApplies, keyboardPadding } from "../../lib/keyboard-offset"
import { composerMaxHeight } from "../../lib/session-layout"

/** Keyboard-aware spacing for screens with a composer at the bottom. */
export function useKeyboardInset() {
  const insets = useSafeAreaInsets()
  const { height: windowHeight, fontScale } = useWindowDimensions()
  const [keyboardHeight, setKeyboardHeight] = useState(() => Keyboard.metrics()?.height ?? 0)
  const [keyboardY, setKeyboardY] = useState<number | null>(null)

  useEffect(() => {
    if (Platform.OS !== "android") return
    const show = Keyboard.addListener("keyboardDidShow", (event) => {
      setKeyboardHeight(event.endCoordinates.height)
      setKeyboardY(event.endCoordinates.screenY)
    })
    const hide = Keyboard.addListener("keyboardDidHide", () => {
      setKeyboardHeight(0)
      setKeyboardY(null)
    })
    // Close the render-to-effect race: listeners are attached first, then the
    // current native metrics become the source of truth.
    setKeyboardHeight(Keyboard.metrics()?.height ?? 0)
    return () => {
      show.remove()
      hide.remove()
    }
  }, [])

  return {
    maxInputHeight: composerMaxHeight(Platform.OS, windowHeight, keyboardY, insets.top, fontScale),
    // Exactly one layer applies the IME height: JS padding below API 35, the
    // native IME-insets listener in MainActivity on API 35+.
    keyboardPadding: jsKeyboardPaddingApplies(Platform.OS, Platform.Version) ? keyboardPadding(Platform.OS, keyboardHeight) : 0,
    // The keyboard covers the navigation bar, so its inset would only leave a gap.
    bottomPadding: keyboardHeight > 0 ? 8 : Math.max(12, insets.bottom),
  }
}
