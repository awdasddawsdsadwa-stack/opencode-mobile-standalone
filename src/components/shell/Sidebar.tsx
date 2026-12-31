import { useCallback, useEffect, useMemo, useState } from "react"
import { Alert, FlatList, Pressable, StyleSheet, Text, TextInput, View } from "react-native"
import { router, usePathname } from "expo-router"
import { Ionicons } from "@expo/vector-icons"
import { useSafeAreaInsets } from "react-native-safe-area-context"
import { useTranslation } from "react-i18next"
import type { Theme } from "../../lib/theme"
import type { Session } from "../../lib/sdk"
import { nameOf } from "../../lib/path-utils"
import { sidebarRows, type SidebarRow } from "../../lib/session-dates"
import { BUILT_IN_ID, useConnections } from "../../stores/connections"
import { useEvents } from "../../stores/events"
import { useSessions } from "../../stores/sessions"
import { useStandalone } from "../../stores/standalone"
import { useTheme } from "../../stores/theme"
import { useUi } from "../../stores/ui"
import { PROGRAMS, usePrograms } from "../../stores/programs"
import type { ProgramId } from "../../../modules/standalone-runtime"
import { BottomCard, Button, Field, IconButton, Row, StatusDot, type IconName } from "../ui"

function rowKeyExtractor(row: SidebarRow): string {
  return row.type === "header" ? `group:${row.group}` : row.session.id
}

const close = () => useUi.getState().setSidebarOpen(false)

/** Main navigation: new chat, tools, and every chat grouped by date. */
export function Sidebar() {
  const theme = useTheme()
  const styles = useMemo(() => createStyles(theme), [theme])
  const insets = useSafeAreaInsets()
  const { t } = useTranslation()
  const pathname = usePathname()
  const open = useUi((s) => s.sidebarOpen)

  const sessions = useSessions((s) => s.sessions)
  const loadSessions = useSessions((s) => s.loadSessions)
  const deleteSession = useSessions((s) => s.deleteSession)
  const client = useConnections((s) => s.client)
  const clientForDirectory = useConnections((s) => s.clientForDirectory)
  const status = useEvents((s) => s.sessionStatus)
  const permissions = useEvents((s) => s.permissions)
  const questions = useEvents((s) => s.questions)

  const [query, setQuery] = useState("")
  const [refreshing, setRefreshing] = useState(false)
  const [menuFor, setMenuFor] = useState<Session | null>(null)
  const [renaming, setRenaming] = useState<Session | null>(null)
  const [title, setTitle] = useState("")

  useEffect(() => {
    if (open && client) void loadSessions()
  }, [open, client, loadSessions])

  const rows = useMemo(() => sidebarRows(sessions, query), [sessions, query])

  const go = (path: "/files" | "/terminal" | "/settings" | `/${ProgramId}`) => {
    close()
    if (pathname !== path) router.push(path)
  }

  const newChat = () => {
    close()
    router.dismissTo("/")
  }

  const openSession = useCallback(
    (session: Session) => {
      close()
      if (pathname === `/session/${session.id}`) return
      const target = {
        pathname: "/session/[id]" as const,
        params: { id: session.id, ...(session.directory ? { directory: session.directory } : {}) },
      }
      // Chats replace each other, so Back always leads home instead of through every chat visited.
      if (pathname.startsWith("/session/")) router.replace(target)
      else router.push(target)
    },
    [pathname],
  )

  const confirmDelete = (session: Session) => {
    setMenuFor(null)
    Alert.alert(t("sessionsList.alerts.deleteTitle"), t("sessionsList.alerts.deleteMessage", { title: session.title || t("sessionsList.untitledSession") }), [
      { text: t("common.cancel"), style: "cancel" },
      {
        text: t("common.delete"),
        style: "destructive",
        onPress: async () => {
          await deleteSession(session.id)
          if (pathname === `/session/${session.id}`) router.dismissTo("/")
        },
      },
    ])
  }

  const saveTitle = async () => {
    const session = renaming
    const next = title.trim()
    if (!session || !next) return
    setRenaming(null)
    const target = session.directory ? (clientForDirectory(session.directory) ?? client) : client
    try {
      await target?.session.update(session.id, { title: next })
      await loadSessions()
    } catch {
      Alert.alert(t("sessionsList.alerts.renameFailedTitle"), t("sessionsList.alerts.renameFailedMessage"))
    }
  }

  const renderRow = useCallback(
    ({ item: row }: { item: SidebarRow }) => {
      if (row.type === "header") {
        return (
          <Text style={styles.group} accessibilityRole="header">
            {t(`sidebar.${row.group}`)}
          </Text>
        )
      }
      const { session } = row
      const active = pathname === `/session/${session.id}`
      const waiting = (permissions[session.id]?.length ?? 0) + (questions[session.id]?.length ?? 0) > 0
      const busy = (status[session.id]?.type ?? "idle") !== "idle"
      return (
        <Pressable
          onPress={() => openSession(session)}
          onLongPress={() => setMenuFor(session)}
          accessibilityRole="button"
          accessibilityState={{ selected: active }}
          testID={`session-item-${session.id}`}
          style={({ pressed }) => [styles.chat, (active || pressed) && styles.chatActive]}
        >
          <View style={styles.chatText}>
            <Text style={[styles.chatTitle, active && styles.chatTitleActive]} numberOfLines={1}>
              {session.title || t("sessionsList.untitledSession")}
            </Text>
            {session.directory ? (
              <Text style={styles.chatFolder} numberOfLines={1}>
                {nameOf(session.directory)}
              </Text>
            ) : null}
          </View>
          {waiting ? <StatusDot state="bad" /> : busy ? <StatusDot state="busy" /> : null}
        </Pressable>
      )
    },
    [styles, t, pathname, status, permissions, questions, openSession],
  )

  return (
    <View style={[styles.container, { paddingTop: insets.top + 8, paddingBottom: Math.max(insets.bottom, 8) }]}>
      <View style={styles.top}>
        <Text style={styles.brand}>OpenCode</Text>
        <IconButton icon="close" label={t("common.close")} onPress={close} />
      </View>

      <ModeSwitch pathname={pathname} onOpenCode={newChat} onProgram={(id) => go(`/${id}`)} />

      <NavRow icon="create-outline" title={t("app.newChat")} onPress={newChat} testID="new-session-fab" strong />
      <NavRow icon="folder-outline" title={t("app.files")} onPress={() => go("/files")} testID="nav-files" />
      <NavRow icon="terminal-outline" title={t("app.terminal")} onPress={() => go("/terminal")} testID="nav-terminal" />

      <View style={styles.search}>
        <Ionicons name="search" size={17} color={theme.textWeak} />
        <TextInput
          style={styles.searchInput}
          value={query}
          onChangeText={setQuery}
          placeholder={t("sidebar.search")}
          placeholderTextColor={theme.textWeak}
          autoCapitalize="none"
          autoCorrect={false}
          returnKeyType="search"
          testID="sidebar-search"
        />
        {query ? <IconButton icon="close-circle" size={17} label={t("common.close")} onPress={() => setQuery("")} /> : null}
      </View>

      <FlatList
        style={styles.list}
        data={rows}
        keyExtractor={rowKeyExtractor}
        renderItem={renderRow}
        keyboardShouldPersistTaps="handled"
        refreshing={refreshing}
        onRefresh={async () => {
          setRefreshing(true)
          await loadSessions()
          setRefreshing(false)
        }}
        ListEmptyComponent={<Text style={styles.empty}>{query ? t("sidebar.noMatches") : t("sidebar.empty")}</Text>}
      />

      <Pressable onPress={() => go("/settings")} accessibilityRole="button" testID="nav-settings" style={({ pressed }) => [styles.bottom, pressed && styles.chatActive]}>
        <ConnectionStatus />
        <Ionicons name="settings-outline" size={21} color={theme.textBase} />
      </Pressable>

      <BottomCard visible={menuFor !== null} onClose={() => setMenuFor(null)} title={menuFor?.title || t("sessionsList.untitledSession")}>
        <Row
          icon="pencil-outline"
          title={t("sessionsList.actions.rename")}
          onPress={() => {
            setTitle(menuFor?.title ?? "")
            setRenaming(menuFor)
            setMenuFor(null)
          }}
        />
        <Row icon="trash-outline" title={t("common.delete")} destructive onPress={() => menuFor && confirmDelete(menuFor)} />
      </BottomCard>

      <BottomCard visible={renaming !== null} onClose={() => setRenaming(null)} title={t("sessionsList.renameModal.title")}>
        <View style={styles.form}>
          <Field value={title} onChangeText={setTitle} autoFocus selectTextOnFocus autoCapitalize="sentences" onSubmitEditing={saveTitle} returnKeyType="done" />
          <Button kind="primary" title={t("common.save")} onPress={saveTitle} disabled={!title.trim()} />
        </View>
      </BottomCard>
    </View>
  )
}

/** Which of the programs to work with. Each keeps its own chats; folders and phone tools are the same. */
function ModeSwitch({ pathname, onOpenCode, onProgram }: { pathname: string; onOpenCode: () => void; onProgram: (id: ProgramId) => void }) {
  const theme = useTheme()
  const styles = useMemo(() => createStyles(theme), [theme])
  const all = usePrograms()
  const programs = PROGRAMS.filter((p) => all[p.id].phase !== "unsupported")
  if (!programs.length) return null
  const current = programs.find((p) => pathname === `/${p.id}`)
  const option = (title: string, selected: boolean, onPress: () => void, testID: string) => (
    <Pressable key={testID} onPress={selected ? close : onPress} accessibilityRole="tab" accessibilityState={{ selected }} testID={testID} style={[styles.mode, selected && styles.modeSelected]}>
      <Text style={[styles.modeText, selected && styles.modeTextSelected]}>{title}</Text>
    </Pressable>
  )
  return (
    <View style={styles.modes} accessibilityRole="tablist">
      {option("OpenCode", !current, onOpenCode, "mode-opencode")}
      {programs.map((p) => option(p.title, p === current, () => onProgram(p.id), `mode-${p.id}`))}
    </View>
  )
}

function NavRow({ icon, title, onPress, testID, strong }: { icon: IconName; title: string; onPress: () => void; testID: string; strong?: boolean }) {
  const theme = useTheme()
  const styles = useMemo(() => createStyles(theme), [theme])
  return (
    <Pressable onPress={onPress} accessibilityRole="button" testID={testID} style={({ pressed }) => [styles.nav, pressed && styles.chatActive]}>
      <Ionicons name={icon} size={21} color={strong ? theme.interactive : theme.textBase} />
      <Text style={[styles.navText, strong && { color: theme.interactive, fontWeight: "600" }]}>{title}</Text>
    </Pressable>
  )
}

/** Where the assistant is running, and whether it is reachable right now. */
function ConnectionStatus() {
  const theme = useTheme()
  const styles = useMemo(() => createStyles(theme), [theme])
  const { t } = useTranslation()
  const connection = useConnections((s) => s.activeConnection)
  const transport = useEvents((s) => s.transport)
  const authError = useEvents((s) => s.authError)
  const engine = useStandalone((s) => s.engine)

  const onPhone = !connection || connection.id === BUILT_IN_ID
  let state: "ok" | "busy" | "bad" | "off"
  let label: string
  if (onPhone && engine !== "ready") {
    state = engine === "starting" ? "busy" : engine === "failed" ? "bad" : "off"
    label = t(`engine.${engine}`)
  } else if (authError) {
    state = "bad"
    label = t("sessionsList.empty.authFailedTitle")
  } else {
    state = transport === "live" ? "ok" : "busy"
    label = transport === "live" ? t("engine.ready") : t("engine.connecting")
  }
  return (
    <View style={styles.status} testID="connection-status-bar">
      <View testID="connection-status-dot">
        <StatusDot state={state} />
      </View>
      <View style={styles.chatText}>
        <Text style={styles.statusName} numberOfLines={1}>
          {connection?.name ?? t("app.thisPhone")}
        </Text>
        <Text style={styles.chatFolder} numberOfLines={1}>
          {label}
        </Text>
      </View>
    </View>
  )
}

const createStyles = (t: Theme) =>
  StyleSheet.create({
    container: { flex: 1, backgroundColor: t.surface },
    top: { flexDirection: "row", alignItems: "center", justifyContent: "space-between", paddingLeft: 20, paddingRight: 10, marginBottom: 6 },
    brand: { fontSize: 21, fontWeight: "700", letterSpacing: -0.4, color: t.textStrong },
    nav: { flexDirection: "row", alignItems: "center", gap: 14, minHeight: 46, paddingHorizontal: 12, marginHorizontal: 8, borderRadius: 12 },
    modes: { flexDirection: "row", marginHorizontal: 14, marginBottom: 8, padding: 3, borderRadius: 14, backgroundColor: t.surfaceInteractiveWeak },
    mode: { flex: 1, minHeight: 38, alignItems: "center", justifyContent: "center", borderRadius: 11 },
    modeSelected: { backgroundColor: t.surfaceRaised },
    modeText: { fontSize: 14, color: t.textWeak },
    modeTextSelected: { fontWeight: "600", color: t.textStrong },
    navText: { fontSize: 16, color: t.textStrong },
    search: {
      flexDirection: "row",
      alignItems: "center",
      gap: 8,
      height: 42,
      marginHorizontal: 14,
      marginTop: 12,
      paddingLeft: 12,
      borderRadius: 21,
      backgroundColor: t.surfaceInteractiveWeak,
    },
    searchInput: { flex: 1, height: 42, paddingVertical: 0, fontSize: 15, color: t.textStrong },
    list: { flex: 1, marginTop: 6 },
    group: { fontSize: 13, fontWeight: "600", color: t.textWeak, paddingHorizontal: 20, paddingTop: 16, paddingBottom: 6 },
    chat: { flexDirection: "row", alignItems: "center", gap: 10, minHeight: 50, paddingHorizontal: 12, paddingVertical: 6, marginHorizontal: 8, borderRadius: 12 },
    chatActive: { backgroundColor: t.surfaceInteractiveWeak },
    chatText: { flex: 1 },
    chatTitle: { fontSize: 15, color: t.textStrong },
    chatTitleActive: { fontWeight: "600" },
    chatFolder: { fontSize: 12, color: t.textWeak, marginTop: 1 },
    empty: { fontSize: 14, lineHeight: 20, color: t.textWeak, textAlign: "center", paddingHorizontal: 32, paddingTop: 32 },
    bottom: {
      flexDirection: "row",
      alignItems: "center",
      gap: 12,
      minHeight: 56,
      paddingHorizontal: 20,
      borderTopWidth: StyleSheet.hairlineWidth,
      borderTopColor: t.borderWeak,
    },
    status: { flex: 1, flexDirection: "row", alignItems: "center", gap: 12 },
    statusName: { fontSize: 15, fontWeight: "600", color: t.textStrong },
    form: { paddingHorizontal: 20, gap: 14 },
  })
