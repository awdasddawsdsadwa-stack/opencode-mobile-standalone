import type { Theme } from "../src/lib/theme"
import { useTheme } from "../src/stores/theme"
import { useMemo, useCallback, useEffect, useState } from "react"
import { Alert, Linking, Pressable, ScrollView, StyleSheet, Text, useColorScheme, View } from "react-native"
import { useSafeAreaInsets } from "react-native-safe-area-context"
import { useTranslation } from "react-i18next"
import { router } from "expo-router"
import { BottomCard, Row, Section, StatusDot, ToggleRow, type IconName } from "../src/components/ui"
import { useAssistant } from "../src/stores/assistant"
import { useAuth } from "../src/stores/auth"
import { useSettings } from "../src/stores/settings"
import { useStandalone } from "../src/stores/standalone"
import {
  categories,
  categoryMeta,
  setup as setupNotifications,
  granted as notificationsGranted,
} from "../src/lib/notifications"
import type { Category } from "../src/lib/notifications"
import { hasTelemetryConsent, setTelemetryConsent } from "../src/lib/telemetry"
import { PRIVACY_POLICY_URL } from "../src/lib/links"
import { CURRENT_VERSION, checkForUpdate, type AvailableUpdate } from "../src/lib/update-check"
import type { LocalePreference } from "../src/lib/i18n/locale-resolve"
import { PRESET_IDS, PRESET_META, getTheme } from "../src/lib/theme"

export default function SettingsScreen() {
  const theme = useTheme()
  const styles = useMemo(() => createStyles(theme), [theme])
  const colorScheme = useColorScheme()
  const isDark = colorScheme === "dark"
  const { t } = useTranslation()

  const { settings, hasBiometrics, updateSettings, lock } = useAuth()
  const insets = useSafeAreaInsets()
  const engine = useStandalone((s) => s.engine)
  const adbConnected = useStandalone((s) => s.adbStatus.connected)
  const skipApprovals = useAssistant((s) => s.status?.skipApprovals ?? false)
  const toggleSkipApprovals = (on: boolean) => {
    const { setSkipApprovals } = useAssistant.getState()
    if (!on) return void setSkipApprovals(false)
    Alert.alert(t("settings.security.skipApprovals.confirmTitle"), t("settings.security.skipApprovals.confirmMessage"), [
      { text: t("common.cancel"), style: "cancel" },
      { text: t("settings.security.skipApprovals.confirm"), style: "destructive", onPress: () => void setSkipApprovals(true) },
    ])
  }
  const phoneControl = useAssistant((s) => s.status?.ready ?? false)
  const onPhone = engine !== "unavailable"
  const [languageOpen, setLanguageOpen] = useState(false)
  const { notifications, setNotification, locale, setLocale, themePreset, setThemePreset, appearance, setAppearance } = useSettings()
  const [osGranted, setOsGranted] = useState<boolean | null>(null)
  const [telemetryUpdating, setTelemetryUpdating] = useState(false)

  // Settings is where a user goes to ask "what am I running?". Answer it, and if
  // a newer build exists say so here too — the banner on the sessions list is
  // dismissible, this row is not (AGE-110). Uses the same 24h-throttled check,
  // so opening Settings repeatedly costs no extra requests.
  const [updateAvailable, setUpdateAvailable] = useState<AvailableUpdate | null>(null)
  useEffect(() => {
    let cancelled = false
    checkForUpdate({ ignoreDismissed: true })
      .then((result) => {
        if (!cancelled) setUpdateAvailable(result)
      })
      .catch(() => undefined)
    return () => {
      cancelled = true
    }
  }, [])

  // Telemetry consent: hasTelemetryConsent() returns null (unknown), true, or false.
  // We initialise local state from in-memory value; updates call setTelemetryConsent().
  const [crashReporting, setCrashReporting] = useState<boolean>(hasTelemetryConsent() ?? false)

  const handleCrashReportingToggle = useCallback(
    async (value: boolean) => {
      setTelemetryUpdating(true)
      try {
        await setTelemetryConsent(value)
        setCrashReporting(value)
      } catch {
        setCrashReporting(hasTelemetryConsent() ?? false)
        Alert.alert(t("settings.alerts.privacyNotSavedTitle"), t("settings.alerts.privacyNotSavedMessage"))
      } finally {
        setTelemetryUpdating(false)
      }
    },
    [t],
  )

  // Check OS permission state on first toggle attempt
  const handleToggle = useCallback(
    async (category: Category, enabled: boolean) => {
      if (enabled) {
        const ok = await setupNotifications()
        setOsGranted(ok)
        if (!ok) {
          Alert.alert(t("settings.alerts.notificationsDisabledTitle"), t("settings.alerts.notificationsDisabledMessage"))
          return
        }
      }
      setNotification(category, enabled)
    },
    [setNotification, t],
  )

  useEffect(() => {
    notificationsGranted()
      .then(setOsGranted)
      .catch(() => setOsGranted(false))
  }, [])

  const localeLabels: Record<LocalePreference, string> = {
    system: t("settings.language.system"),
    en: t("settings.language.en"),
    "zh-Hans": t("settings.language.zhHans"),
    ru: t("settings.language.ru"),
    ja: t("settings.language.ja"),
  }

  return (
    <ScrollView style={{ backgroundColor: theme.background }} contentContainerStyle={[styles.content, { paddingBottom: insets.bottom + 32 }]}>
      <Section title={t("settings.sections.assistant")}>
        {onPhone ? (
          <Row icon="hardware-chip-outline" title={t("app.engine")} subtitle={t("settings.assistant.engineHint")} right={<StatusDot state={engine === "ready" ? "ok" : engine === "starting" ? "busy" : engine === "failed" ? "bad" : "off"} />} chevron onPress={() => router.push("/standalone")} testID="settings-engine" />
        ) : null}
        <Row icon="key-outline" title={t("app.providers")} subtitle={t("settings.assistant.providersHint")} chevron onPress={() => router.push("/providers")} testID="settings-providers" />
        {onPhone ? (
          <>
            <Row icon="phone-portrait-outline" title={t("app.phoneAccess")} subtitle={t("settings.assistant.phoneAccessHint")} right={<StatusDot state={adbConnected ? "ok" : "off"} />} chevron onPress={() => router.push("/phone-access")} testID="settings-phone-access" />
            <Row icon="hand-left-outline" title={t("app.phoneControl")} subtitle={t("settings.assistant.phoneControlHint")} right={<StatusDot state={phoneControl ? "ok" : "off"} />} chevron onPress={() => router.push("/phone-control")} testID="settings-phone-control" />
            <Row icon="extension-puzzle-outline" title={t("app.extensions")} subtitle={t("settings.assistant.extensionsHint")} chevron onPress={() => router.push("/extensions")} testID="settings-extensions" />
          </>
        ) : null}
        <Row icon="server-outline" title={t("app.servers")} subtitle={t("settings.assistant.serversHint")} chevron onPress={() => router.push("/connections")} testID="settings-servers" />
      </Section>

      <Section title={t("settings.appearance.title")}>
        <View style={styles.modes}>
          {(["system", "light", "dark"] as const).map((mode) => (
            <Pressable key={mode} onPress={() => void setAppearance(mode)} accessibilityRole="radio" accessibilityState={{ selected: appearance === mode }} style={[styles.mode, appearance === mode && { backgroundColor: theme.surfaceInteractiveWeak, borderColor: theme.interactive }]}>
              <Text style={[styles.modeText, appearance === mode && { color: theme.textStrong, fontWeight: "600" }]}>{t(`settings.appearance.${mode}`)}</Text>
            </Pressable>
          ))}
        </View>
      </Section>

      <Section title={t("settings.sections.appearance")}>
        {PRESET_IDS.map((id) => {
          const preview = getTheme(isDark, id)
          return (
            <Row
              key={id}
              title={PRESET_META[id].name}
              subtitle={PRESET_META[id].blurb}
              selected={themePreset === id}
              onPress={() => void setThemePreset(id)}
              testID={`theme-preset-${id}`}
              right={
                <View style={styles.swatches}>
                  {[preview.background, preview.surfaceInteractiveWeak, preview.interactive].map((color, n) => (
                    <View key={n} style={[styles.swatch, { backgroundColor: color, borderColor: preview.borderWeak }]} />
                  ))}
                </View>
              }
            />
          )
        })}
      </Section>

      <Section title={t("settings.sections.security")}>
        <ToggleRow
          icon="finger-print"
          title={t("settings.security.biometricOpen.label")}
          subtitle={hasBiometrics ? t("settings.security.biometricOpen.descriptionEnabled") : t("settings.security.biometricOpen.descriptionUnavailable")}
          value={settings.requireBiometric}
          onChange={(value) => void updateSettings({ requireBiometric: value })}
          disabled={!hasBiometrics}
        />
        <ToggleRow
          icon="lock-closed-outline"
          title={t("settings.security.biometricSend.label")}
          subtitle={t("settings.security.biometricSend.description")}
          value={settings.requireBiometricForMessages}
          onChange={(value) => void updateSettings({ requireBiometricForMessages: value })}
          disabled={!hasBiometrics || !settings.requireBiometric}
        />
        {onPhone ? (
          <ToggleRow
            icon="flash-outline"
            title={t("settings.security.skipApprovals.label")}
            subtitle={t("settings.security.skipApprovals.description")}
            value={skipApprovals}
            onChange={toggleSkipApprovals}
          />
        ) : null}
        {settings.requireBiometric ? <Row icon="exit-outline" title={t("settings.security.lockNow.label")} subtitle={t("settings.security.lockNow.description")} onPress={lock} /> : null}
      </Section>

      <Section title={t("settings.sections.notifications")} footer={osGranted === false ? t("settings.notifications.disabledNotice") : undefined}>
        {categories.map((category) => {
          const meta = categoryMeta[category]
          return (
            <ToggleRow
              key={category}
              icon={meta.icon as IconName}
              title={t(meta.labelKey)}
              subtitle={t(meta.descriptionKey)}
              value={notifications[category]}
              onChange={(value) => void handleToggle(category, value)}
            />
          )
        })}
      </Section>

      <Section title={t("settings.sections.privacy")}>
        <ToggleRow
          icon="shield-checkmark-outline"
          title={t("settings.privacy.crashReporting.label")}
          subtitle={t("settings.privacy.crashReporting.description")}
          value={crashReporting}
          onChange={(value) => void handleCrashReportingToggle(value)}
          disabled={telemetryUpdating}
        />
        <Row icon="document-text-outline" title={t("settings.privacy.privacyPolicy.label")} chevron onPress={() => void Linking.openURL(PRIVACY_POLICY_URL)} />
      </Section>

      <Section title={t("settings.sections.about")}>
        <Row icon="language-outline" title={t("settings.language.label")} subtitle={localeLabels[locale]} chevron onPress={() => setLanguageOpen(true)} testID="settings-language" />
        <Row
          icon="information-circle-outline"
          title={t("settings.about.version")}
          subtitle={updateAvailable ? `${CURRENT_VERSION} → ${updateAvailable.version}` : CURRENT_VERSION}
          onPress={() => void (updateAvailable ? Linking.openURL(updateAvailable.url) : checkForUpdate({ force: true, ignoreDismissed: true }).then((u) => (u ? setUpdateAvailable(u) : Alert.alert(t("update.none"), CURRENT_VERSION))))}
          chevron={!!updateAvailable}
        />
        <Row icon="book-outline" title={t("settings.about.docs.label")} subtitle={t("settings.about.docs.description")} chevron onPress={() => void Linking.openURL("https://opencode.ai/docs")} />
      </Section>

      <BottomCard visible={languageOpen} onClose={() => setLanguageOpen(false)} title={t("settings.language.title")}>
        {(Object.keys(localeLabels) as LocalePreference[]).map((id) => (
          <Row
            key={id}
            title={localeLabels[id]}
            selected={locale === id}
            onPress={() => {
              void setLocale(id)
              setLanguageOpen(false)
            }}
          />
        ))}
      </BottomCard>
    </ScrollView>
  )
}

const createStyles = (t: Theme) => StyleSheet.create({
  content: { padding: 16, gap: 22 },
  modes: { flexDirection: "row", gap: 8, padding: 10 },
  mode: { flex: 1, minHeight: 44, borderRadius: 12, borderWidth: 1, borderColor: "transparent", alignItems: "center", justifyContent: "center" },
  modeText: { fontSize: 15, color: t.textBase },
  swatches: { flexDirection: "row" },
  swatch: { width: 20, height: 20, borderRadius: 10, borderWidth: 1, marginLeft: -6 },
})
