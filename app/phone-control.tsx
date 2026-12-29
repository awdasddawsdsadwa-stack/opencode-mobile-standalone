import { useCallback, useState } from "react"
import { Alert, ScrollView, StyleSheet } from "react-native"
import { router, useFocusEffect } from "expo-router"
import { useSafeAreaInsets } from "react-native-safe-area-context"
import StandaloneRuntime from "../modules/standalone-runtime"
import { Button, Notice, Row, Section, StatusDot, ToggleRow } from "../src/components/ui"
import { setup as askForNotifications } from "../src/lib/notifications"
import { useAssistant } from "../src/stores/assistant"
import { useCatalog } from "../src/stores/catalog"
import { useStandalone } from "../src/stores/standalone"
import { useTheme } from "../src/stores/theme"

const reason = (err: unknown) => (err instanceof Error ? err.message : String(err))

/** Let the assistant use the phone by looking and touching, and set up the ways to call it. */
export default function PhoneControlScreen() {
  const theme = useTheme()
  const insets = useSafeAreaInsets()
  const status = useAssistant((s) => s.status)
  const connected = useStandalone((s) => s.adbStatus.connected)
  const modelName = useCatalog((s) => s.providers.find((p) => p.id === s.model?.providerID)?.models.find((m) => m.id === s.model?.modelID)?.name)
  const [busy, setBusy] = useState(false)

  useFocusEffect(
    useCallback(() => {
      const look = () => Promise.all([useStandalone.getState().refreshStatus(), useAssistant.getState().refresh()]).catch(() => {})
      void look()
      // Phone access can take a moment to come up, and Android's own pages change things behind this one.
      const timer = setInterval(() => void look(), 3000)
      return () => clearInterval(timer)
    }, []),
  )

  const enabled = status?.enabled ?? false

  const toggle = async (on: boolean) => {
    setBusy(true)
    try {
      if (on) await askForNotifications()
      await useAssistant.getState().setEnabled(on)
    } catch (err) {
      Alert.alert(on ? "Couldn't turn on phone control" : "Couldn't turn off phone control", reason(err))
      await useAssistant.getState().refresh().catch(() => {})
    } finally {
      setBusy(false)
    }
  }

  const makeDefault = async () => {
    try {
      if (!(await StandaloneRuntime?.makeDefaultAssistant())) return
      await useAssistant.getState().refresh()
      Alert.alert("Done", "Hold the Home button, or swipe up from a bottom corner, to open the assistant.")
    } catch (err) {
      Alert.alert("Couldn't change the default assistant", reason(err))
    }
  }

  const addTile = async () => {
    if (await StandaloneRuntime?.addAssistantTile().catch(() => false)) return
    Alert.alert("Add it by hand", "Pull down quick settings, tap the pencil, and drag “Assistant” in.")
  }

  return (
    <ScrollView style={{ backgroundColor: theme.background }} contentContainerStyle={[styles.content, { paddingBottom: insets.bottom + 32 }]}>
      <Section footer="The assistant sees your screen and can tap, type, swipe and pinch in other apps. What is on screen is sent to the AI model you chose. While it works, a bar with a Stop button stays on top. A few protected screens hide that bar, so Stop is in your notifications too.">
        <ToggleRow
          icon="hand-left-outline"
          title="Phone control"
          subtitle={busy ? "Restarting the engine…" : enabled ? "On" : "Off"}
          value={enabled}
          onChange={(on) => void toggle(on)}
          disabled={busy || (!connected && !enabled)}
        />
      </Section>

      {!connected ? (
        <>
          <Notice kind="info">Phone control needs phone access, which is off right now.</Notice>
          <Button kind="primary" icon="phone-portrait-outline" title="Set up phone access" onPress={() => router.push("/phone-access")} testID="phone-control-access" />
        </>
      ) : enabled && status && !status.ready && !busy ? (
        <>
          <Notice kind="error">{status.helper ? "Android no longer lets this app show the Stop button, so phone control is paused." : "Phone access is still starting."}</Notice>
          {status.helper ? <Button title="Fix it" onPress={() => void toggle(true)} /> : null}
        </>
      ) : null}

      {enabled ? (
        <>
          <Button kind="primary" icon="mic-outline" title="Try the assistant" onPress={() => void StandaloneRuntime?.openAssistant(true)} testID="phone-control-try" />

          <Section title="Open it from anywhere">
            <Row
              icon="home-outline"
              title="Use as the phone's assistant"
              subtitle={status?.isDefaultAssistant ? "On. Hold Home, or swipe up from a corner" : "Opens when you hold Home, instead of Google Assistant"}
              right={<StatusDot state={status?.isDefaultAssistant ? "ok" : "off"} />}
              chevron={!status?.isDefaultAssistant}
              onPress={status?.isDefaultAssistant ? undefined : () => void makeDefault()}
              testID="phone-control-default"
            />
            <Row icon="apps-outline" title="Add a quick settings button" subtitle="Pull down the shade and tap it" chevron onPress={() => void addTile()} testID="phone-control-tile" />
          </Section>

          <Section title="How it works">
            <ToggleRow icon="volume-high-outline" title="Read replies out loud" subtitle="When you asked by voice" value={status?.speak ?? true} onChange={(on) => void useAssistant.getState().setSpeak(on)} />
            <Row
              icon={status?.vision === false ? "text-outline" : "eye-outline"}
              title={modelName ? `How ${modelName} sees the screen` : "How the AI sees the screen"}
              subtitle={status?.vision === true ? "Screenshots and text. Tap to test again" : status?.vision === false ? "Text only, it couldn't read the test picture. Tap to test again" : "Tested the first time it uses the phone"}
              onPress={status?.vision == null ? undefined : () => void useAssistant.getState().retest()}
              testID="phone-control-vision"
            />
          </Section>

          <Section title="What it won't do by itself" footer="These rules are built into the tools, so they hold whatever the AI model decides.">
            <Row icon="card-outline" title="Pay, delete or install" subtitle="It asks you first, on screen" />
            <Row icon="lock-closed-outline" title="Fill in passwords" subtitle="You type those yourself" />
            <Row icon="shield-checkmark-outline" title="Answer permission requests" subtitle="Only you can allow things on your phone" />
          </Section>
        </>
      ) : null}
    </ScrollView>
  )
}

const styles = StyleSheet.create({
  content: { padding: 16, gap: 16 },
})
