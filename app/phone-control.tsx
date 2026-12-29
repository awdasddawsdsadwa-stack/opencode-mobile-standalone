import { useCallback, useState } from "react"
import { Alert, ScrollView, StyleSheet } from "react-native"
import { router, useFocusEffect } from "expo-router"
import { useSafeAreaInsets } from "react-native-safe-area-context"
import StandaloneRuntime from "../modules/standalone-runtime"
import type { PhoneMode } from "../modules/standalone-runtime/src/StandaloneRuntimeModule"
import { Button, Notice, Row, Section, StatusDot, ToggleRow, type IconName } from "../src/components/ui"
import { setup as askForNotifications } from "../src/lib/notifications"
import { calibrationResult, lastTask } from "../src/lib/phone-speed"
import { useAssistant } from "../src/stores/assistant"
import { useCatalog } from "../src/stores/catalog"
import { useStandalone } from "../src/stores/standalone"
import { useTheme } from "../src/stores/theme"

const MODES: Array<{ value: PhoneMode; title: string; subtitle: string; icon: IconName }> = [
  { value: "ask", title: "Ask me", subtitle: "Once for each task", icon: "help-circle-outline" },
  { value: "always", title: "Always allow", subtitle: "Starts right away", icon: "checkmark-circle-outline" },
  { value: "off", title: "Off", subtitle: "No chat can use the phone", icon: "close-circle-outline" },
]

/** The sentence meant for people, without the technical wrapping native errors arrive in. */
const reason = (err: unknown) => (err instanceof Error ? err.message : String(err)).replace(/^[\s\S]*Caused by: [\w.$]*(?:Exception|Error): /, "")

/** Let the assistant use the phone by looking and touching, and set up the ways to call it. */
export default function PhoneControlScreen() {
  const theme = useTheme()
  const insets = useSafeAreaInsets()
  const status = useAssistant((s) => s.status)
  const connected = useStandalone((s) => s.adbStatus.connected)
  const modelName = useCatalog((s) => s.providers.find((p) => p.id === s.model?.providerID)?.models.find((m) => m.id === s.model?.modelID)?.name)
  const [busy, setBusy] = useState(false)
  const [measuring, setMeasuring] = useState(false)

  useFocusEffect(
    useCallback(() => {
      const look = () => Promise.all([useStandalone.getState().refreshStatus(), useAssistant.getState().refresh()]).catch(() => {})
      void look()
      // Phone access can take a moment to come up, and Android's own pages change things behind this one.
      const timer = setInterval(() => void look(), 3000)
      return () => clearInterval(timer)
    }, []),
  )

  const mode = status?.mode ?? "ask"
  const enabled = mode !== "off"

  const choose = async (next: PhoneMode) => {
    if (next === mode && status?.ready) return
    setBusy(true)
    try {
      if (next !== "off") await askForNotifications()
      await useAssistant.getState().setMode(next)
    } catch (err) {
      Alert.alert("Couldn't change phone control", reason(err))
      await useAssistant.getState().refresh().catch(() => {})
    } finally {
      setBusy(false)
    }
  }

  const setUnattended = (on: boolean) => {
    const change = (value: boolean) => void useAssistant.getState().setUnattended(value).catch((err) => Alert.alert("Couldn't change that", reason(err)))
    if (!on) return change(false)
    Alert.alert(
      "Pay, delete and install without asking?",
      "If the AI misreads a screen, or a message or web page tricks it, it could spend your money or delete things before you can press Stop.",
      [
        { text: "Cancel", style: "cancel" },
        { text: "Don't ask", style: "destructive", onPress: () => change(true) },
      ],
    )
  }

  const calibrate = async () => {
    setMeasuring(true)
    try {
      const done = await useAssistant.getState().calibrate()
      if (done) Alert.alert("Calibrated", calibrationResult(done))
    } catch (err) {
      Alert.alert("Couldn't calibrate", reason(err))
    } finally {
      setMeasuring(false)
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
      <Section
        title="When a chat wants to use your phone"
        footer="Any chat can do it: just ask, for example “open Settings and turn on dark mode”. The AI sees your screen, which is sent to the model you chose, and can tap, type, swipe and pinch in other apps. A bar with a Stop button stays on top while it works. A few protected screens hide that bar, so Stop is in your notifications too."
      >
        {MODES.map(({ value, title, subtitle, icon }) => (
          <Row
            key={value}
            icon={icon}
            title={title}
            subtitle={busy && value === mode ? "One moment…" : subtitle}
            selected={status != null && value === mode}
            onPress={busy ? undefined : () => void choose(value)}
            testID={`phone-control-${value}`}
          />
        ))}
      </Section>

      {!connected ? (
        <>
          <Notice kind="info">Phone control needs phone access, which is off right now.</Notice>
          <Button kind="primary" icon="phone-portrait-outline" title="Set up phone access" onPress={() => router.push("/phone-access")} testID="phone-control-access" />
        </>
      ) : enabled && status && !status.ready && !busy ? (
        <>
          <Notice kind="error">{status.helper ? "Android no longer lets this app show the Stop button, so phone control is paused." : "Phone access is still starting."}</Notice>
          {status.helper ? <Button title="Fix it" onPress={() => void choose("always")} /> : null}
        </>
      ) : null}

      {enabled ? (
        <>
          <Button kind="primary" icon="mic-outline" title="Try the assistant" onPress={() => void StandaloneRuntime?.openAssistant(true)} testID="phone-control-try" />

          <Section title="Speed" footer={lastTask(status?.speed)}>
            <Row
              icon="speedometer-outline"
              title={status?.calibration ? "Calibrate again" : "Calibrate for this phone"}
              subtitle={
                measuring
                  ? "Measuring. Don't touch the screen…"
                  : status?.calibration
                    ? `Last done ${new Date(status.calibration.at).toLocaleDateString()}`
                    : "Takes about 15 seconds by itself, on a test page. Your apps aren't touched"
              }
              chevron={!measuring}
              onPress={measuring || !connected ? undefined : () => void calibrate()}
              testID="phone-control-calibrate"
            />
            <ToggleRow
              icon="flash-outline"
              title="Think lightly while using the phone"
              subtitle="Deep thinking before every tap is most of the wait. Your chat goes back to its own level afterwards"
              value={status?.quickThinking ?? true}
              onChange={(on) => void useAssistant.getState().setQuickThinking(on)}
            />
            <ToggleRow
              icon="play-skip-forward-outline"
              title="Skip animations while it works"
              subtitle="Turns the phone's animations off during a task, then back on"
              value={status?.skipAnimations ?? false}
              onChange={(on) => void useAssistant.getState().setSkipAnimations(on)}
            />
          </Section>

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

          <Section
            title="Limits"
            footer={status?.unattended ? "It pays, deletes and installs without asking you. Passwords and Android's permission requests are still yours alone." : "These are built into the tools, so they hold whatever the AI model decides."}
          >
            <ToggleRow icon="card-outline" title="Pay, delete and install without asking" subtitle={status?.unattended ? "On. Only Stop can prevent a mistake" : "Off. It asks you on screen first"} value={status?.unattended ?? false} onChange={setUnattended} />
            <Row icon="lock-closed-outline" title="Passwords" subtitle="You always type those yourself" />
            <Row icon="shield-checkmark-outline" title="Android permission requests" subtitle="Only you can answer them" />
          </Section>
        </>
      ) : null}
    </ScrollView>
  )
}

const styles = StyleSheet.create({
  content: { padding: 16, gap: 16 },
})
