import { useEffect, useState } from "react"
import { Keyboard, Platform, useWindowDimensions } from "react-native"
import { useSafeAreaInsets } from "react-native-safe-area-context"
import { composerBottomPadding } from "../../lib/keyboard-offset"
import { composerMaxHeight } from "../../lib/session-layout"

/** Spacing for screens with a composer at the bottom. The keyboard itself is handled natively; see keyboard-offset.ts. */
export function useKeyboardInset() {
  const insets = useSafeAreaInsets()
  const { height: windowHeight, fontScale } = useWindowDimensions()
  const [visible, setVisible] = useState(() => Keyboard.isVisible())
  const [keyboardY, setKeyboardY] = useState<number | null>(null)

  useEffect(() => {
    if (Platform.OS !== "android") return
    const show = Keyboard.addListener("keyboardDidShow", (event) => {
      setVisible(true)
      setKeyboardY(event.endCoordinates.screenY)
    })
    const hide = Keyboard.addListener("keyboardDidHide", () => {
      setVisible(false)
      setKeyboardY(null)
    })
    // It may have opened between the first render and now.
    setVisible(Keyboard.isVisible())
    return () => {
      show.remove()
      hide.remove()
    }
  }, [])

  return {
    maxInputHeight: composerMaxHeight(Platform.OS, windowHeight, keyboardY, insets.top, fontScale),
    bottomPadding: composerBottomPadding(visible, insets.bottom),
  }
}
