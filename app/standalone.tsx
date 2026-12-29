import { useEffect, useState } from "react"
import { Alert, Platform, ScrollView, StyleSheet, Text, View } from "react-native"
import { useSafeAreaInsets } from "react-native-safe-area-context"
import { useTranslation } from "react-i18next"
import StandaloneRuntime from "../modules/standalone-runtime"
import { Button, Field, Notice, Row, Section, StatusDot, ToggleRow } from "../src/components/ui"
import { useStandalone } from "../src/stores/standalone"
import { useTheme } from "../src/stores/theme"

const SHARED_WORKSPACE = "/storage/emulated/0/OpenCode"

/** Status, workspace folder, log and advanced options of the engine on this phone. */
export default function EngineScreen() {
  const theme = useTheme()
  const insets = useSafeAreaInsets()
  const { t } = useTranslation()
  const engine = useStandalone((s) => s.engine)
  const error = useStandalone((s) => s.error)
  const busy = useStandalone((s) => s.busy)
  const booting = useStandalone((s) => s.booting)
  const status = useStandalone((s) => s.serverStatus)
  const logs = useStandalone((s) => s.serverLogs)
  const port = useStandalone((s) => s.port)
  const workDir = useStandalone((s) => s.workDir)
  const background = useStandalone((s) => s.backgroundAllowed)
  const useAdb = useStandalone((s) => s.useAdbForServer)
  const proxy = useStandalone((s) => s.infiniteActiveProxy)
  const proxyIp = useStandalone((s) => s.infiniteExitIp)
  const proxyLatency = useStandalone((s) => s.infiniteLatencyMs)
  const egressMode = useStandalone((s) => s.infiniteMode)
  const warpProxyUrl = useStandalone((s) => s.infiniteWarpProxyUrl)
  const infinite = useStandalone((s) => s.infiniteEnabled)
  const proxyList = useStandalone((s) => s.infiniteProxyListUrl)
  const customProxies = useStandalone((s) => s.infiniteCustomProxies)
  const lastProxyEvent = useStandalone((s) => s.infiniteLastEvent)
  const { refreshStatus, updatePrefs, startServer, stopServer, rotateProxyAndRestart, restartWarpApp, resetWarpRegistration } = useStandalone.getState()

  const confirmWarpReset = () =>
    Alert.alert("Erase the WARP app's data?", "This deletes everything in Cloudflare's 1.1.1.1 app: its settings, sign-in and any WARP+ licence. You set it up again afterwards.", [
      { text: "Cancel", style: "cancel" },
      { text: "Erase", style: "destructive", onPress: () => void resetWarpRegistration() },
    ])

  const [advanced, setAdvanced] = useState(false)
  const [portText, setPortText] = useState(String(port))
  const [listText, setListText] = useState(proxyList)
  const [warpText, setWarpText] = useState(warpProxyUrl)
  const [customText, setCustomText] = useState(customProxies)

  useEffect(() => {
    void refreshStatus()
    const timer = setInterval(() => void refreshStatus(), 3000)
    return () => clearInterval(timer)
  }, [])

  const working = busy || booting
  const restart = () => void startServer(proxy)

  const chooseFolder = async (folder: string) => {
    if (folder && !(await StandaloneRuntime?.hasFileAccess())) {
      Alert.alert("Allow file access first", "Android needs your permission to keep a workspace in phone storage. Allow it on the next page, then choose this again.", [
        { text: t("common.cancel"), style: "cancel" },
        { text: "Continue", onPress: () => void StandaloneRuntime?.requestFileAccess() },
      ])
      return
    }
    await updatePrefs({ workDir: folder, projectDir: "" })
    restart()
  }

  const savePort = async () => {
    const next = Number.parseInt(portText, 10)
    if (!(next >= 1024 && next <= 65535) || next === 4097) {
      Alert.alert("Choose another port", "Use a number from 1024 to 65535. 4097 is taken by phone access.")
      return
    }
    await updatePrefs({ port: next })
    restart()
  }

  return (
    <ScrollView style={{ backgroundColor: theme.background }} contentContainerStyle={[styles.content, { paddingBottom: insets.bottom + 32 }]} keyboardShouldPersistTaps="handled">
      <Section footer="Runs only on this phone and is protected by its own password.">
        <Row
          icon="hardware-chip-outline"
          title={t(`engine.${engine}`)}
          subtitle={status?.running ? `Port ${status.port}${status.viaDeviceShell ? ", as the device shell" : ""}` : undefined}
          right={<StatusDot state={engine === "ready" ? "ok" : engine === "starting" ? "busy" : engine === "failed" ? "bad" : "off"} />}
        />
      </Section>
      {error ? <Notice kind="error">{error}</Notice> : null}
      <View style={styles.inline}>
        <View style={styles.grow}>
          <Button kind="primary" title={status?.running ? "Restart" : t("engine.start")} busy={working} onPress={restart} />
        </View>
        {status?.running ? (
          <View style={styles.grow}>
            <Button title={t("composer.stop")} disabled={working} onPress={() => void stopServer()} />
          </View>
        ) : null}
      </View>

      <Section title={t("workspace.title")} footer="Changing this restarts the engine. Your existing files stay where they are.">
        <Row icon="lock-closed-outline" title={t("workspace.appWorkspace")} subtitle="Private to this app. Deleted if you uninstall it" selected={!workDir} onPress={() => void chooseFolder("")} />
        <Row icon="folder-open-outline" title="Phone storage" subtitle="The OpenCode folder, visible to other apps and to phone access" selected={workDir === SHARED_WORKSPACE} onPress={() => void chooseFolder(SHARED_WORKSPACE)} />
      </Section>

      <Section title={t("background.title")}>
        <Row
          icon="moon-outline"
          title={background ? t("background.allowed") : t("background.allow")}
          subtitle={background ? undefined : t("background.notAllowed")}
          selected={background || undefined}
          onPress={background ? undefined : () => void useStandalone.getState().requestBackground()}
        />
        <Row icon="settings-outline" title={t("background.maker")} subtitle={t("background.makerHint")} chevron onPress={() => void StandaloneRuntime?.openAppSettings()} />
      </Section>

      <Section title="Log">
        <ScrollView style={styles.log} nestedScrollEnabled>
          <Text selectable style={[styles.logText, { color: theme.textBase }]}>
            {logs.length > 0 ? logs.slice(-80).join("\n") : "Nothing logged yet."}
          </Text>
        </ScrollView>
      </Section>

      <Button title={advanced ? "Hide advanced options" : "Advanced options"} onPress={() => setAdvanced((v) => !v)} />
      {advanced ? (
        <>
          <Section title="Permissions" footer="Everything the assistant runs gets shell access, not just the phone tools. Needs phone access and a workspace in phone storage. Chats are kept separately from normal mode.">
            <ToggleRow title="Run as device shell" value={useAdb} onChange={(value) => void updatePrefs({ useAdbForServer: value }).then(restart)} />
          </Section>
          <View style={styles.inline}>
            <View style={styles.grow}>
              <Field label="Port" value={portText} onChangeText={setPortText} keyboardType="number-pad" />
            </View>
            <View style={styles.bottom}>
              <Button title="Save" disabled={portText === String(port)} onPress={() => void savePort()} />
            </View>
          </View>
          <Section title="Proxy" footer="Sends all model traffic through proxies from the list below when a provider reports a usage limit. Public proxies are run by strangers, and avoiding limits can break a provider's terms.">
            <ToggleRow title="Switch proxy on usage limits" subtitle={proxy ? `Using ${proxy}${proxyLatency != null ? ` · ${proxyLatency}ms` : ""}${proxyIp ? ` · IP ${proxyIp}` : ""}` : "Direct connection"} value={infinite} onChange={(value) => void updatePrefs({ infiniteEnabled: value })} />
          </Section>
          {infinite || proxy ? (
            <>
              <View style={styles.inline}>
                {(["auto", "warp", "airplane", "proxy"] as const).map((m) => (
                  <View key={m} style={styles.grow}>
                    <Button
                      title={m === "auto" ? "Auto" : m === "warp" ? "WARP" : m === "airplane" ? "Data" : "Proxy"}
                      kind={egressMode === m ? "primary" : "secondary"}
                      onPress={() => void updatePrefs({ infiniteMode: m })}
                    />
                  </View>
                ))}
              </View>
              <Field label="Local WARP proxy URL" value={warpText} onChangeText={setWarpText} />
              <Field label="Proxy list address" value={listText} onChangeText={setListText} />
              <Field label="Your own proxies, one per line" value={customText} onChangeText={setCustomText} multiline />
              {lastProxyEvent ? <Notice kind="info">{lastProxyEvent}</Notice> : null}
              <View style={styles.inline}>
                <View style={styles.grow}>
                  <Button title="Save" onPress={() => void updatePrefs({ infiniteWarpProxyUrl: warpText.trim(), infiniteProxyListUrl: listText.trim(), infiniteCustomProxies: customText })} />
                </View>
              </View>
              <View style={styles.inline}>
                <View style={styles.grow}>
                  <Button title="Restart WARP" disabled={working} onPress={() => void restartWarpApp()} />
                </View>
                <View style={styles.grow}>
                  <Button title="Reset WARP" disabled={working} onPress={confirmWarpReset} />
                </View>
              </View>
              <View style={styles.inline}>
                {proxy ? (
                  <View style={styles.grow}>
                    <Button title="Go direct" disabled={working} onPress={() => void startServer(null)} />
                  </View>
                ) : null}
                <View style={styles.grow}>
                  <Button title={working ? "Testing..." : "Switch now"} disabled={working} onPress={() => void rotateProxyAndRestart()} />
                </View>
              </View>
            </>
          ) : null}
        </>
      ) : null}
    </ScrollView>
  )
}

const styles = StyleSheet.create({
  content: { padding: 16, gap: 18 },
  inline: { flexDirection: "row", gap: 12 },
  grow: { flex: 1 },
  bottom: { justifyContent: "flex-end" },
  log: { maxHeight: 260, padding: 14 },
  logText: { fontFamily: Platform.OS === "ios" ? "Menlo" : "monospace", fontSize: 12, lineHeight: 18 },
})
