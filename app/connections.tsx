import { useState } from "react"
import { Alert, Pressable, ScrollView, StyleSheet, Text, View } from "react-native"
import { router } from "expo-router"
import { useSafeAreaInsets } from "react-native-safe-area-context"
import { useTranslation } from "react-i18next"
import { BottomCard, Button, IconButton, Row, Section } from "../src/components/ui"
import type { ServerConnection } from "../src/lib/types"
import { BUILT_IN_ID, useConnections } from "../src/stores/connections"
import { useSettings } from "../src/stores/settings"
import { useStandalone } from "../src/stores/standalone"
import { useTheme } from "../src/stores/theme"

const PAGE_SIZES = [10, 25, 50, 100, 200] as const

/** Choose between the engine on this phone and opencode servers on other computers. */
export default function ServersScreen() {
  const theme = useTheme()
  const insets = useSafeAreaInsets()
  const { t } = useTranslation()
  const connections = useConnections((s) => s.connections)
  const active = useConnections((s) => s.activeConnection)
  const setActiveConnection = useConnections((s) => s.setActiveConnection)
  const removeConnection = useConnections((s) => s.removeConnection)
  const engine = useStandalone((s) => s.engine)
  const pageSize = useSettings((s) => s.pageSize)
  const setPageSize = useSettings((s) => s.setPageSize)
  const [menuFor, setMenuFor] = useState<ServerConnection | null>(null)

  const confirmRemove = (connection: ServerConnection) => {
    setMenuFor(null)
    Alert.alert(t("connection.edit.alerts.deleteTitle"), t("connection.edit.alerts.deleteMessage", { name: connection.name }), [
      { text: t("common.cancel"), style: "cancel" },
      {
        text: t("common.delete"),
        style: "destructive",
        onPress: async () => {
          await removeConnection(connection.id)
          // Removing the last server must not leave the app connected to nothing.
          if (!useConnections.getState().activeConnection) void useStandalone.getState().ensureBuiltInServerRunning()
        },
      },
    ])
  }

  return (
    <ScrollView style={{ backgroundColor: theme.background }} contentContainerStyle={[styles.content, { paddingBottom: insets.bottom + 32 }]}>
      {engine !== "unavailable" ? (
        <Section>
          <Row
            icon="phone-portrait-outline"
            title={t("app.thisPhone")}
            subtitle={t(`engine.${engine}`)}
            selected={!active || active.id === BUILT_IN_ID}
            onPress={() => void useStandalone.getState().ensureBuiltInServerRunning({ activate: true })}
            testID="use-this-phone"
          />
        </Section>
      ) : null}

      {connections.length > 0 ? (
        <Section title={t("app.servers")}>
          {connections.map((c) => (
            <Row
              key={c.id}
              icon={c.type === "tunnel" ? "globe-outline" : c.type === "cloud" ? "cloud-outline" : "desktop-outline"}
              title={c.name}
              subtitle={c.url}
              selected={active?.id === c.id}
              onPress={() => void setActiveConnection(c.id)}
              onLongPress={() => setMenuFor(c)}
              right={<IconButton icon="ellipsis-vertical" size={18} label={t("connectionsList.actionsAlert.edit")} onPress={() => setMenuFor(c)} />}
            />
          ))}
        </Section>
      ) : null}
      <Button icon="add" title={t("sessionsList.empty.addConnectionButton")} onPress={() => router.push("/connection/add")} testID="add-connection-button" />

      <Section title={t("connectionsList.preferences.pageSizeLabel")} footer={t("connectionsList.preferences.pageSizeHint")}>
        <View style={styles.sizes}>
          {PAGE_SIZES.map((size) => (
            <Pressable
              key={size}
              onPress={() => void setPageSize(size)}
              accessibilityRole="radio"
              accessibilityState={{ selected: pageSize === size }}
              style={[styles.size, pageSize === size && { backgroundColor: theme.surfaceInteractiveWeak }]}
            >
              <Text style={{ fontSize: 15, color: pageSize === size ? theme.textStrong : theme.textBase, fontWeight: pageSize === size ? "600" : "400" }}>{size}</Text>
            </Pressable>
          ))}
        </View>
      </Section>

      <BottomCard visible={menuFor !== null} onClose={() => setMenuFor(null)} title={menuFor?.name}>
        <Row
          icon="pencil-outline"
          title={t("connectionsList.actionsAlert.edit")}
          onPress={() => {
            const id = menuFor?.id
            setMenuFor(null)
            if (id) router.push(`/connection/${id}`)
          }}
        />
        <Row icon="trash-outline" title={t("common.delete")} destructive onPress={() => menuFor && confirmRemove(menuFor)} />
      </BottomCard>
    </ScrollView>
  )
}

const styles = StyleSheet.create({
  content: { padding: 16, gap: 18 },
  sizes: { flexDirection: "row", gap: 6, padding: 10 },
  size: { flex: 1, minHeight: 44, borderRadius: 12, alignItems: "center", justifyContent: "center" },
})
