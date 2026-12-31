import { useEffect, useMemo, useState } from "react"
import { Alert, AppState, Linking, Pressable, ScrollView, StyleSheet, Text, TextInput, View, type ViewProps } from "react-native"
import * as Clipboard from "expo-clipboard"
import { requireNativeView } from "expo"
import { Stack } from "expo-router"
import { useTranslation } from "react-i18next"
import { BottomCard, Button, IconButton, Notice, Row } from "../src/components/ui"
import { useKeyboardInset } from "../src/components/chat/useKeyboardInset"
import StandaloneRuntime from "../modules/standalone-runtime"
import { nameOf } from "../src/lib/path-utils"
import { terminalColors } from "../src/lib/terminal-colors"
import type { Theme } from "../src/lib/theme"
import { claudeCode, useClaudeCode } from "../src/stores/claude-code"
import { BUILT_IN_ID, useConnections } from "../src/stores/connections"
import { useStandalone } from "../src/stores/standalone"
import { useTheme } from "../src/stores/theme"

const TERMS = "https://code.claude.com/docs/en/legal-and-compliance"

// What a phone keyboard doesn't have, and the menus need.
const KEYS = [
  { label: "Esc", keys: "\u001b" },
  { label: "↑", keys: "\u001b[A" },
  { label: "↓", keys: "\u001b[B" },
  { label: "←", keys: "\u001b[D" },
  { label: "→", keys: "\u001b[C" },
  { label: "Enter", keys: "\r" },
  { label: "Tab", keys: "\t" },
  { label: "Shift+Tab", keys: "\u001b[Z" },
  { label: "Space", keys: " " },
  { label: "⌫", keys: "\u007f" },
  { label: "Ctrl+C", keys: "\u0003" },
  { label: "Ctrl+O", keys: "\u000f" },
] as const

const TerminalView = StandaloneRuntime ? requireNativeView<ViewProps & { colors: string }>("StandaloneRuntime") : null

export default function ClaudeCodeScreen() {
  const state = useClaudeCode()
  // Kept while it is closed, so the reason it ended stays readable.
  const terminal = state.running || state.exitCode !== null
  return state.version && terminal && state.phase === "ready" ? <Session /> : <Start />
}

function useFolder() {
  const engineDir = useStandalone((s) => s.workDir)
  const projectDir = useConnections((s) => (s.activeConnection?.id === BUILT_IN_ID ? s.activeConnection.directory : undefined))
  return projectDir ?? engineDir
}

/** Before it runs: what it is, the download, and starting it. */
function Start() {
  const theme = useTheme()
  const styles = useMemo(() => createStyles(theme), [theme])
  const { t } = useTranslation()
  const state = useClaudeCode()
  const folder = useFolder()
  const busy = state.phase === "downloading" || state.phase === "unpacking"
  const percent = state.total > 0 ? Math.floor((state.done / state.total) * 100) : 0

  return (
    <ScrollView style={styles.container} contentContainerStyle={styles.start}>
      <Text style={styles.intro}>{t("claudeCode.intro")}</Text>
      <Text style={styles.body}>{t("claudeCode.account")}</Text>
      <Text style={styles.body}>{t("claudeCode.shares")}</Text>
      {state.version ? null : <Text style={styles.body}>{t("claudeCode.size")}</Text>}

      {state.problem ? <Notice kind="error">{state.problem}</Notice> : null}
      {state.phase === "failed" ? <Notice kind="error">{t("claudeCode.failed", { error: state.error ?? "" })}</Notice> : null}

      {busy ? (
        <View style={styles.progress} accessibilityLiveRegion="polite">
          <Text style={styles.body}>
            {state.phase === "unpacking" ? t("claudeCode.unpacking") : state.total > 0 ? t("claudeCode.downloading", { percent }) : t("claudeCode.connecting")}
          </Text>
          <View style={styles.track}>
            <View style={[styles.bar, { width: `${state.phase === "unpacking" ? 100 : percent}%` }]} />
          </View>
          <Button title={t("common.cancel")} onPress={() => void claudeCode((n) => n.cancelClaudeCode())} />
        </View>
      ) : state.version ? (
        <View style={styles.buttons}>
          <Button kind="primary" title={t("claudeCode.start")} testID="claude-start" onPress={() => void claudeCode((n) => n.startClaudeCode(folder, false))} />
          <Button title={t("claudeCode.resume")} onPress={() => void claudeCode((n) => n.startClaudeCode(folder, true))} />
          <Text style={styles.small}>{t("claudeCode.startHint", { folder: folder ? nameOf(folder) : t("workspace.appWorkspace") })}</Text>
        </View>
      ) : (
        <Button kind="primary" icon="download-outline" title={t("claudeCode.download")} testID="claude-download" onPress={() => void claudeCode((n) => n.installClaudeCode())} />
      )}

      {state.version && !busy ? <Manage /> : null}
      <Text style={styles.small}>{t("claudeCode.terms")}</Text>
      <Button title={t("claudeCode.readTerms")} onPress={() => void Linking.openURL(TERMS)} />
    </ScrollView>
  )
}

function Manage() {
  const { t } = useTranslation()
  const theme = useTheme()
  const styles = useMemo(() => createStyles(theme), [theme])
  const version = useClaudeCode((s) => s.version)
  const remove = () =>
    Alert.alert(t("claudeCode.removeTitle"), t("claudeCode.removeMessage"), [
      { text: t("common.cancel"), style: "cancel" },
      { text: t("claudeCode.removeAll"), style: "destructive", onPress: () => void claudeCode((n) => n.removeClaudeCode(true)) },
      { text: t("claudeCode.removeKeep"), onPress: () => void claudeCode((n) => n.removeClaudeCode(false)) },
    ])
  return (
    <View style={styles.card}>
      <Row icon="arrow-up-circle-outline" title={t("claudeCode.update")} subtitle={t("claudeCode.updateHint", { version })} onPress={() => void claudeCode((n) => n.installClaudeCode())} />
      <Row icon="trash-outline" title={t("claudeCode.remove")} destructive onPress={remove} />
    </View>
  )
}

function Session() {
  const theme = useTheme()
  const styles = useMemo(() => createStyles(theme), [theme])
  const { t } = useTranslation()
  const { running, exitCode, problem } = useClaudeCode()
  const folder = useFolder()
  const { bottomPadding, maxInputHeight } = useKeyboardInset()
  const [input, setInput] = useState("")
  const [menu, setMenu] = useState(false)
  const [text, setText] = useState<string | null>(null)
  // Its notification is about this page.
  useEffect(() => {
    const clear = () => void StandaloneRuntime?.clearAlert("claude-code").catch(() => {})
    clear()
    const sub = AppState.addEventListener("change", (state) => { if (state === "active") clear() })
    return () => sub.remove()
  }, [])
  const colors = useMemo(() => JSON.stringify(terminalColors(theme)), [theme])

  const key = (keys: string) => void StandaloneRuntime?.keyClaudeCode(keys)
  const send = () => {
    void StandaloneRuntime?.sendClaudeCode(input)
    setInput("")
  }
  const close = () => {
    setMenu(false)
    useClaudeCode.setState({ exitCode: null })
    void claudeCode((n) => n.closeClaudeCode())
  }
  const read = async () => {
    setMenu(false)
    setText((await StandaloneRuntime?.readClaudeCode()) || t("claudeCode.empty"))
  }

  return (
    <View style={styles.container}>
      <Stack.Screen options={{ headerRight: () => <IconButton icon="ellipsis-horizontal" label={t("claudeCode.more")} testID="claude-more" onPress={() => setMenu(true)} /> }} />
      {TerminalView ? <TerminalView style={styles.terminal} colors={colors} /> : null}

      {problem ? <Notice kind="error">{problem}</Notice> : null}
      {running ? (
        <>
          <ScrollView horizontal showsHorizontalScrollIndicator={false} style={styles.keys} contentContainerStyle={styles.keysContent} keyboardShouldPersistTaps="always">
            {KEYS.map((k) => (
              <Pressable key={k.label} onPress={() => key(k.keys)} accessibilityRole="button" style={({ pressed }) => [styles.key, pressed && styles.keyPressed]}>
                <Text style={styles.keyText}>{k.label}</Text>
              </Pressable>
            ))}
          </ScrollView>
          <View style={[styles.inputBar, { paddingBottom: bottomPadding }]}>
            <TextInput
              style={[styles.input, { maxHeight: maxInputHeight }]}
              value={input}
              onChangeText={setInput}
              placeholder={t("claudeCode.message")}
              placeholderTextColor={theme.textWeak}
              accessibilityLabel={t("claudeCode.message")}
              testID="claude-input"
              multiline
            />
            <IconButton icon="arrow-up" size={20} filled label={t("claudeCode.send")} testID="claude-send" onPress={send} />
          </View>
        </>
      ) : (
        <View style={[styles.ended, { paddingBottom: bottomPadding }]}>
          <Text style={styles.body}>{exitCode ? t("claudeCode.endedCode", { code: exitCode }) : t("claudeCode.ended")}</Text>
          <View style={styles.endedButtons}>
            <Button kind="primary" title={t("claudeCode.start")} onPress={() => void claudeCode((n) => n.startClaudeCode(folder, false))} />
            <Button title={t("claudeCode.resume")} onPress={() => void claudeCode((n) => n.startClaudeCode(folder, true))} />
            <Button title={t("claudeCode.close")} onPress={close} />
          </View>
        </View>
      )}

      <BottomCard visible={menu} onClose={() => setMenu(false)} title="Claude Code">
        <Row icon="copy-outline" title={t("claudeCode.copy")} onPress={() => void read()} />
        <Row
          icon="refresh"
          title={t("claudeCode.newChat")}
          onPress={() => {
            setMenu(false)
            void claudeCode((n) => n.startClaudeCode(folder, false))
          }}
        />
        <Row icon="close" title={t("claudeCode.close")} onPress={close} />
      </BottomCard>

      <BottomCard visible={text !== null} onClose={() => setText(null)} title={t("claudeCode.copyTitle")}>
        <ScrollView style={styles.copyScroll}>
          <Text selectable style={styles.copyText}>
            {text}
          </Text>
        </ScrollView>
        <View style={styles.copyButton}>
          <Button
            kind="primary"
            icon="copy-outline"
            title={t("claudeCode.copyAll")}
            onPress={() => {
              void Clipboard.setStringAsync(text ?? "")
              setText(null)
            }}
          />
        </View>
      </BottomCard>
    </View>
  )
}

const createStyles = (t: Theme) =>
  StyleSheet.create({
    container: { flex: 1, backgroundColor: t.background },
    start: { padding: 20, gap: 16 },
    intro: { fontSize: 20, lineHeight: 28, fontWeight: "600", color: t.textStrong },
    body: { fontSize: 15, lineHeight: 22, color: t.textBase },
    small: { fontSize: 13, lineHeight: 19, color: t.textWeak },
    buttons: { gap: 10 },
    progress: { gap: 12 },
    track: { height: 6, borderRadius: 3, overflow: "hidden", backgroundColor: t.borderWeaker },
    bar: { height: 6, borderRadius: 3, backgroundColor: t.interactive },
    card: { backgroundColor: t.surfaceRaised, borderRadius: 18, borderWidth: 1, borderColor: t.borderWeaker, overflow: "hidden" },
    terminal: { flex: 1 },
    keys: { flexGrow: 0, borderTopWidth: StyleSheet.hairlineWidth, borderTopColor: t.borderWeak },
    keysContent: { paddingHorizontal: 8, paddingVertical: 6, gap: 6, alignItems: "center" },
    key: {
      minHeight: 38,
      minWidth: 44,
      alignItems: "center",
      justifyContent: "center",
      paddingHorizontal: 12,
      borderRadius: 19,
      backgroundColor: t.surfaceRaised,
      borderWidth: 1,
      borderColor: t.borderWeak,
    },
    keyPressed: { backgroundColor: t.surfaceInteractiveWeak },
    keyText: { fontSize: 14, color: t.textBase },
    inputBar: { flexDirection: "row", alignItems: "flex-end", gap: 8, paddingHorizontal: 10, paddingTop: 2 },
    input: {
      flex: 1,
      minHeight: 44,
      paddingHorizontal: 16,
      paddingVertical: 10,
      borderRadius: 22,
      borderWidth: 1,
      borderColor: t.borderWeak,
      backgroundColor: t.surfaceRaised,
      fontSize: 16,
      color: t.textStrong,
    },
    ended: { gap: 12, paddingHorizontal: 16, paddingTop: 12, borderTopWidth: StyleSheet.hairlineWidth, borderTopColor: t.borderWeak },
    endedButtons: { flexDirection: "row", flexWrap: "wrap", gap: 8 },
    copyScroll: { flexGrow: 0, flexShrink: 1, paddingHorizontal: 20 },
    copyText: { fontFamily: "monospace", fontSize: 12, lineHeight: 18, color: t.textStrong },
    copyButton: { padding: 20, paddingTop: 12 },
  })
