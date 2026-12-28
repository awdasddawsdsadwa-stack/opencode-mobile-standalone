import { useCallback, useEffect, useMemo, useRef, useState } from "react"
import {
  View,
  Text,
  ScrollView,
  TextInput,
  TouchableOpacity,
  StyleSheet,
  KeyboardAvoidingView,
  Platform,
} from "react-native"
import { IconButton } from "../src/components/ui"
import { BUILT_IN_ID, useConnections } from "../src/stores/connections"
import { useKeyboardInset } from "../src/components/chat/useKeyboardInset"
import StandaloneRuntime from "../modules/standalone-runtime"
import { useStandalone } from "../src/stores/standalone"
import { useTheme } from "../src/stores/theme"
import type { Theme } from "../src/lib/theme"

const QUICK_KEYS = [
  { label: "Ctrl+C", value: "\u0003", isControl: true },
  { label: "Ctrl+D", value: "\u0004", isControl: true },
  { label: "ls -la", value: "ls -la", isControl: false },
  { label: "pwd", value: "pwd", isControl: false },
  { label: "sdcard", value: "cd ~/sdcard && ls", isControl: false },
  { label: "providers", value: "opencode auth list", isControl: false },
] as const

export default function TerminalTabScreen() {
  const theme = useTheme()
  const styles = useMemo(() => createStyles(theme), [theme])
  const adbStatus = useStandalone((s) => s.adbStatus)
  const engineDir = useStandalone((s) => s.workDir)
  const refreshStatus = useStandalone((s) => s.refreshStatus)
  // Open where the assistant is working, so both look at the same files.
  const projectDir = useConnections((s) => (s.activeConnection?.id === BUILT_IN_ID ? s.activeConnection.directory : undefined))
  const workDir = projectDir ?? engineDir

  const [useAdb, setUseAdb] = useState(false)
  const [sessionId, setSessionId] = useState<string | null>(null)
  const [running, setRunning] = useState(false)
  const [output, setOutput] = useState<string>("")
  const [input, setInput] = useState("")
  const [history, setHistory] = useState<string[]>([])
  const [historyIdx, setHistoryIdx] = useState(-1)

  const { keyboardPadding, bottomPadding } = useKeyboardInset()
  const scrollRef = useRef<ScrollView>(null)
  const sessionIdRef = useRef<string | null>(null)

  const appendOutput = useCallback((chunk: string) => {
    setOutput((prev) => {
      const next = prev + chunk
      return next.length > 40_000 ? next.slice(-36_000) : next
    })
  }, [])

  const startShell = useCallback(
    async (adbMode: boolean) => {
      if (!StandaloneRuntime) {
        appendOutput("The terminal works on Android only.\n")
        return
      }
      if (sessionIdRef.current) {
        await StandaloneRuntime.stopTerminalSession(sessionIdRef.current).catch(() => {})
        sessionIdRef.current = null
      }
      setOutput(adbMode ? "Connecting to the phone shell...\n" : "")
      try {
        const id = await StandaloneRuntime.startTerminalSession(adbMode, workDir)
        sessionIdRef.current = id
        setSessionId(id)
        setRunning(true)
      } catch (e) {
        setRunning(false)
        setSessionId(null)
        appendOutput(`[error] ${e instanceof Error ? e.message : String(e)}\n`)
      }
    },
    [workDir, appendOutput],
  )

  useEffect(() => {
    refreshStatus()
    startShell(false)

    const nativeAny = StandaloneRuntime as unknown as {
      addListener?: (name: string, cb: (ev: any) => void) => { remove: () => void }
    } | null

    const subOut = nativeAny?.addListener?.("onTerminalOutput", (ev: { sessionId?: string; data?: string }) => {
      if (ev?.sessionId && ev.sessionId === sessionIdRef.current && ev.data) {
        appendOutput(ev.data)
      }
    })
    const subExit = nativeAny?.addListener?.("onTerminalExit", (ev: { sessionId?: string; exitCode?: number }) => {
      if (ev?.sessionId && ev.sessionId === sessionIdRef.current) {
        setRunning(false)
        appendOutput(`\n[Process exited with code ${ev.exitCode ?? 0}]\n`)
      }
    })

    return () => {
      subOut?.remove()
      subExit?.remove()
      if (sessionIdRef.current && StandaloneRuntime) {
        void StandaloneRuntime.stopTerminalSession(sessionIdRef.current).catch(() => {})
      }
    }
  }, [])

  useEffect(() => {
    const timer = setTimeout(() => {
      scrollRef.current?.scrollToEnd({ animated: false })
    }, 30)
    return () => clearTimeout(timer)
  }, [output])

  const sendLine = async (rawLine: string, isControl = false) => {
    if (!StandaloneRuntime) return
    if (!sessionIdRef.current || !running) {
      if (isControl) return
      await startShell(useAdb)
      if (!sessionIdRef.current) return
    }
    if (isControl) {
      await StandaloneRuntime.sendTerminalInput(sessionIdRef.current, rawLine)
      return
    }
    const line = rawLine
    appendOutput(`$ ${line}\n`)
    if (line.trim()) {
      setHistory((prev) => [line, ...prev.filter((h) => h !== line)].slice(0, 30))
      setHistoryIdx(-1)
    }
    await StandaloneRuntime.sendTerminalInput(sessionIdRef.current, `${line}\n`)
    setInput("")
  }

  const handleToggleMode = async (nextAdb: boolean) => {
    setUseAdb(nextAdb)
    await startShell(nextAdb)
  }

  const handleHistoryStep = (dir: 1 | -1) => {
    if (history.length === 0) return
    const nextIdx = Math.max(-1, Math.min(history.length - 1, historyIdx + dir))
    setHistoryIdx(nextIdx)
    setInput(nextIdx === -1 ? "" : history[nextIdx])
  }

  return (
    <KeyboardAvoidingView
      style={[styles.container, Platform.OS === "android" && { paddingBottom: keyboardPadding }]}
      behavior={Platform.OS === "ios" ? "padding" : undefined}
      keyboardVerticalOffset={90}
    >
      <View style={styles.toolbar}>
        <View style={styles.modeGroup}>
          <TouchableOpacity
            style={[styles.modeBtn, !useAdb && styles.modeBtnActive]}
            onPress={() => void handleToggleMode(false)}
          >
            <Text style={[styles.modeBtnText, !useAdb && styles.modeBtnTextActive]}>App</Text>
          </TouchableOpacity>
          <TouchableOpacity
            style={[styles.modeBtn, useAdb && styles.modeBtnActive]}
            onPress={() => void handleToggleMode(true)}
          >
            <Text style={[styles.modeBtnText, useAdb && styles.modeBtnTextActive]}>
              {adbStatus.connected ? "Phone" : "Phone (off)"}
            </Text>
          </TouchableOpacity>
        </View>

        <View style={styles.actionsGroup}>
          <View style={[styles.dot, { backgroundColor: running ? theme.success : theme.warning }]} />
          <IconButton icon="trash-outline" size={19} label="Clear" onPress={() => setOutput("")} />
          <IconButton icon="refresh" size={20} label="Restart shell" onPress={() => void startShell(useAdb)} />
        </View>
      </View>

      <ScrollView ref={scrollRef} style={styles.outputScroll} contentContainerStyle={styles.outputContent}>
        <Text selectable style={styles.outputText}>
          {output}
        </Text>
      </ScrollView>

      <ScrollView
        horizontal
        showsHorizontalScrollIndicator={false}
        style={styles.quickBar}
        contentContainerStyle={styles.quickBarContent}
        keyboardShouldPersistTaps="always"
      >
        <TouchableOpacity style={styles.quickChip} onPress={() => handleHistoryStep(1)}>
          <Text style={styles.quickChipText}>↑</Text>
        </TouchableOpacity>
        <TouchableOpacity style={styles.quickChip} onPress={() => handleHistoryStep(-1)}>
          <Text style={styles.quickChipText}>↓</Text>
        </TouchableOpacity>
        {QUICK_KEYS.map((k) => (
          <TouchableOpacity
            key={k.label}
            style={styles.quickChip}
            onPress={() => {
              if (k.isControl) {
                void sendLine(k.value, true)
              } else {
                void sendLine(k.value, false)
              }
            }}
          >
            <Text style={styles.quickChipText}>{k.label}</Text>
          </TouchableOpacity>
        ))}
      </ScrollView>

      <View style={[styles.inputBar, { paddingBottom: bottomPadding }]}>
        <Text style={styles.promptChar}>$</Text>
        <TextInput
          style={styles.input}
          value={input}
          onChangeText={setInput}
          placeholder={running ? "Type a command" : "Shell stopped. Run anything to restart it"}
          placeholderTextColor={theme.textWeaker}
          autoCapitalize="none"
          autoCorrect={false}
          returnKeyType="send"
          onSubmitEditing={() => void sendLine(input, false)}
        />
        <IconButton icon="arrow-up" size={20} filled label="Run" onPress={() => void sendLine(input, false)} />
      </View>
    </KeyboardAvoidingView>
  )
}

function createStyles(theme: Theme) {
  return StyleSheet.create({
    container: { flex: 1, backgroundColor: theme.background },
    toolbar: {
      flexDirection: "row",
      alignItems: "center",
      justifyContent: "space-between",
      paddingHorizontal: 12,
      paddingVertical: 8,
      borderBottomWidth: 1,
      borderBottomColor: theme.borderWeak,
      backgroundColor: theme.background,
    },
    modeGroup: { flexDirection: "row", gap: 6 },
    modeBtn: {
      minHeight: 36,
      justifyContent: "center",
      paddingHorizontal: 16,
      borderRadius: 18,
      backgroundColor: theme.surfaceRaised,
      borderWidth: 1,
      borderColor: theme.borderWeak,
    },
    modeBtnActive: { backgroundColor: theme.buttonPrimary, borderColor: theme.buttonPrimary },
    modeBtnText: { fontSize: 14, fontWeight: "600", color: theme.textWeak },
    modeBtnTextActive: { color: theme.buttonPrimaryText },
    actionsGroup: { flexDirection: "row", alignItems: "center" },
    dot: { width: 8, height: 8, borderRadius: 4, marginRight: 6 },
    outputScroll: { flex: 1, backgroundColor: theme.background },
    outputContent: { padding: 12 },
    outputText: { fontFamily: "monospace", fontSize: 13, lineHeight: 19, color: theme.textStrong },
    quickBar: {
      flexGrow: 0,
      backgroundColor: theme.background,
    },
    quickBarContent: { paddingHorizontal: 8, paddingVertical: 6, gap: 6, alignItems: "center" },
    quickChip: {
      minHeight: 36,
      justifyContent: "center",
      paddingHorizontal: 14,
      borderRadius: 18,
      backgroundColor: theme.surfaceRaised,
      borderWidth: 1,
      borderColor: theme.borderWeak,
    },
    quickChipText: { fontFamily: "monospace", fontSize: 13, color: theme.textBase },
    inputBar: {
      flexDirection: "row",
      alignItems: "center",
      gap: 8,
      paddingHorizontal: 10,
      paddingVertical: 8,
      backgroundColor: theme.background,
      borderTopWidth: 1,
      borderTopColor: theme.borderWeak,
    },
    promptChar: { fontFamily: "monospace", fontSize: 15, fontWeight: "700", color: theme.interactive },
    input: {
      flex: 1,
      fontFamily: "monospace",
      fontSize: 14,
      color: theme.textStrong,
      backgroundColor: theme.surfaceRaised,
      borderWidth: 1,
      borderColor: theme.borderWeak,
      borderRadius: 20,
      minHeight: 42,
      paddingHorizontal: 16,
      paddingVertical: 8,
    },
  })
}
