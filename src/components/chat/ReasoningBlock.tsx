import type { Theme } from "../../lib/theme"
import { useTheme } from "../../stores/theme"
import { useMemo, useState } from "react"
import { View, Text, TouchableOpacity, StyleSheet } from "react-native"
import { Ionicons } from "@expo/vector-icons"
import { useTranslation } from "react-i18next"

interface Props {
  text: string
  isDark: boolean
}

export function ReasoningBlock({ text, isDark }: Props) {
  const theme = useTheme()
  const s = useMemo(() => createStyles(theme), [theme])
  const { t } = useTranslation()
  const [expanded, setExpanded] = useState(false)

  return (
    <TouchableOpacity
      style={[s.block, ]}
      onPress={() => setExpanded(!expanded)}
      activeOpacity={0.7}
    >
      <View style={s.header}>
        <Ionicons name="bulb-outline" size={17} color={theme.textWeak} />
        <Text style={[s.label, ]}>{t("chat.reasoningBlock.label")}</Text>
        <Ionicons name={expanded ? "chevron-down" : "chevron-forward"} size={15} color={theme.textWeak} />
      </View>
      {expanded && (
        <Text style={[s.text, ]} selectable>
          {text}
        </Text>
      )}
    </TouchableOpacity>
  )
}

const createStyles = (t: Theme) => StyleSheet.create({
block: { marginVertical: 4 },
header: { flexDirection: "row", alignItems: "center", gap: 10, minHeight: 36 },
label: { fontSize: 14, color: t.textBase },
text: {
    fontSize: 14,
    lineHeight: 21,
    color: t.textWeak,
    paddingLeft: 14,
    borderLeftWidth: 2,
    borderLeftColor: t.borderWeak,
    marginBottom: 8,
  },
})
