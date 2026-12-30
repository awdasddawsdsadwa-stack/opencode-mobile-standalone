import { useCallback, useEffect, useMemo, useRef, useState } from "react"
import { ActivityIndicator, Alert, KeyboardAvoidingView, Platform, Pressable, ScrollView, StyleSheet, Text, View } from "react-native"
import { router, Stack, useFocusEffect, useLocalSearchParams } from "expo-router"
import { Ionicons } from "@expo/vector-icons"
import { useTranslation } from "react-i18next"
import type BottomSheet from "@gorhom/bottom-sheet"
import { BUILTIN_COMMANDS, Composer, ComposerPickers, DirectoryBrowserSheet, useComposerSheets, useKeyboardInset, type Attachment } from "../src/components/chat"
import { WorkspaceSheet } from "../src/components/workspace/WorkspaceSheet"
import { Button, IconButton, Notice, type IconName } from "../src/components/ui"
import type { Theme } from "../src/lib/theme"
import { keyboardVerticalOffset } from "../src/lib/keyboard-offset"
import { nameOf } from "../src/lib/path-utils"
import StandaloneRuntime from "../modules/standalone-runtime"
import { useAssistant } from "../src/stores/assistant"
import { useAuth } from "../src/stores/auth"
import { modelToSend, useCatalog } from "../src/stores/catalog"
import { UpdateBanner } from "../src/components/UpdateBanner"
import { BUILT_IN_ID, useConnections } from "../src/stores/connections"
import { useEvents } from "../src/stores/events"
import { useSessions } from "../src/stores/sessions"
import { useStandalone } from "../src/stores/standalone"
import { useTheme } from "../src/stores/theme"

const SUGGESTIONS: Array<{ key: "page" | "explain" | "bug" | "phone"; icon: IconName }> = [
  { key: "page", icon: "globe-outline" },
  { key: "explain", icon: "book-outline" },
  { key: "bug", icon: "bug-outline" },
  { key: "phone", icon: "phone-portrait-outline" },
]

/** Home is a new chat: type, and the session is created when you send. */
export default function HomeScreen() {
  const theme = useTheme()
  const s = useMemo(() => createStyles(theme), [theme])
  const { t } = useTranslation()
  const params = useLocalSearchParams<{ prompt?: string }>()
  const { maxInputHeight, bottomPadding } = useKeyboardInset()
  const sheets = useComposerSheets()
  const browserRef = useRef<BottomSheet>(null)

  const [input, setInput] = useState("")
  const [attachments, setAttachments] = useState<Attachment[]>([])
  const [submitting, setSubmitting] = useState(false)
  const [workspaceOpen, setWorkspaceOpen] = useState(false)

  const client = useConnections((c) => c.client)
  const connection = useConnections((c) => c.activeConnection)
  const project = useConnections((c) => c.currentProject)
  const serverHome = useConnections((c) => c.serverHome)
  const clientForDirectory = useConnections((c) => c.clientForDirectory)
  const switchDirectory = useConnections((c) => c.switchDirectory)
  const loadSessions = useSessions((c) => c.loadSessions)
  const loadCatalog = useCatalog((c) => c.load)
  const catalogLoaded = useCatalog((c) => c.loaded)
  const providers = useCatalog((c) => c.providers)
  const engine = useStandalone((c) => c.engine)
  const engineError = useStandalone((c) => c.error)
  const backgroundAllowed = useStandalone((c) => c.backgroundAllowed)
  const backgroundAsked = useStandalone((c) => c.backgroundAsked)
  const phoneControl = useAssistant((c) => c.status?.ready ?? false)
  const authError = useEvents((c) => c.authError)

  const onPhone = !connection || connection.id === BUILT_IN_ID
  const root = project?.path?.absolute ?? connection?.directory
  const workspaceName = connection?.directory ? nameOf(connection.directory) : onPhone ? t("workspace.appWorkspace") : (project?.name ?? (root ? nameOf(root) : connection.name))

  useFocusEffect(
    useCallback(() => {
      if (!client) return
      void loadSessions()
      void loadCatalog(connection?.directory)
    }, [client, connection?.directory, loadSessions, loadCatalog]),
  )

  // "Ask about this file" and similar entry points prefill the composer.
  useEffect(() => {
    if (!params.prompt) return
    setInput(params.prompt)
    router.setParams({ prompt: undefined })
  }, [params.prompt])

  const send = async () => {
    const text = input.trim()
    if ((!text && attachments.length === 0) || submitting || !client) return
    if (!(await useAuth.getState().authenticateForMessage())) {
      Alert.alert(t("session.alerts.authRequiredTitle"), t("session.alerts.authRequiredMessage"))
      return
    }
    setSubmitting(true)
    const { createSession, sendMessage } = useSessions.getState()
    const { agent, model, variant, commands } = useCatalog.getState()
    try {
      const session = await createSession(undefined, connection?.directory)
      if (!session) throw new Error("no session")
      const open = () =>
        router.push({ pathname: "/session/[id]", params: { id: session.id, ...(session.directory ? { directory: session.directory } : {}) } })
      const [first, ...rest] = text.split(" ")
      const command = attachments.length === 0 && first.startsWith("/") ? commands.find((c) => c.name === first.slice(1)) : undefined
      if (command) {
        const target = session.directory ? (clientForDirectory(session.directory) ?? client) : client
        // A command answers only when its run ends, so open the chat first and report problems when they come.
        target.session
          .command(session.id, { command: command.name, arguments: rest.join(" "), agent, model: model ? `${model.providerID}/${model.modelID}` : undefined })
          .catch((err: unknown) => Alert.alert(t("composer.commandFailed"), err instanceof Error ? err.message : String(err)))
      } else {
        await sendMessage(text, modelToSend(), agent || undefined, attachments, variant ?? undefined)
      }
      open()
      setInput("")
      setAttachments([])
    } catch (err) {
      console.error("Starting a chat failed:", err)
      Alert.alert(t("session.alerts.sendFailedTitle"), t("session.alerts.sendFailedMessage"))
    } finally {
      setSubmitting(false)
    }
  }

  const engineDown = onPhone && engine !== "ready"
  const empty = input.length === 0 && attachments.length === 0

  return (
    <>
      <Stack.Screen
        options={{ headerRight: phoneControl ? () => <IconButton icon="mic-circle-outline" label={t("app.talk")} onPress={() => void StandaloneRuntime?.openAssistant(true)} testID="open-assistant" /> : undefined }}
      />
      <KeyboardAvoidingView
        style={s.screen}
        behavior={Platform.OS === "ios" ? "padding" : undefined}
        keyboardVerticalOffset={keyboardVerticalOffset(Platform.OS)}
      >
        <UpdateBanner />
        <ScrollView style={s.fill} contentContainerStyle={s.center} keyboardShouldPersistTaps="handled">
          <Text style={s.greeting} accessibilityRole="header">
            {t("home.greeting")}
          </Text>
        </ScrollView>

        <View style={[s.dock, { paddingBottom: bottomPadding }]}>
          {engineDown && engine === "starting" ? (
            <View style={s.starting} accessibilityLiveRegion="polite">
              <ActivityIndicator size="small" color={theme.interactive} />
              <Text style={s.startingText}>{t("engine.starting")}</Text>
            </View>
          ) : engineDown ? (
            <View style={s.problem}>
              <Notice kind={engine === "failed" ? "error" : "info"}>{engine === "failed" ? `${t("engine.failed")}. ${engineError ?? ""}` : t(`engine.${engine}`)}</Notice>
              <View style={s.problemActions}>
                {engine === "unavailable" ? (
                  <>
                    <Button kind="primary" title={t("sessionsList.empty.addConnectionButton")} icon="server-outline" onPress={() => router.push("/connection/add")} testID="add-connection-button" />
                    <Button title={t("sessionsList.empty.tryDemoButton")} onPress={() => router.push("/demo")} testID="try-demo-button" />
                  </>
                ) : (
                  <>
                    <Button kind="primary" title={engine === "failed" ? t("common.retry") : t("engine.start")} onPress={() => void useStandalone.getState().ensureBuiltInServerRunning()} />
                    <Button title={t("engine.viewLog")} onPress={() => router.push("/standalone")} />
                  </>
                )}
              </View>
            </View>
          ) : authError && connection ? (
            <View style={s.problem}>
              <Notice kind="error">{t("sessionsList.empty.authFailedSubtitle", { name: connection.name })}</Notice>
              {onPhone ? null : <Button title={t("sessionsList.empty.checkCredentialsButton")} onPress={() => router.push(`/connection/${connection.id}`)} testID="fix-connection-button" />}
            </View>
          ) : catalogLoaded && providers.length === 0 ? (
            <View style={s.problem}>
              <Notice kind="info">{t("home.noModels")}</Notice>
              <Button kind="primary" title={t("home.addProvider")} icon="key-outline" onPress={() => router.push("/providers")} />
            </View>
          ) : onPhone && backgroundAllowed === false && !backgroundAsked ? (
            <View style={s.problem}>
              <Notice kind="info">{t("background.prompt")}</Notice>
              <View style={s.problemActions}>
                <Button kind="primary" title={t("background.allow")} onPress={() => void useStandalone.getState().requestBackground()} testID="allow-background" />
                <Button title={t("background.notNow")} onPress={() => void useStandalone.getState().updatePrefs({ backgroundAsked: true })} />
              </View>
            </View>
          ) : empty ? (
            <ScrollView horizontal showsHorizontalScrollIndicator={false} style={s.suggestions} contentContainerStyle={s.suggestionsContent} keyboardShouldPersistTaps="handled">
              {SUGGESTIONS.map(({ key, icon }) => (
                <Pressable key={key} onPress={() => setInput(t(`home.suggest.${key}Prompt`))} accessibilityRole="button" style={({ pressed }) => [s.suggestion, pressed && s.pressed]}>
                  <Ionicons name={icon} size={17} color={theme.interactive} />
                  <Text style={s.suggestionText}>{t(`home.suggest.${key}`)}</Text>
                </Pressable>
              ))}
            </ScrollView>
          ) : null}

          <Composer
            value={input}
            onChange={setInput}
            attachments={attachments}
            onAttachmentsChange={setAttachments}
            onSend={() => void send()}
            disabled={!client || engineDown}
            submitting={submitting}
            placeholder={t("home.placeholder")}
            maxInputHeight={maxInputHeight}
            sheets={sheets}
            builtinCommands={BUILTIN_COMMANDS}
            onBuiltinCommand={() => {}}
            accessory={
              <Pressable
                onPress={() => setWorkspaceOpen(true)}
                accessibilityRole="button"
                accessibilityLabel={`${t("workspace.title")}: ${workspaceName}`}
                testID="workspace-chip"
                style={({ pressed }) => [s.workspace, pressed && s.pressed]}
              >
                <Ionicons name={onPhone ? "phone-portrait-outline" : "server-outline"} size={15} color={theme.textBase} />
                <Text style={s.workspaceText} numberOfLines={1}>
                  {onPhone ? workspaceName : `${connection.name} · ${workspaceName}`}
                </Text>
                <Ionicons name="chevron-down" size={13} color={theme.textWeak} />
              </Pressable>
            }
          />
        </View>
      </KeyboardAvoidingView>

      <WorkspaceSheet visible={workspaceOpen} onClose={() => setWorkspaceOpen(false)} onBrowse={() => browserRef.current?.expand()} />
      <DirectoryBrowserSheet
        sheetRef={browserRef}
        startDirectory={root ?? serverHome}
        clientForDirectory={clientForDirectory}
        isDark={false}
        onSelect={(directory) => void switchDirectory(directory)}
        onDismiss={() => {}}
      />
      <ComposerPickers sheets={sheets} />
    </>
  )
}

const createStyles = (t: Theme) =>
  StyleSheet.create({
    screen: { flex: 1, backgroundColor: t.background },
    fill: { flex: 1 },
    center: { flexGrow: 1, justifyContent: "center", alignItems: "center", paddingHorizontal: 24 },
    greeting: { fontSize: 28, lineHeight: 36, fontWeight: "600", letterSpacing: -0.5, color: t.textStrong, textAlign: "center" },
    dock: { paddingHorizontal: 12, gap: 10 },
    starting: { flexDirection: "row", alignItems: "center", justifyContent: "center", gap: 10, minHeight: 40 },
    startingText: { fontSize: 15, color: t.textBase },
    problem: { gap: 10 },
    problemActions: { flexDirection: "row", flexWrap: "wrap", gap: 10 },
    suggestions: { marginHorizontal: -12, flexGrow: 0 },
    suggestionsContent: { paddingHorizontal: 12, gap: 8 },
    suggestion: {
      flexDirection: "row",
      alignItems: "center",
      gap: 8,
      minHeight: 44,
      paddingHorizontal: 16,
      borderRadius: 22,
      borderWidth: 1,
      borderColor: t.borderWeak,
      backgroundColor: t.surfaceRaised,
    },
    suggestionText: { fontSize: 14, color: t.textStrong },
    pressed: { opacity: 0.6 },
    workspace: { flexDirection: "row", alignItems: "center", alignSelf: "flex-start", gap: 7, minHeight: 36, maxWidth: "92%", paddingHorizontal: 18, paddingTop: 8 },
    workspaceText: { flexShrink: 1, fontSize: 13, fontWeight: "500", color: t.textBase },
  })
