import { useCallback, useMemo, useState } from "react"
import { ActivityIndicator, Alert, FlatList, StyleSheet, Text, View } from "react-native"
import { router, useFocusEffect } from "expo-router"
import { useSafeAreaInsets } from "react-native-safe-area-context"
import { useTranslation } from "react-i18next"
import { BottomCard, Button, Field, Notice, Row, Section } from "../src/components/ui"
import { ProviderSignIn } from "../src/components/ProviderSignIn"
import { sortProviders, type ProviderAuth } from "../src/lib/provider-auth"
import type { Theme } from "../src/lib/theme"
import { useCatalog } from "../src/stores/catalog"
import StandaloneRuntime from "../modules/standalone-runtime"
import { useConnections } from "../src/stores/connections"
import { useTheme } from "../src/stores/theme"

function providerKey(provider: ProviderAuth): string {
  return provider.id
}

/** Add and remove API keys. Before this screen, that needed `opencode auth login` in a terminal. */
export default function ProvidersScreen() {
  const theme = useTheme()
  const s = useMemo(() => createStyles(theme), [theme])
  const { t } = useTranslation()
  const insets = useSafeAreaInsets()
  const client = useConnections((c) => c.client)
  const connection = useConnections((c) => c.activeConnection)

  const [providers, setProviders] = useState<ProviderAuth[] | null>(null)
  const [query, setQuery] = useState("")
  const [selected, setSelected] = useState<ProviderAuth | null>(null)
  const [key, setKey] = useState("")
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)

  const load = useCallback(async () => {
    if (!client) return
    try {
      setProviders(await client.provider.auth())
      setError(null)
    } catch (err) {
      setProviders([])
      setError(err instanceof Error ? err.message : String(err))
    }
  }, [client])

  useFocusEffect(
    useCallback(() => {
      void load()
    }, [load]),
  )

  const close = () => {
    setSelected(null)
    setKey("")
  }

  const run = async (action: () => Promise<unknown>) => {
    setBusy(true)
    try {
      await action()
      close()
      await load()
      await useCatalog.getState().load(connection?.directory)
    } catch (err) {
      Alert.alert(t("providers.failed"), err instanceof Error ? err.message : String(err))
    } finally {
      setBusy(false)
    }
  }

  const rows = useMemo(() => sortProviders(providers ?? [], query), [providers, query])

  return (
    <View style={s.screen}>
      <FlatList
        data={rows}
        keyExtractor={providerKey}
        keyboardShouldPersistTaps="handled"
        contentContainerStyle={{ paddingBottom: insets.bottom + 24 }}
        ListHeaderComponent={
          <View style={s.header}>
            <Text style={s.intro}>{t("providers.intro", { place: connection?.name ?? t("app.thisPhone") })}</Text>
            {StandaloneRuntime ? (
              <Section>
                <Row icon="desktop-outline" title={t("app.localModels")} subtitle={t("providers.localHint")} chevron onPress={() => router.push("/local-models")} testID="local-models" />
              </Section>
            ) : null}
            <Field value={query} onChangeText={setQuery} placeholder={t("providers.search")} testID="provider-search" />
            {error ? <Notice kind="error">{error}</Notice> : null}
          </View>
        }
        renderItem={({ item }) => (
          <Row
            title={item.name}
            subtitle={item.connected ? t("providers.connected") : undefined}
            selected={item.connected}
            chevron={!item.connected}
            onPress={() => setSelected(item)}
            testID={`provider-${item.id}`}
          />
        )}
        ListEmptyComponent={
          providers === null ? (
            <View style={s.waiting}>
              <ActivityIndicator color={theme.interactive} />
              {client ? null : <Text style={s.intro}>{t("providers.waiting")}</Text>}
            </View>
          ) : null
        }
      />

      <BottomCard visible={selected !== null} onClose={close} title={selected?.name}>
        <View style={s.form}>
          {selected && client && selected.signIns?.length ? (
            <ProviderSignIn
              key={selected.id}
              client={client}
              providerID={selected.id}
              methods={selected.signIns}
              onDone={() =>
                void run(async () => {
                  Alert.alert(t("providers.connected"), t("providers.signedIn", { name: selected.name }))
                })
              }
            />
          ) : null}
          {selected?.acceptsKey ? (
            <>
              <Field label={t("providers.apiKey")} value={key} onChangeText={setKey} secureTextEntry autoFocus={!selected.signIns?.length} autoComplete="off" importantForAutofill="no" testID="provider-key" />
              <Button
                kind={selected.signIns?.length ? "secondary" : "primary"}
                title={t("providers.connect")}
                busy={busy}
                disabled={!key.trim()}
                testID="provider-connect"
                onPress={() => void run(() => client!.provider.setKey(selected.id, key.trim()))}
              />
            </>
          ) : selected?.signIns?.length ? null : (
            <Notice kind="info">{t("providers.needsBrowser")}</Notice>
          )}
          {selected?.connected && (selected.credentialID || connection?.api === "v1") ? (
            <Button kind="danger" title={t("providers.remove")} busy={busy} onPress={() => void run(() => client!.provider.removeKey(selected))} />
          ) : null}
        </View>
      </BottomCard>
    </View>
  )
}

const createStyles = (t: Theme) =>
  StyleSheet.create({
    screen: { flex: 1, backgroundColor: t.background },
    header: { padding: 16, gap: 14 },
    intro: { fontSize: 14, lineHeight: 20, color: t.textBase },
    waiting: { alignItems: "center", gap: 12, paddingTop: 40 },
    form: { paddingHorizontal: 20, gap: 14 },
  })
