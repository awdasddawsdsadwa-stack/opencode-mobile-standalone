import { useEffect, useState } from "react"
import { Alert, AppState, ScrollView, StyleSheet, View } from "react-native"
import { useSafeAreaInsets } from "react-native-safe-area-context"
import { Button, Field, Notice, Row, Section, StatusDot } from "../src/components/ui"
import StandaloneRuntime from "../modules/standalone-runtime"
import { useStandalone } from "../src/stores/standalone"
import { useTheme } from "../src/stores/theme"

/** Pair Wireless debugging, which gives the assistant Android's shell user, and install developer tools. */
export default function PhoneAccessScreen() {
  const theme = useTheme()
  const insets = useSafeAreaInsets()
  const adb = useStandalone((s) => s.adbStatus)
  const discovery = useStandalone((s) => s.adbDiscovery)
  const devTools = useStandalone((s) => s.devTools)
  const { refreshStatus, refreshDevTools, installDevTools, startShizukuNotificationSetup, startAdbDiscovery, stopAdbDiscovery, pairAdb, connectAdb, disconnectAdb } = useStandalone.getState()

  const [waiting, setWaiting] = useState(false)
  const [manual, setManual] = useState(false)
  const [installing, setInstalling] = useState(false)
  const [turningOn, setTurningOn] = useState(false)
  const [host, setHost] = useState("127.0.0.1")
  const [port, setPort] = useState("")
  const [code, setCode] = useState("")

  useEffect(() => {
    void refreshStatus().then(refreshDevTools)
    // Pairing finishes in the notification shade, so look again on return.
    const sub = AppState.addEventListener("change", (state) => {
      if (state === "active") void refreshStatus().then(refreshDevTools)
    })
    return () => {
      sub.remove()
      void stopAdbDiscovery().catch(() => {})
    }
  }, [])

  useEffect(() => {
    if (!discovery.running && !waiting) return
    const timer = setInterval(() => void refreshStatus(), 2000)
    return () => clearInterval(timer)
  }, [discovery.running, waiting])

  useEffect(() => {
    if (!adb.connected) return
    setWaiting(false)
    void refreshDevTools()
  }, [adb.connected])

  const connect = async (toHost = host, toPort = Number.parseInt(port, 10)) => {
    if (!toPort) {
      Alert.alert("Enter the port", "It is shown on the Wireless debugging page, after the colon.")
      return
    }
    const res = await connectAdb(toHost, toPort)
    if (!res.connected) Alert.alert("Couldn't connect", res.lastError ?? "Check that Wireless debugging is on.")
  }

  const pair = async () => {
    const pairPort = Number.parseInt(port, 10)
    if (!pairPort || !/^\d{6}$/.test(code.trim())) {
      Alert.alert("Check the code", "Enter the port and the 6-digit code from “Pair device with pairing code”.")
      return
    }
    if (await pairAdb(host, pairPort, code.trim())) {
      setCode("")
      setPort("")
      Alert.alert("Paired", "Now enter the port from the main Wireless debugging page and tap Connect.")
    } else {
      Alert.alert("Pairing failed", useStandalone.getState().error ?? "The code may have expired. Open a new one and try again.")
    }
  }

  const turnOn = async () => {
    setTurningOn(true)
    try {
      if (!(await useStandalone.getState().turnOnPhoneAccess())) {
        Alert.alert("Turn on Wireless debugging first", "It is in Developer options. Android switches it off after a restart or when you change Wi-Fi.")
      }
    } finally {
      setTurningOn(false)
    }
  }

  const stayOn = async () => {
    try {
      await StandaloneRuntime?.enableUsbDebugging()
    } catch (err) {
      Alert.alert("Couldn't turn on USB debugging", err instanceof Error ? err.message : String(err))
    }
    await refreshStatus()
  }

  const install = async () => {
    setInstalling(true)
    try {
      await installDevTools()
    } catch (err) {
      Alert.alert("Couldn't install", err instanceof Error ? err.message : String(err))
    } finally {
      setInstalling(false)
    }
  }

  return (
    <ScrollView style={{ backgroundColor: theme.background }} contentContainerStyle={[styles.content, { paddingBottom: insets.bottom + 32 }]} keyboardShouldPersistTaps="handled">
      <Section footer="Off by default. When it is on, the assistant can list and open apps, read logs, take screenshots, and reach files other apps saved on this phone. It can't read other apps' private data. Turning it on also lets this app run in the background.">
        <Row
          icon="phone-portrait-outline"
          title={adb.connected ? "Phone access is on" : "Phone access is off"}
          subtitle={adb.connected ? (adb.background ? "Works while you use other apps" : "Works while this app is open") : (adb.lastError ?? "Pair Wireless debugging to turn it on")}
          right={<StatusDot state={adb.connected ? "ok" : waiting ? "busy" : "off"} />}
        />
      </Section>

      {adb.connected ? (
        <>
          {adb.usbDebugging === false ? (
            <Section footer="Android stops phone access when Wi-Fi drops, unless USB debugging is on too. A computer you plug in still has to be approved on this screen first.">
              <Row icon="wifi-outline" title="Stay on without Wi-Fi" subtitle="Turns on USB debugging" chevron onPress={() => void stayOn()} testID="phone-access-stay-on" />
            </Section>
          ) : null}
          <Button title="Turn off" onPress={() => void disconnectAdb()} />
        </>
      ) : (
        <>
          <Section title="Turn it on">
            <Row title="1. Open Developer options" subtitle="The button below takes you there. Turn on Wireless debugging. If Developer options is missing, tap the build number in About phone 7 times." />
            <Row title="2. Tap “Pair device with pairing code”" subtitle="Android shows a 6-digit code." />
            <Row title="3. Enter the code in the notification" subtitle="Pull down the notification shade and reply to “Enter pairing code”. The code page has to stay open." />
          </Section>
          <Button
            kind="primary"
            icon="open-outline"
            title={waiting ? "Open Developer options again" : "Open Developer options"}
            onPress={() => {
              setWaiting(true)
              void startShizukuNotificationSetup()
            }}
          />
          {adb.paired ? <Button title="Already paired? Turn on" busy={turningOn} onPress={() => void turnOn()} testID="phone-access-on" /> : null}
        </>
      )}

      {devTools?.bundled !== false ? (
        <Section title="Developer tools" footer="Adds git, Python, GitHub CLI, jq, ripgrep, JADX and apktool for the assistant. The bundle is about 190 MB before unpacking. Works best with a project kept in phone storage.">
          <Row
            icon="construct-outline"
            title={devTools?.installed ? "Installed" : "Not installed"}
            subtitle={devTools?.installed ? "Ready to use" : adb.connected ? "Unpacking can take a while" : "Turn on phone access first"}
            selected={devTools?.installed || undefined}
          />
        </Section>
      ) : null}
      {devTools?.bundled && !devTools.installed && adb.connected ? <Button title="Install developer tools" icon="download-outline" busy={installing} onPress={() => void install()} /> : null}

      <Button title={manual ? "Hide manual setup" : "Set up manually"} onPress={() => setManual((v) => !v)} />
      {manual ? (
        <>
          <Section title="Found on this phone">
            <Row
              icon="search-outline"
              title={discovery.running ? "Looking for Wireless debugging…" : "Look for Wireless debugging"}
              onPress={() => void (discovery.running ? stopAdbDiscovery() : startAdbDiscovery())}
            />
            {discovery.pairDevices.map((d) => (
              <Row
                key={`pair-${d.port}`}
                title={`Pairing port ${d.port}`}
                subtitle="Tap to fill in below"
                onPress={() => {
                  setHost(d.host)
                  setPort(String(d.port))
                }}
              />
            ))}
            {discovery.connectDevices.map((d) => (
              <Row key={`connect-${d.port}`} title={`Connect on port ${d.port}`} subtitle="Tap to connect" onPress={() => void connect(d.host, d.port)} />
            ))}
          </Section>
          <View style={styles.inline}>
            <View style={styles.grow}>
              <Field label="Address" value={host} onChangeText={setHost} />
            </View>
            <View style={styles.port}>
              <Field label="Port" value={port} onChangeText={setPort} keyboardType="number-pad" />
            </View>
          </View>
          <Field label="Pairing code (first time only)" value={code} onChangeText={setCode} keyboardType="number-pad" maxLength={6} />
          <View style={styles.inline}>
            <View style={styles.grow}>
              <Button title="Pair" onPress={() => void pair()} />
            </View>
            <View style={styles.grow}>
              <Button title="Connect" onPress={() => void connect()} />
            </View>
          </View>
          {adb.lastError && !adb.connected ? <Notice kind="error">{adb.lastError}</Notice> : null}
        </>
      ) : null}
    </ScrollView>
  )
}

const styles = StyleSheet.create({
  content: { padding: 16, gap: 18 },
  inline: { flexDirection: "row", gap: 12 },
  grow: { flex: 1 },
  port: { width: 110 },
})
