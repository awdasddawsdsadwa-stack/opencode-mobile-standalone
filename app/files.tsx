import { useCallback, useEffect, useMemo, useRef, useState } from "react"
import { ActivityIndicator, BackHandler, FlatList, Pressable, ScrollView, StyleSheet, Text, View } from "react-native"
import { router, useFocusEffect } from "expo-router"
import { Ionicons } from "@expo/vector-icons"
import { useSafeAreaInsets } from "react-native-safe-area-context"
import { useTranslation } from "react-i18next"
import type BottomSheet from "@gorhom/bottom-sheet"
import { DirectoryBrowserSheet } from "../src/components/chat"
import { CodeBlock } from "../src/components/markdown/CodeBlock"
import { Markdown } from "../src/components/markdown"
import { WorkspaceSheet } from "../src/components/workspace/WorkspaceSheet"
import { Button, IconButton, Notice } from "../src/components/ui"
import { joinPath, languageOf, parentPath, MAX_LINES, sortEntries, viewableText } from "../src/lib/file-view"
import { nameOf } from "../src/lib/path-utils"
import type { FileEntry } from "../src/lib/sdk"
import type { Theme } from "../src/lib/theme"
import { BUILT_IN_ID, useConnections } from "../src/stores/connections"
import { useTheme } from "../src/stores/theme"

function entryKey(entry: FileEntry): string {
  return `${entry.type}:${entry.name}`
}

type OpenFile = { path: string; state: "loading" } | { path: string; state: "failed" } | { path: string; state: "ready"; text: string; truncated: boolean }

/** Browse and read the current workspace, wherever it is. */
export default function FilesScreen() {
  const theme = useTheme()
  const s = useMemo(() => createStyles(theme), [theme])
  const { t } = useTranslation()
  const insets = useSafeAreaInsets()
  const client = useConnections((c) => c.client)
  const connection = useConnections((c) => c.activeConnection)
  const project = useConnections((c) => c.currentProject)
  const clientForDirectory = useConnections((c) => c.clientForDirectory)
  const switchDirectory = useConnections((c) => c.switchDirectory)
  const browserRef = useRef<BottomSheet>(null)

  const [dir, setDir] = useState("")
  const [entries, setEntries] = useState<FileEntry[] | null>(null)
  const [failed, setFailed] = useState(false)
  const [file, setFile] = useState<OpenFile | null>(null)
  const [workspaceOpen, setWorkspaceOpen] = useState(false)
  // Answers can arrive out of order when tapping quickly; only the latest counts.
  const request = useRef(0)

  const load = useCallback(
    async (path: string) => {
      if (!client) return
      const id = ++request.current
      try {
        const list = await client.file.list({ path: path || "." })
        if (id !== request.current) return
        setEntries(sortEntries(list))
        setFailed(false)
      } catch {
        if (id !== request.current) return
        setEntries([])
        setFailed(true)
      }
    },
    [client],
  )

  // A different workspace starts at its top folder.
  useEffect(() => {
    setDir("")
    setFile(null)
    setEntries(null)
  }, [client])

  useFocusEffect(
    useCallback(() => {
      void load(dir)
    }, [load, dir]),
  )

  const openFile = async (path: string) => {
    setFile({ path, state: "loading" })
    try {
      const view = viewableText(await client!.file.read(path))
      setFile((current) => (current?.path !== path ? current : view ? { path, state: "ready", ...view } : { path, state: "failed" }))
    } catch {
      setFile((current) => (current?.path === path ? { path, state: "failed" } : current))
    }
  }

  const goUp = useCallback(() => {
    if (file) {
      setFile(null)
      return true
    }
    if (dir) {
      setEntries(null)
      setDir(parentPath(dir))
      return true
    }
    return false
  }, [file, dir])

  // Android's Back climbs the folders before it leaves the screen.
  useFocusEffect(
    useCallback(() => {
      const sub = BackHandler.addEventListener("hardwareBackPress", goUp)
      return () => sub.remove()
    }, [goUp]),
  )

  const onPhone = !connection || connection.id === BUILT_IN_ID
  const rootName = connection?.directory ? nameOf(connection.directory) : onPhone ? t("workspace.appWorkspace") : (project?.name ?? connection.name)
  const location = file?.path ?? dir

  return (
    <View style={s.screen}>
      <View style={s.bar}>
        {location ? <IconButton icon="arrow-up" label={t("files.up")} onPress={goUp} testID="directory-up-button" /> : null}
        <Pressable onPress={() => setWorkspaceOpen(true)} accessibilityRole="button" style={s.crumbs} testID="workspace-chip">
          <Text style={s.root} numberOfLines={1}>
            {rootName}
            {location ? <Text style={s.path}>{` / ${location.split("/").join(" / ")}`}</Text> : null}
          </Text>
          {location ? null : <Ionicons name="chevron-down" size={14} color={theme.textWeak} />}
        </Pressable>
      </View>

      {file ? (
        <>
          <ScrollView style={s.fill} contentContainerStyle={s.file}>
            {file.state === "loading" ? (
              <ActivityIndicator color={theme.interactive} style={s.spinner} />
            ) : file.state === "failed" ? (
              <Notice kind="info">{t("files.readFailed")}</Notice>
            ) : (
              <>
                {file.truncated ? <Notice kind="info">{t("files.truncated", { n: MAX_LINES })}</Notice> : null}
                {/\.(md|markdown)$/i.test(file.path) ? <Markdown>{file.text}</Markdown> : <CodeBlock code={file.text} language={languageOf(file.path)} />}
              </>
            )}
          </ScrollView>
          <View style={[s.footer, { paddingBottom: Math.max(12, insets.bottom) }]}>
            <Button
              title={t("files.askAbout")}
              icon="chatbubble-outline"
              onPress={() => router.dismissTo({ pathname: "/", params: { prompt: t("files.askPrompt", { path: file.path }) } })}
            />
          </View>
        </>
      ) : entries === null ? (
        <ActivityIndicator color={theme.interactive} style={s.spinner} />
      ) : (
        <FlatList
          data={entries}
          keyExtractor={entryKey}
          contentContainerStyle={{ paddingBottom: insets.bottom + 16 }}
          onRefresh={() => void load(dir)}
          refreshing={false}
          renderItem={({ item }) => (
            <Pressable
              onPress={() => {
                const path = joinPath(dir, item.name)
                if (item.type === "directory") {
                  setEntries(null)
                  setDir(path)
                } else void openFile(path)
              }}
              accessibilityRole="button"
              testID={`file-row-${item.name}`}
              style={({ pressed }) => [s.row, pressed && s.rowPressed]}
            >
              <Ionicons name={item.type === "directory" ? "folder" : "document-text-outline"} size={21} color={item.type === "directory" ? theme.interactive : theme.textWeak} />
              <Text style={[s.name, item.name.startsWith(".") && s.hidden]} numberOfLines={1}>
                {item.name}
              </Text>
              {item.type === "directory" ? <Ionicons name="chevron-forward" size={17} color={theme.textWeak} /> : null}
            </Pressable>
          )}
          ListEmptyComponent={
            <View style={s.empty}>
              <Ionicons name="folder-open-outline" size={40} color={theme.textWeaker} />
              <Text style={s.emptyText}>{failed ? t("files.loadFailed") : t("files.empty")}</Text>
              {failed ? <Button title={t("common.retry")} onPress={() => void load(dir)} /> : null}
            </View>
          }
        />
      )}

      <WorkspaceSheet visible={workspaceOpen} onClose={() => setWorkspaceOpen(false)} onBrowse={() => browserRef.current?.expand()} />
      <DirectoryBrowserSheet
        sheetRef={browserRef}
        startDirectory={project?.path?.absolute ?? connection?.directory ?? null}
        clientForDirectory={clientForDirectory}
        isDark={false}
        onSelect={(directory) => void switchDirectory(directory)}
        onDismiss={() => {}}
      />
    </View>
  )
}

const createStyles = (t: Theme) =>
  StyleSheet.create({
    screen: { flex: 1, backgroundColor: t.background },
    fill: { flex: 1 },
    bar: { flexDirection: "row", alignItems: "center", minHeight: 48, paddingHorizontal: 12, gap: 4, borderBottomWidth: StyleSheet.hairlineWidth, borderBottomColor: t.borderWeak },
    crumbs: { flex: 1, minHeight: 44, flexDirection: "row", alignItems: "center", gap: 6, paddingHorizontal: 8 },
    root: { flexShrink: 1, fontSize: 15, fontWeight: "600", color: t.textStrong },
    path: { fontWeight: "400", color: t.textBase },
    row: { flexDirection: "row", alignItems: "center", gap: 14, minHeight: 50, paddingHorizontal: 20 },
    rowPressed: { backgroundColor: t.surfaceInteractiveWeak },
    name: { flex: 1, fontSize: 16, color: t.textStrong },
    hidden: { color: t.textWeak },
    spinner: { marginTop: 48 },
    file: { padding: 16, gap: 8 },
    footer: { paddingHorizontal: 16, paddingTop: 10, borderTopWidth: StyleSheet.hairlineWidth, borderTopColor: t.borderWeak },
    empty: { alignItems: "center", gap: 12, paddingTop: 72, paddingHorizontal: 32 },
    emptyText: { fontSize: 15, color: t.textWeak },
  })
