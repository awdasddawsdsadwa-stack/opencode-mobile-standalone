import { Keyboard } from "react-native"
import { useTranslation } from "react-i18next"
import { useTheme } from "../../stores/theme"
import { useUi } from "../../stores/ui"
import { IconButton } from "../ui"

/** Opens the sidebar. Static on purpose: it sits in native headers that must not change mid-transition. */
export function MenuButton() {
  const { t } = useTranslation()
  const theme = useTheme()
  return (
    <IconButton
      icon="menu-outline"
      size={26}
      color={theme.textStrong}
      label={t("app.menu")}
      testID="open-sidebar"
      onPress={() => {
        Keyboard.dismiss()
        useUi.getState().setSidebarOpen(true)
      }}
    />
  )
}
