import { useCallback, useState, type RefObject } from "react"
import { Keyboard } from "react-native"

/**
 * Closing a bottom sheet that has a search box. "Closed" is the bottom of the
 * room there is right now, so a sheet that closes while the keyboard is
 * leaving can stop where the keyboard ended and believe it is done. With the
 * keyboard up, a new sheet takes its place instead, closed from the start.
 *
 * Give `sheetKey` to the sheet as its key.
 */
export function useSheetClose(sheetRef: RefObject<{ close(): void } | null>) {
  const [sheetKey, setSheetKey] = useState(0)
  const close = useCallback(() => {
    if (!Keyboard.isVisible()) return sheetRef.current?.close()
    Keyboard.dismiss()
    setSheetKey((n) => n + 1)
  }, [sheetRef])
  return { sheetKey, close }
}
