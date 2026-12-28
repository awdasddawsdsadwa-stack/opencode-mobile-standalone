import { useMemo } from "react"
import type { Theme } from "../../lib/theme"
import { useTheme } from "../../stores/theme"
import { View, Text, TouchableOpacity, StyleSheet } from "react-native"
import { Ionicons } from "@expo/vector-icons"
import { useTranslation } from "react-i18next"

interface Props {
  permission: { id: string; permission: string; patterns: string[] }
  isDark: boolean
  onReply: (reply: "once" | "always" | "reject") => void
}

export function PermissionPrompt({ permission, isDark, onReply }: Props) {
  const theme = useTheme()
  const s = useMemo(() => createStyles(theme), [theme])
  const { t } = useTranslation()
  return (
    <View style={[s.card, ]}>
      <View style={s.header}>
        <Ionicons name="shield-outline" size={18} color={theme.warning} />
        <Text style={[s.title]}>{t("chat.permissionPrompt.title")}</Text>
      </View>
      <Text style={[s.type, ]}>
        {permission.permission}: {permission.patterns.join(", ")}
      </Text>
      <View style={s.actions}>
        <TouchableOpacity style={[s.btn, s.deny]} onPress={() => onReply("reject")}>
          <Text style={s.denyText}>{t("chat.permissionPrompt.deny")}</Text>
        </TouchableOpacity>
        <TouchableOpacity style={[s.btn, s.always, ]} onPress={() => onReply("always")}>
          <Text style={[s.alwaysText]}>{t("chat.permissionPrompt.always")}</Text>
        </TouchableOpacity>
        <TouchableOpacity style={[s.btn, s.allow, ]} onPress={() => onReply("once")}>
          <Text style={[s.allowText, ]}>{t("chat.permissionPrompt.allow")}</Text>
        </TouchableOpacity>
      </View>
    </View>
  )
}

const createStyles = (t: Theme) => StyleSheet.create({
card: {
    marginHorizontal: 12,
    marginBottom: 8,
    padding: 16,
    backgroundColor: t.surfaceRaised,
    borderRadius: 22,
    borderWidth: 1,
    borderColor: t.warning,
  },
header: { flexDirection: "row", alignItems: "center", gap: 8, marginBottom: 8 },
title: { fontSize: 16, fontWeight: "600", color: t.textStrong },
type: { fontSize: 14, lineHeight: 20, color: t.textBase, marginBottom: 14 },
actions: { flexDirection: "row", gap: 8 },
btn: { flex: 1, minHeight: 44, borderRadius: 14, alignItems: "center", justifyContent: "center" },
deny: { backgroundColor: t.surfaceCritical },
denyText: { color: t.error, fontWeight: "600", fontSize: 14 },
always: { backgroundColor: t.borderWeaker },
alwaysText: { color: t.textStrong, fontWeight: "600", fontSize: 14 },
allow: { backgroundColor: t.buttonPrimary },
allowText: { color: t.buttonPrimaryText, fontWeight: "600", fontSize: 14 },
})
