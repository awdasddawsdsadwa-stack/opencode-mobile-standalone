import { create } from "zustand"
import * as SecureStore from "expo-secure-store"
import { Appearance as SystemAppearance } from "react-native"
import { type Category, defaultPreferences } from "../lib/notifications"
import { clampPageSize, mergeStoredSettings, enableFinishedAlerts, ALERTS_VERSION } from "../lib/settings-merge"
import { setAppLocale } from "../lib/i18n/config"
import type { LocalePreference } from "../lib/i18n/locale-resolve"
import { DEFAULT_PRESET, isPresetId, type PresetId } from "../lib/theme"
import { useThemePreset } from "./theme-preset"

const SETTINGS_KEY = "opencode_settings"

export type Appearance = "system" | "light" | "dark"
export interface ModelChoice {
  providerID: string
  modelID: string
}

interface Settings {
  pageSize: number
  notifications: Record<Category, boolean>
  locale: LocalePreference
  themePreset: PresetId
  appearance: Appearance
  lastModel: ModelChoice | null
  alertsVersion: number
}

const DEFAULTS: Settings = {
  pageSize: 25,
  notifications: { ...defaultPreferences },
  locale: "system",
  themePreset: DEFAULT_PRESET,
  appearance: "system",
  lastModel: null,
  alertsVersion: ALERTS_VERSION,
}

interface SettingsState extends Settings {
  loaded: boolean
  load: () => Promise<void>
  setPageSize: (size: number) => Promise<void>
  setNotification: (category: Category, enabled: boolean) => Promise<void>
  setLocale: (locale: LocalePreference) => Promise<void>
  setThemePreset: (preset: PresetId) => Promise<void>
  setAppearance: (appearance: Appearance) => Promise<void>
  setLastModel: (model: ModelChoice) => Promise<void>
}

function snapshot(get: () => SettingsState): Settings {
  return {
    pageSize: get().pageSize,
    notifications: get().notifications,
    locale: get().locale,
    themePreset: get().themePreset,
    appearance: get().appearance,
    lastModel: get().lastModel,
    alertsVersion: get().alertsVersion,
  }
}

function applyAppearance(appearance: Appearance) {
  // null hands the choice back to the system.
  SystemAppearance.setColorScheme?.(appearance === "system" ? null : appearance)
}

async function persist(settings: Settings) {
  await SecureStore.setItemAsync(SETTINGS_KEY, JSON.stringify(settings))
}

export const useSettings = create<SettingsState>((set, get) => ({
  ...DEFAULTS,
  loaded: false,

  load: async () => {
    let parsed: Partial<Settings> | null = null
    try {
      const raw = await SecureStore.getItemAsync(SETTINGS_KEY)
      if (raw) parsed = JSON.parse(raw) as Partial<Settings>
    } catch {
      // Unreadable settings must not stop the app from starting.
    }
    if (parsed) {
      // Merge stored settings with defaults so new fields/categories get their default
      const merged = enableFinishedAlerts(mergeStoredSettings(DEFAULTS, parsed), parsed.alertsVersion)
      if (!isPresetId(merged.themePreset)) merged.themePreset = DEFAULT_PRESET
      useThemePreset.getState().setPresetId(merged.themePreset)
      applyAppearance(merged.appearance)
      set({ ...merged, loaded: true })
      setAppLocale(merged.locale)
      return
    }
    set({ loaded: true })
  },

  setPageSize: async (size) => {
    const clamped = clampPageSize(size)
    set({ pageSize: clamped })
    await persist({ ...snapshot(get), pageSize: clamped })
  },

  setNotification: async (category, enabled) => {
    const notifications = { ...get().notifications, [category]: enabled }
    set({ notifications })
    await persist({ ...snapshot(get), notifications })
  },

  setLocale: async (locale) => {
    set({ locale })
    setAppLocale(locale) // applies immediately
    await persist({ ...snapshot(get), locale })
  },

  setThemePreset: async (themePreset) => {
    if (!isPresetId(themePreset)) return
    set({ themePreset })
    useThemePreset.getState().setPresetId(themePreset)
    await persist({ ...snapshot(get), themePreset })
  },

  setAppearance: async (appearance) => {
    set({ appearance })
    applyAppearance(appearance)
    await persist({ ...snapshot(get), appearance })
  },

  setLastModel: async (lastModel) => {
    set({ lastModel })
    await persist({ ...snapshot(get), lastModel })
  },
}))
