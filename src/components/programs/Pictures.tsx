import { useEffect, useMemo, useState } from "react"
import { FlatList, Image, Modal, Pressable, StyleSheet, Text, View } from "react-native"
import { useSafeAreaInsets } from "react-native-safe-area-context"
import { useTranslation } from "react-i18next"
import StandaloneRuntime, { type CodexPicture } from "../../../modules/standalone-runtime"
import type { Theme } from "../../lib/theme"
import { useTheme } from "../../stores/theme"
import { Button, IconButton, Notice } from "../ui"

/** The pictures Codex made. Its terminal can only say that there is one. */
export function Pictures({ onClose }: { onClose: () => void }) {
  const theme = useTheme()
  const styles = useMemo(() => createStyles(theme), [theme])
  const insets = useSafeAreaInsets()
  const { t } = useTranslation()
  const [all, setAll] = useState<CodexPicture[] | null>(null)
  const [open, setOpen] = useState<CodexPicture | null>(null)
  const [result, setResult] = useState<{ ok: boolean; text: string } | null>(null)

  useEffect(() => {
    // One made while this is open shows up too.
    const load = () => void StandaloneRuntime?.codexPictures().then(setAll, () => setAll((now) => now ?? []))
    load()
    const timer = setInterval(load, 4000)
    return () => clearInterval(timer)
  }, [])

  const show = (picture: CodexPicture | null) => {
    setResult(null)
    setOpen(picture)
  }
  const save = async (picture: CodexPicture) => {
    try {
      await StandaloneRuntime?.saveCodexPicture(picture.path)
      setResult({ ok: true, text: t("codex.saved") })
    } catch (e) {
      setResult({ ok: false, text: e instanceof Error ? e.message : String(e) })
    }
  }

  return (
    <Modal visible animationType="slide" onRequestClose={() => (open ? show(null) : onClose())}>
      <View style={[styles.page, { paddingTop: insets.top, paddingBottom: insets.bottom }]}>
        <View style={styles.top}>
          <IconButton icon={open ? "arrow-back" : "close"} label={open ? t("common.close") : t("common.close")} onPress={() => (open ? show(null) : onClose())} testID="pictures-back" />
          <Text style={styles.title}>{t("codex.pictures")}</Text>
        </View>
        {open ? (
          <>
            <Image source={{ uri: `file://${open.path}` }} style={styles.big} resizeMode="contain" accessibilityLabel={t("codex.picture")} />
            <View style={styles.bottom}>
              {result ? <Notice kind={result.ok ? "success" : "error"}>{result.text}</Notice> : null}
              <Button kind="primary" icon="download-outline" title={t("codex.save")} onPress={() => void save(open)} testID="picture-save" />
            </View>
          </>
        ) : (
          <FlatList
            data={all ?? []}
            numColumns={2}
            keyExtractor={(p) => p.path}
            contentContainerStyle={styles.grid}
            columnWrapperStyle={styles.pair}
            renderItem={({ item }) => (
              <Pressable onPress={() => show(item)} accessibilityRole="imagebutton" accessibilityLabel={t("codex.picture")} style={styles.cell}>
                <Image source={{ uri: `file://${item.path}` }} style={styles.small} resizeMode="cover" resizeMethod="resize" />
              </Pressable>
            )}
            ListEmptyComponent={all ? <Text style={styles.empty}>{t("codex.noPictures")}</Text> : null}
          />
        )}
      </View>
    </Modal>
  )
}

const createStyles = (t: Theme) =>
  StyleSheet.create({
    page: { flex: 1, backgroundColor: t.background },
    top: { flexDirection: "row", alignItems: "center", gap: 8, paddingHorizontal: 8, minHeight: 52 },
    title: { fontSize: 18, fontWeight: "600", color: t.textStrong },
    grid: { padding: 12, gap: 12 },
    pair: { gap: 12 },
    cell: { flex: 1, maxWidth: "50%", aspectRatio: 1, borderRadius: 14, overflow: "hidden", backgroundColor: t.surfaceRaised },
    small: { width: "100%", height: "100%" },
    big: { flex: 1 },
    bottom: { padding: 16, gap: 12 },
    empty: { padding: 24, fontSize: 15, lineHeight: 22, textAlign: "center", color: t.textWeak },
  })
