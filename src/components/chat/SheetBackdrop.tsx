import { BottomSheetBackdrop, type BottomSheetBackdropProps } from "@gorhom/bottom-sheet"

/** The shade behind a bottom sheet. Pass the component itself: an inline function would build a new shade on every render. */
export function SheetBackdrop(props: BottomSheetBackdropProps) {
  return <BottomSheetBackdrop {...props} disappearsOnIndex={-1} appearsOnIndex={0} opacity={0.5} />
}
