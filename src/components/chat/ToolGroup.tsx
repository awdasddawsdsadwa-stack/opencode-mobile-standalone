import { useMemo, useState } from "react"
import { ActivityIndicator, Pressable, StyleSheet, Text, View } from "react-native"
import { Ionicons } from "@expo/vector-icons"
import { useTranslation } from "react-i18next"
import type { Theme } from "../../lib/theme"
import type { Part } from "../../lib/sdk"
import { toolCounts, toolImages, toolInfo } from "../../lib/tool-summary"
import { useTheme } from "../../stores/theme"
import { ToolCallCard, ToolImage, TOOL_KIND_ICONS } from "./ToolCallCard"

/**
 * A run of tool calls as one quiet line: what is happening while it runs,
 * a summary once it is done. Tap for the individual calls.
 */
export function ToolGroup({ tools, isDark }: { tools: Part[]; isDark: boolean }) {
  const theme = useTheme()
  const s = useMemo(() => createStyles(theme), [theme])
  const { t } = useTranslation()
  const [open, setOpen] = useState(false)

  const infos = tools.map(toolInfo)
  const running = infos.filter((i) => i.status === "running" || i.status === "pending")
  const failed = infos.filter((i) => i.status === "error").length
  const current = running[running.length - 1]
  const counts = toolCounts(tools)
  const phrase = (kind: string, n: number) => t(`chat.tools.${kind}${n === 1 ? "One" : "Many"}`, { n })

  let label: string
  let target = ""
  const single = current ?? (tools.length === 1 ? infos[0] : undefined)
  if (single) {
    label = phrase(single.kind, 1)
    target = single.target
  } else {
    const list = counts.map(({ kind, count }) => phrase(kind, count)).join(", ")
    label = list.charAt(0) + list.slice(1).toLowerCase()
  }
  const icon = TOOL_KIND_ICONS[(current ?? infos[0]).kind]
  // Screenshots are the point of the call, so they show without opening anything.
  const images = tools.flatMap(toolImages)

  return (
    <View style={s.group}>
      <Pressable
        onPress={() => setOpen((v) => !v)}
        accessibilityRole="button"
        accessibilityState={{ expanded: open, busy: !!current }}
        testID="tool-group"
        hitSlop={4}
        style={({ pressed }) => [s.header, pressed && s.pressed]}
      >
        {current ? <ActivityIndicator size="small" color={theme.interactive} /> : <Ionicons name={icon} size={17} color={theme.textWeak} />}
        <Text style={s.label} numberOfLines={1}>
          {label}
          {target ? <Text style={s.target}>{`  ${target}`}</Text> : null}
        </Text>
        {failed > 0 ? <Text style={s.failed}>{t(`chat.tools.failed${failed === 1 ? "One" : "Many"}`, { n: failed })}</Text> : null}
        <Ionicons name={open ? "chevron-down" : "chevron-forward"} size={15} color={theme.textWeak} />
      </Pressable>
      {open ? (
        <View style={s.list}>
          {tools.map((tool) => (
            <ToolCallCard key={tool.id} tool={tool} isDark={isDark} defaultExpanded={tools.length === 1} />
          ))}
        </View>
      ) : (
        images.map((uri, i) => <ToolImage key={i} uri={uri} />)
      )}
    </View>
  )
}

const createStyles = (t: Theme) =>
  StyleSheet.create({
    group: { marginVertical: 4 },
    header: { flexDirection: "row", alignItems: "center", gap: 10, minHeight: 36 },
    pressed: { opacity: 0.6 },
    label: { flexShrink: 1, fontSize: 14, color: t.textBase },
    target: { color: t.textWeak },
    failed: { fontSize: 13, color: t.error },
    list: { gap: 8, paddingTop: 4, paddingBottom: 4 },
  })
