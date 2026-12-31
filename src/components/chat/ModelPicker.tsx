import type { Theme } from "../../lib/theme"
import { useTheme } from "../../stores/theme"
import { useState, useCallback, useMemo, useRef } from "react"
import { Keyboard, View, Text, TouchableOpacity, StyleSheet } from "react-native"
import { Ionicons } from "@expo/vector-icons"
import BottomSheet, { BottomSheetSectionList, BottomSheetTextInput } from "@gorhom/bottom-sheet"
import { SheetBackdrop } from "./SheetBackdrop"
import { useSheetClose } from "./useSheetClose"
import { useTranslation } from "react-i18next"

interface ModelItem {
  providerID: string
  providerName: string
  modelID: string
  modelName: string
  note?: string
}

interface Provider {
  id: string
  name: string
  models: Array<{ id: string; name: string; tool_call?: boolean }>
}

interface Props {
  providers: Provider[]
  selected: { providerID: string; modelID: string } | null
  onSelect: (providerID: string, modelID: string) => void
  onOpen?: () => void
  sheetRef: React.RefObject<BottomSheet | null>
}

export function ModelPicker({ providers, selected, onSelect, onOpen, sheetRef }: Props) {
  const theme = useTheme()
  const s = useMemo(() => createStyles(theme), [theme])
  const { t } = useTranslation()
  const [search, setSearch] = useState("")

  const sections = useMemo(() => {
    const list = Array.isArray(providers) ? providers : []
    const q = search.toLowerCase()
    const result = list
      .map((p) => {
        const models = (p.models || [])
          .filter(
            (m) =>
              !q ||
              m.id.toLowerCase().includes(q) ||
              m.name.toLowerCase().includes(q) ||
              p.name.toLowerCase().includes(q),
          )
          .map((m) => ({
            providerID: p.id,
            providerName: p.name || p.id,
            modelID: m.id,
            modelName: m.name || m.id,
            // Most models can, so only the user's own say so.
            note: m.tool_call === false ? t("chat.modelPicker.chatOnly") : p.id === "pc-ollama" ? t("chat.modelPicker.canUseTools") : undefined,
          }))
        // Sort selected model to top within its group
        if (selected) {
          models.sort((a, b) => {
            const aActive = a.providerID === selected.providerID && a.modelID === selected.modelID
            const bActive = b.providerID === selected.providerID && b.modelID === selected.modelID
            return aActive === bActive ? 0 : aActive ? -1 : 1
          })
        }
        return { title: p.name || p.id, data: models }
      })
      .filter((s) => s.data.length > 0)
    // Sort the section containing the selected model to the top
    if (selected) {
      result.sort((a, b) => {
        const aHas = a.data.some((m) => m.providerID === selected.providerID && m.modelID === selected.modelID)
        const bHas = b.data.some((m) => m.providerID === selected.providerID && m.modelID === selected.modelID)
        return aHas === bHas ? 0 : aHas ? -1 : 1
      })
    }
    return result
  }, [providers, search, selected, t])

  const { sheetKey, close } = useSheetClose(sheetRef)
  const handleSelect = useCallback(
    (providerID: string, modelID: string) => {
      onSelect(providerID, modelID)
      setSearch("")
      close()
    },
    [onSelect, close],
  )

  return (
    <BottomSheet
      key={sheetKey}
      ref={sheetRef}
      index={-1}
      snapPoints={["60%", "90%"]}
      // See DirectoryBrowserSheet.tsx for why this is required alongside
      // static snapPoints (issue #104): without it the sheet can never open.
      enableDynamicSizing={false}
      enablePanDownToClose
      keyboardBehavior="interactive"
      keyboardBlurBehavior="restore"
      android_keyboardInputMode="adjustResize"
      backgroundStyle={s.sheet}
      handleIndicatorStyle={{ backgroundColor: theme.textWeaker }}
      backdropComponent={SheetBackdrop}
      onChange={(idx) => {
        if (idx === 0) onOpen?.()
        if (idx !== -1) return
        setSearch("")
        // Closed by a tap beside it, with the keyboard still up.
        if (Keyboard.isVisible()) close()
      }}
    >
      <View style={s.header}>
        <Text style={[s.title]}>{t("chat.modelPicker.title")}</Text>
        <BottomSheetTextInput
          style={[s.search, ]}
          placeholder={t("chat.modelPicker.searchPlaceholder")}
          placeholderTextColor={theme.textWeak}
          value={search}
          onChangeText={setSearch}
          autoCorrect={false}
          autoCapitalize="none"
        />
      </View>
      <BottomSheetSectionList
        sections={sections}
        keyExtractor={(item: ModelItem) => `${item.providerID}/${item.modelID}`}
        renderSectionHeader={({ section }: { section: { title: string } }) => (
          <View style={[s.sectionHeader, ]}>
            <Text style={[s.sectionTitle, ]}>{section.title}</Text>
          </View>
        )}
        renderItem={({ item }: { item: ModelItem }) => {
          const active = selected?.providerID === item.providerID && selected?.modelID === item.modelID
          return (
            <TouchableOpacity
              style={[s.row, active && s.rowSelected]}
              onPress={() => handleSelect(item.providerID, item.modelID)}
              testID={`model-option-${item.providerID}-${item.modelID}`}
            >
              <View style={s.rowText}>
                <Text style={[s.rowName]} numberOfLines={1}>
                  {item.modelName || item.modelID}
                </Text>
                {item.note ? <Text style={s.rowProvider}>{item.note}</Text> : null}
              </View>
              {active && <Ionicons name="checkmark-circle" size={20} color={theme.interactive} />}
            </TouchableOpacity>
          )
        }}
        contentContainerStyle={s.content}
        stickySectionHeadersEnabled
        // Else the first tap after a search only closes the keyboard, and nothing is picked.
        keyboardShouldPersistTaps="handled"
      />
    </BottomSheet>
  )
}

const createStyles = (t: Theme) => StyleSheet.create({
sheet: { backgroundColor: t.surfaceRaised, borderRadius: 26 },
header: { paddingHorizontal: 16, paddingBottom: 12, gap: 10 },
title: { fontSize: 18, fontWeight: "700", color: t.textStrong },
search: {
    backgroundColor: t.borderWeaker,
    borderRadius: 22,
    paddingHorizontal: 20,
    paddingVertical: 10,
    fontSize: 15,
    color: t.textStrong,
  },
content: { paddingBottom: 40 },
sectionHeader: {
    backgroundColor: t.surfaceRaised,
    paddingHorizontal: 20,
    paddingTop: 14,
    paddingBottom: 6,
  },
sectionTitle: {
    fontSize: 13,
    fontWeight: "600",
    color: t.textWeak,
  },
row: {
    flexDirection: "row",
    alignItems: "center",
    paddingHorizontal: 20,
    paddingVertical: 12,
  },
rowSelected: { backgroundColor: t.surfaceInteractiveWeak },
rowText: { flex: 1 },
rowName: { fontSize: 15, fontWeight: "500", color: t.textStrong },
rowProvider: { fontSize: 12, color: t.textWeak, marginTop: 1 },
})
