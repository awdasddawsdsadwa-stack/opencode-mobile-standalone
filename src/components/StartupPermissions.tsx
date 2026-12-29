import { useCallback, useEffect, useState } from "react"
import { AppState, Linking, View } from "react-native"
import { useTranslation } from "react-i18next"
import { ExpoSpeechRecognitionModule } from "expo-speech-recognition"
import StandaloneRuntime from "../../modules/standalone-runtime"
import type { PermissionStatus } from "../../modules/standalone-runtime/src/StandaloneRuntimeModule"
import { setup as askForNotifications } from "../lib/notifications"
import { useStandalone } from "../stores/standalone"
import { BottomCard, Button, Row, StatusDot, type IconName } from "./ui"

const ITEMS: Array<{ key: keyof PermissionStatus; icon: IconName }> = [
  { key: "notifications", icon: "notifications-outline" },
  { key: "microphone", icon: "mic-outline" },
  { key: "overlay", icon: "layers-outline" },
]

/** Asks once, when the app opens, for everything Android has to allow. */
export function StartupPermissions() {
  const { t } = useTranslation()
  // Saving before the stored settings are read would replace them all with defaults.
  const asked = useStandalone((s) => !s.loaded || s.permissionsAsked)
  const [status, setStatus] = useState<PermissionStatus | null>(null)

  const refresh = useCallback(() => {
    void StandaloneRuntime?.getPermissions().then(setStatus).catch(() => {})
  }, [])

  useEffect(() => {
    if (asked) return
    refresh()
    // "Display over other apps" is a page of Android's own, and a change there shows up here a moment late.
    const timer = setInterval(() => {
      if (AppState.currentState === "active") refresh()
    }, 1500)
    return () => clearInterval(timer)
  }, [asked, refresh])

  const done = useCallback(() => void useStandalone.getState().updatePrefs({ permissionsAsked: true }), [])

  const allow = async (key: keyof PermissionStatus) => {
    if (key === "overlay") return void StandaloneRuntime?.openOverlaySettings()
    if (key === "microphone") await ExpoSpeechRecognitionModule.requestMicrophonePermissionsAsync().catch(() => {})
    else await askForNotifications().catch(() => {})
    const now = await StandaloneRuntime?.getPermissions().catch(() => null)
    if (!now) return
    setStatus(now)
    // Refused before: Android no longer shows its question, only its settings page.
    if (!now[key]) void Linking.openSettings()
  }

  const all = !!status && ITEMS.every(({ key }) => status[key])
  useEffect(() => {
    if (all && !asked) done()
  }, [all, asked, done])

  if (asked || !status || all) return null
  return (
    <BottomCard visible onClose={done} title={t("permissions.title")}>
      {ITEMS.map(({ key, icon }) => (
        <Row
          key={key}
          icon={icon}
          title={t(`permissions.${key}`)}
          subtitle={t(`permissions.${key}Why`)}
          right={status[key] ? <StatusDot state="ok" /> : undefined}
          chevron={!status[key]}
          onPress={status[key] ? undefined : () => void allow(key)}
          testID={`permission-${key}`}
        />
      ))}
      <View style={{ paddingTop: 12, paddingHorizontal: 16 }}>
        <Button title={t("permissions.done")} onPress={done} testID="permissions-done" />
      </View>
    </BottomCard>
  )
}
