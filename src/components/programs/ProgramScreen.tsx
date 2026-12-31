import { useEffect, useMemo, useState } from "react"
import { Alert, AppState, Linking, Pressable, ScrollView, StyleSheet, Text, TextInput, View, type ViewProps } from "react-native"
import * as Clipboard from "expo-clipboard"
import { requireNativeView } from "expo"
import { Stack } from "expo-router"
import { useTranslation } from "react-i18next"
import { BottomCard, Button, IconButton, Notice, Row } from "../ui"
import { useKeyboardInset } from "../chat/useKeyboardInset"
import StandaloneRuntime, { type ProgramId } from "../../../modules/standalone-runtime"
import { nameOf } from "../../lib/path-utils"
import { terminalColors } from "../../lib/terminal-colors"
import type { Theme } from "../../lib/theme"
import { program, updateProgram, usePrograms, PROGRAMS } from "../../stores/programs"
import { BUILT_IN_ID, useConnections } from "../../stores/connections"
import { useStandalone } from "../../stores/standalone"
import { useTheme } from "../../stores/theme"
import { Pictures } from "./Pictures"

const INFO = {
  "claude-code": { texts: "claudeCode", terms: "https://code.claude.com/docs/en/legal-and-compliance", download: 165, space: 340 },
  codex: { texts: "codex", terms: "https://openai.com/policies/", download: 165, space: 380 },
} as const

const titleOf = (id: ProgramId) => PROGRAMS.find((p) => p.id === id)?.title ?? id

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

const TerminalView = StandaloneRuntime ? requireNativeView<ViewProps & { program: ProgramId; colors: string }>("StandaloneRuntime") : null

export function ProgramScreen({ id }: { id: ProgramId }) {
  const state = usePrograms((all) => all[id])
  // Kept while it is closed, so the reason it ended stays readable.
  const terminal = state.running || state.exitCode !== null
  return state.version && terminal && state.phase === "ready" ? <Session id={id} /> : <Start id={id} />
}

/** The buttons at the top of the page. */
function TopButtons({ id, onMore }: { id: ProgramId; onMore?: () => void }) {
  const theme = useTheme()
  const styles = useMemo(() => createStyles(theme), [theme])
  const { t } = useTranslation()
  const [pictures, setPictures] = useState(false)
  return (
    <View style={styles.header}>
      {id === "codex" ? <IconButton icon="images-outline" label={t("codex.pictures")} testID="program-pictures" onPress={() => setPictures(true)} /> : null}
      {onMore ? <IconButton icon="ellipsis-horizontal" label={t("program.more")} testID="program-more" onPress={onMore} /> : null}
      {pictures ? <Pictures onClose={() => setPictures(false)} /> : null}
    </View>
  )
}

function useFolder() {
  const engineDir = useStandalone((s) => s.workDir)
  const projectDir = useConnections((s) => (s.activeConnection?.id === BUILT_IN_ID ? s.activeConnection.directory : undefined))
  return projectDir ?? engineDir
}

/** Before it runs: what it is, the download, and starting it. */
function Start({ id }: { id: ProgramId }) {
  const theme = useTheme()
  const styles = useMemo(() => createStyles(theme), [theme])
  const { t } = useTranslation()
  const state = usePrograms((all) => all[id])
  const name = titleOf(id)
  const info = INFO[id]
  const folder = useFolder()
  const busy = state.phase === "downloading" || state.phase === "unpacking"
  const percent = state.total > 0 ? Math.floor((state.done / state.total) * 100) : 0

  return (
    <ScrollView style={styles.container} contentContainerStyle={styles.start}>
      <Stack.Screen options={{ headerRight: () => <TopButtons id={id} /> }} />
      <Text style={styles.intro}>{t(`${info.texts}.intro`)}</Text>
      <Text style={styles.body}>{t(`${info.texts}.account`)}</Text>
      <Text style={styles.body}>{t(`${info.texts}.shares`)}</Text>
      {state.version ? null : <Text style={styles.body}>{t("program.size", { download: info.download, space: info.space })}</Text>}

      {state.problem ? <Notice kind="error">{state.problem}</Notice> : null}
      {state.phase === "failed" ? <Notice kind="error">{t("program.failed", { error: state.error ?? "" })}</Notice> : null}

      {busy ? (
        <View style={styles.progress} accessibilityLiveRegion="polite">
          <Text style={styles.body}>
            {state.phase === "unpacking" ? t("program.unpacking") : state.total > 0 ? t("program.downloading", { percent }) : t("program.connecting")}
          </Text>
          <View style={styles.track}>
            <View style={[styles.bar, { width: `${state.phase === "unpacking" ? 100 : percent}%` }]} />
          </View>
          <Button title={t("common.cancel")} onPress={() => void program(id, (n) => n.cancelProgram(id))} />
        </View>
      ) : state.version ? (
        <View style={styles.buttons}>
          <Button kind="primary" title={t("program.start")} testID="program-start" onPress={() => void program(id, (n) => n.startProgram(id, folder, false))} />
          <Button title={t("program.resume")} onPress={() => void program(id, (n) => n.startProgram(id, folder, true))} />
          <Text style={styles.small}>{t("program.startHint", { folder: folder ? nameOf(folder) : t("workspace.appWorkspace") })}</Text>
        </View>
      ) : (
        <Button kind="primary" icon="download-outline" title={t("program.download", { name })} testID="program-download" onPress={() => void program(id, (n) => n.installProgram(id))} />
      )}

      {state.version && !busy ? <Manage id={id} /> : null}
      <Text style={styles.small}>{t(`${info.texts}.terms`)}</Text>
      <Button title={t(`${info.texts}.readTerms`)} onPress={() => void Linking.openURL(info.terms)} />
    </ScrollView>
  )
}

function Manage({ id }: { id: ProgramId }) {
  const { t } = useTranslation()
  const theme = useTheme()
  const styles = useMemo(() => createStyles(theme), [theme])
  const version = usePrograms((all) => all[id].version)
  const name = titleOf(id)
  const remove = () =>
    Alert.alert(t("program.removeTitle", { name }), t("program.removeMessage", { space: INFO[id].space }), [
      { text: t("common.cancel"), style: "cancel" },
      { text: t("program.removeAll"), style: "destructive", onPress: () => void program(id, (n) => n.removeProgram(id, true)) },
      { text: t("program.removeKeep"), onPress: () => void program(id, (n) => n.removeProgram(id, false)) },
    ])
  return (
    <View style={styles.card}>
      <Row icon="arrow-up-circle-outline" title={t("program.update")} subtitle={t("program.updateHint", { version: version?.replace(/-linux.*$/, "") })} onPress={() => void program(id, (n) => n.installProgram(id))} />
      <Row icon="trash-outline" title={t("program.remove", { name })} destructive onPress={remove} />
    </View>
  )
}

function Session({ id }: { id: ProgramId }) {
  const theme = useTheme()
  const styles = useMemo(() => createStyles(theme), [theme])
  const { t } = useTranslation()
  const { running, exitCode, problem } = usePrograms((all) => all[id])
  const name = titleOf(id)
  const folder = useFolder()
  const { bottomPadding, maxInputHeight } = useKeyboardInset()
  const [input, setInput] = useState("")
  const [menu, setMenu] = useState(false)
  const [text, setText] = useState<string | null>(null)
  // Its notification is about this page.
  useEffect(() => {
    const clear = () => void StandaloneRuntime?.clearAlert(id).catch(() => {})
    clear()
    const sub = AppState.addEventListener("change", (state) => { if (state === "active") clear() })
    return () => sub.remove()
  }, [id])
  const colors = useMemo(() => JSON.stringify(terminalColors(theme)), [theme])

  const key = (keys: string) => void StandaloneRuntime?.keyProgram(id, keys)
  const send = () => {
    void StandaloneRuntime?.sendProgram(id, input)
    setInput("")
  }
  const close = () => {
    setMenu(false)
    updateProgram(id, { exitCode: null })
    void program(id, (n) => n.closeProgram(id))
  }
  const read = async () => {
    setMenu(false)
    setText((await StandaloneRuntime?.readTerminal()) || t("program.empty"))
  }

  return (
    <View style={styles.container}>
      <Stack.Screen options={{ headerRight: () => <TopButtons id={id} onMore={() => setMenu(true)} /> }} />
      {TerminalView ? <TerminalView style={styles.terminal} program={id} colors={colors} /> : null}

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
              placeholder={t("program.message")}
              placeholderTextColor={theme.textWeak}
              accessibilityLabel={t("program.message")}
              testID="program-input"
              multiline
            />
            <IconButton icon="arrow-up" size={20} filled label={t("program.send")} testID="program-send" onPress={send} />
          </View>
        </>
      ) : (
        <View style={[styles.ended, { paddingBottom: bottomPadding }]}>
          <Text style={styles.body}>{exitCode ? t("program.endedCode", { name, code: exitCode }) : t("program.ended", { name })}</Text>
          <View style={styles.endedButtons}>
            <Button kind="primary" title={t("program.start")} onPress={() => void program(id, (n) => n.startProgram(id, folder, false))} />
            <Button title={t("program.resume")} onPress={() => void program(id, (n) => n.startProgram(id, folder, true))} />
            <Button title={t("program.close")} onPress={close} />
          </View>
        </View>
      )}

      <BottomCard visible={menu} onClose={() => setMenu(false)} title={name}>
        <Row icon="copy-outline" title={t("program.copy")} onPress={() => void read()} />
        <Row
          icon="refresh"
          title={t("program.newChat")}
          onPress={() => {
            setMenu(false)
            void program(id, (n) => n.startProgram(id, folder, false))
          }}
        />
        <Row icon="close" title={t("program.close")} onPress={close} />
      </BottomCard>

      <BottomCard visible={text !== null} onClose={() => setText(null)} title={t("program.copyTitle")}>
        <ScrollView style={styles.copyScroll}>
          <Text selectable style={styles.copyText}>
            {text}
          </Text>
        </ScrollView>
        <View style={styles.copyButton}>
          <Button
            kind="primary"
            icon="copy-outline"
            title={t("program.copyAll")}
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
    header: { flexDirection: "row", alignItems: "center", gap: 4 },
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
