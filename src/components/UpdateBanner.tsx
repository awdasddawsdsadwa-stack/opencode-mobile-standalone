import type { Theme } from "../lib/theme"
import { useTheme } from "../stores/theme"
/**
 * "A newer version exists" — the only way a sideloaded install ever learns that.
 *
 * Deliberately not a modal: a modal on launch is the fastest way to get an app
 * uninstalled, and this must be safe to ship to the whole install base. It is a
 * single dismissible strip above the session list, with a "Not now" that sticks
 * for that version (see update-check-policy.ts).
 *
 * Renders nothing at all when there is no update, when the check failed, on
 * iOS, or once dismissed — so the common case costs one hook and no pixels.
 */

import { useEffect, useMemo } from "react"
import { View, Text, TouchableOpacity, StyleSheet } from "react-native"
import { Ionicons } from "@expo/vector-icons"
import { useTranslation } from "react-i18next"
import { CURRENT_VERSION } from "../lib/update-check"
import { updateText } from "../lib/update-text"
import { useUpdate } from "../stores/update"

export function UpdateBanner() {
  const theme = useTheme()
  const styles = useMemo(() => createStyles(theme), [theme])
  const { t } = useTranslation()
  const update = useUpdate()

  useEffect(() => {
    void useUpdate.getState().check()
  }, [])

  if (!update.available || update.hidden) return null
  const text = updateText(update, CURRENT_VERSION)

  return (
    <View style={styles.banner} testID="update-banner" accessibilityLiveRegion="polite">
      <Ionicons name={update.phase === "failed" ? "alert-circle" : "arrow-up-circle"} size={20} color={theme.interactive} />
      <View style={styles.text}>
        <Text style={styles.title}>{t(text.title, text.values)}</Text>
        <Text style={styles.body} numberOfLines={2}>
          {t(text.body, text.values)}
        </Text>
        {update.phase === "downloading" ? (
          <View style={styles.track}>
            <View style={[styles.bar, { width: `${text.values.percent as number}%` }]} />
          </View>
        ) : null}
      </View>
      {text.action ? (
        <TouchableOpacity onPress={update.start} accessibilityRole="button" testID="update-banner-open" hitSlop={8}>
          <Text style={styles.action}>{t(text.action)}</Text>
        </TouchableOpacity>
      ) : null}
      <TouchableOpacity onPress={update.dismiss} accessibilityRole="button" accessibilityLabel={t("update.dismiss")} testID="update-banner-dismiss" hitSlop={8}>
        <Ionicons name="close" size={18} color={theme.textWeak} />
      </TouchableOpacity>
    </View>
  )
}

const createStyles = (t: Theme) => StyleSheet.create({
banner: {
    flexDirection: "row",
    alignItems: "center",
    gap: 10,
    paddingHorizontal: 16,
    paddingVertical: 10,
    backgroundColor: t.surfaceInteractiveWeak,
  },
text: {
    flex: 1,
  },
title: {
    fontSize: 14,
    fontWeight: "600",
    color: t.interactive,
  },
track: {
    height: 4,
    borderRadius: 2,
    marginTop: 6,
    overflow: "hidden",
    backgroundColor: t.borderWeaker,
  },
bar: {
    height: 4,
    borderRadius: 2,
    backgroundColor: t.interactive,
  },
body: {
    fontSize: 12,
    color: t.textBase,
  },
action: {
    fontSize: 14,
    fontWeight: "600",
    color: t.interactive,
  },
})
