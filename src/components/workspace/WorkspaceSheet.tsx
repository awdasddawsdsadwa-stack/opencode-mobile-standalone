import { useEffect, useMemo, useState } from "react"
import { Alert, AppState, ScrollView, StyleSheet, View } from "react-native"
import { router } from "expo-router"
import { useTranslation } from "react-i18next"
import StandaloneRuntime from "../../../modules/standalone-runtime"
import { nameOf } from "../../lib/path-utils"
import { useCatalog } from "../../stores/catalog"
import { BUILT_IN_ID, useConnections } from "../../stores/connections"
import { useSessions } from "../../stores/sessions"
import { useStandalone } from "../../stores/standalone"
import { BottomCard, Button, Field, Row, ToggleRow } from "../ui"

interface Props {
  visible: boolean
  onClose: () => void
  onBrowse: () => void
}

/** Choose which folder the assistant works in. Folders on this phone come first. */
export function WorkspaceSheet({ visible, onClose, onBrowse }: Props) {
  const { t } = useTranslation()
  const connection = useConnections((s) => s.activeConnection)
  const recents = useConnections((s) => s.recentDirectories)
  const switchDirectory = useConnections((s) => s.switchDirectory)
  const workspaces = useStandalone((s) => s.workspaces)
  const loadWorkspaces = useStandalone((s) => s.loadWorkspaces)
  const createProject = useStandalone((s) => s.createProject)
  const [creating, setCreating] = useState(false)
  const [name, setName] = useState("")
  const [shared, setShared] = useState(false)
  const [busy, setBusy] = useState(false)

  const onPhone = !connection || connection.id === BUILT_IN_ID
  const current = connection?.directory

  useEffect(() => {
    if (!visible) return
    setCreating(false)
    setName("")
    if (!onPhone) return
    void loadWorkspaces()
    // Access is granted on a system page, so look again when the user comes back.
    const sub = AppState.addEventListener("change", (state) => {
      if (state === "active") void loadWorkspaces()
    })
    return () => sub.remove()
  }, [visible, onPhone, loadWorkspaces])

  const choose = async (directory?: string) => {
    onClose()
    await switchDirectory(directory)
    void useSessions.getState().loadSessions()
    void useCatalog.getState().load(directory)
  }

  const create = async () => {
    setBusy(true)
    try {
      await choose(await createProject(name, shared && !!workspaces?.fileAccess))
    } catch (err) {
      Alert.alert(t("workspace.createFailed"), err instanceof Error ? err.message : String(err))
    } finally {
      setBusy(false)
    }
  }

  const known = useMemo(() => new Set([workspaces?.root, ...(workspaces?.projects.map((p) => p.path) ?? [])]), [workspaces])
  const otherRecents = recents.filter((dir) => !known.has(dir))

  return (
    <BottomCard visible={visible} onClose={onClose} title={creating ? t("workspace.newProject") : t("workspace.title")}>
      {creating ? (
        <View style={styles.form}>
          <Field label={t("workspace.projectName")} value={name} onChangeText={setName} autoFocus onSubmitEditing={() => name.trim() && void create()} testID="project-name" />
          {workspaces?.fileAccess ? (
            <View style={styles.bleed}>
              <ToggleRow title={t("workspace.shared")} subtitle={t("workspace.sharedHint")} value={shared} onChange={setShared} />
            </View>
          ) : (
            <View style={styles.bleed}>
              <Row
                icon="folder-open-outline"
                title={t("workspace.allowAccess")}
                subtitle={t("workspace.sharedHint")}
                chevron
                onPress={() => void StandaloneRuntime?.requestFileAccess()}
              />
            </View>
          )}
          <Button kind="primary" title={t("workspace.create")} busy={busy} disabled={!name.trim()} onPress={() => void create()} testID="project-create" />
        </View>
      ) : (
        <ScrollView keyboardShouldPersistTaps="handled">
          {!onPhone ? (
            <Row
              icon="phone-portrait-outline"
              title={t("workspace.usePhone")}
              subtitle={t("workspace.usingServer", { name: connection.name })}
              onPress={() => {
                onClose()
                void useStandalone.getState().ensureBuiltInServerRunning({ activate: true })
              }}
            />
          ) : (
            <>
              <Row icon="add" title={t("workspace.newProject")} onPress={() => setCreating(true)} testID="new-project" />
              <Row icon="home-outline" title={t("workspace.appWorkspace")} selected={!current || current === workspaces?.root} onPress={() => void choose(undefined)} />
              {workspaces?.projects.map((p) => (
                <Row
                  key={p.path}
                  icon={p.shared ? "folder-open-outline" : "folder-outline"}
                  title={p.name}
                  subtitle={p.shared ? t("workspace.inStorage") : undefined}
                  selected={current === p.path}
                  onPress={() => void choose(p.path)}
                />
              ))}
            </>
          )}
          {otherRecents.map((dir) => (
            <Row key={dir} icon="time-outline" title={nameOf(dir) || dir} subtitle={dir} selected={current === dir} onPress={() => void choose(dir)} />
          ))}
          <Row
            icon="search-outline"
            title={t("workspace.browse")}
            chevron
            testID="browse-folders-button"
            onPress={() => {
              onClose()
              onBrowse()
            }}
          />
          <Row
            icon="server-outline"
            title={t("app.servers")}
            subtitle={t("settings.assistant.serversHint")}
            chevron
            onPress={() => {
              onClose()
              router.push("/connections")
            }}
          />
        </ScrollView>
      )}
    </BottomCard>
  )
}

const styles = StyleSheet.create({
  form: { paddingHorizontal: 20, gap: 14 },
  bleed: { marginHorizontal: -16 },
})
