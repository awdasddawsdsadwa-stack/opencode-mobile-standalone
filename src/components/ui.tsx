import { useMemo, type ReactNode } from "react"
import {
  ActivityIndicator,
  Modal,
  Pressable,
  StyleSheet,
  Switch,
  Text,
  TextInput,
  View,
  type TextInputProps,
} from "react-native"
import { Ionicons } from "@expo/vector-icons"
import { useSafeAreaInsets } from "react-native-safe-area-context"
import type { Theme } from "../lib/theme"
import { useTheme } from "../stores/theme"

// Shared building blocks for the app's own screens. One place for spacing,
// touch targets (44pt) and pressed states.
export type IconName = keyof typeof Ionicons.glyphMap

function useStyles() {
  const theme = useTheme()
  return { theme, s: useMemo(() => createStyles(theme), [theme]) }
}

export function IconButton({
  icon,
  label,
  onPress,
  size = 22,
  color,
  filled,
  disabled,
  testID,
}: {
  icon: IconName
  /** Read aloud by TalkBack; icons alone say nothing. */
  label: string
  onPress: () => void
  size?: number
  color?: string
  filled?: boolean
  disabled?: boolean
  testID?: string
}) {
  const { theme, s } = useStyles()
  return (
    <Pressable
      onPress={onPress}
      disabled={disabled}
      accessibilityRole="button"
      accessibilityLabel={label}
      accessibilityState={{ disabled: !!disabled }}
      testID={testID}
      hitSlop={6}
      style={({ pressed }) => [
        s.iconButton,
        filled && { backgroundColor: theme.buttonPrimary },
        pressed && s.pressed,
        disabled && s.disabled,
      ]}
    >
      <Ionicons name={icon} size={size} color={color ?? (filled ? theme.buttonPrimaryText : theme.textBase)} />
    </Pressable>
  )
}

export function Button({
  title,
  onPress,
  kind = "secondary",
  icon,
  busy,
  disabled,
  testID,
}: {
  title: string
  onPress: () => void
  kind?: "primary" | "secondary" | "danger"
  icon?: IconName
  busy?: boolean
  disabled?: boolean
  testID?: string
}) {
  const { theme, s } = useStyles()
  const color = kind === "primary" ? theme.buttonPrimaryText : kind === "danger" ? theme.error : theme.textStrong
  return (
    <Pressable
      onPress={onPress}
      disabled={disabled || busy}
      accessibilityRole="button"
      accessibilityState={{ disabled: !!(disabled || busy), busy: !!busy }}
      testID={testID}
      style={({ pressed }) => [
        s.button,
        kind === "primary" ? { backgroundColor: theme.buttonPrimary } : s.buttonOutline,
        pressed && s.pressed,
        disabled && s.disabled,
      ]}
    >
      {busy ? <ActivityIndicator size="small" color={color} /> : icon ? <Ionicons name={icon} size={17} color={color} /> : null}
      <Text style={[s.buttonText, { color }]}>{title}</Text>
    </Pressable>
  )
}

export function Section({ title, footer, children }: { title?: string; footer?: string; children: ReactNode }) {
  const { s } = useStyles()
  return (
    <View style={s.section}>
      {title ? (
        <Text style={s.sectionTitle} accessibilityRole="header">
          {title}
        </Text>
      ) : null}
      <View style={s.card}>{children}</View>
      {footer ? <Text style={s.footer}>{footer}</Text> : null}
    </View>
  )
}

export function Row({
  icon,
  title,
  subtitle,
  right,
  onPress,
  onLongPress,
  chevron,
  selected,
  destructive,
  testID,
}: {
  icon?: IconName
  title: string
  subtitle?: string
  right?: ReactNode
  onPress?: () => void
  onLongPress?: () => void
  chevron?: boolean
  selected?: boolean
  destructive?: boolean
  testID?: string
}) {
  const { theme, s } = useStyles()
  const body = (
    <>
      {icon ? <Ionicons name={icon} size={20} color={destructive ? theme.error : selected ? theme.interactive : theme.textBase} /> : null}
      <View style={s.rowText}>
        <Text style={[s.rowTitle, destructive && { color: theme.error }]}>{title}</Text>
        {subtitle ? <Text style={s.rowSubtitle}>{subtitle}</Text> : null}
      </View>
      {right}
      {selected ? <Ionicons name="checkmark" size={20} color={theme.interactive} /> : null}
      {chevron ? <Ionicons name="chevron-forward" size={18} color={theme.textWeak} /> : null}
    </>
  )
  if (!onPress && !onLongPress) {
    return (
      <View style={s.row} testID={testID}>
        {body}
      </View>
    )
  }
  return (
    <Pressable
      onPress={onPress}
      onLongPress={onLongPress}
      accessibilityRole="button"
      accessibilityState={selected === undefined ? undefined : { selected }}
      testID={testID}
      android_ripple={{ color: theme.borderWeak }}
      style={({ pressed }) => [s.row, pressed && { backgroundColor: theme.surfaceInteractiveWeak }]}
    >
      {body}
    </Pressable>
  )
}

export function ToggleRow({
  icon,
  title,
  subtitle,
  value,
  onChange,
  disabled,
}: {
  icon?: IconName
  title: string
  subtitle?: string
  value: boolean
  onChange: (value: boolean) => void
  disabled?: boolean
}) {
  const { theme } = useStyles()
  return (
    <Row
      icon={icon}
      title={title}
      subtitle={subtitle}
      right={
        <Switch
          value={value}
          onValueChange={onChange}
          disabled={disabled}
          accessibilityLabel={title}
          thumbColor="#FFFFFF"
          trackColor={{ false: theme.textWeaker, true: theme.interactive }}
        />
      }
    />
  )
}

export function Field({ label, style, ...props }: TextInputProps & { label?: string }) {
  const { theme, s } = useStyles()
  return (
    <View style={s.field}>
      {label ? <Text style={s.fieldLabel}>{label}</Text> : null}
      <TextInput
        placeholderTextColor={theme.textWeak}
        autoCapitalize="none"
        autoCorrect={false}
        accessibilityLabel={label ?? props.placeholder}
        {...props}
        style={[s.input, props.multiline && s.inputMultiline, style]}
      />
    </View>
  )
}

export function Notice({ kind, children }: { kind: "error" | "info" | "success"; children: ReactNode }) {
  const { theme, s } = useStyles()
  const colors = {
    error: [theme.surfaceCritical, theme.error, "alert-circle-outline"],
    success: [theme.surfaceSuccess, theme.success, "checkmark-circle-outline"],
    info: [theme.surfaceInteractiveWeak, theme.textBase, "information-circle-outline"],
  } as const
  const [background, color, icon] = colors[kind]
  return (
    <View style={[s.notice, { backgroundColor: background }]} accessibilityLiveRegion="polite">
      <Ionicons name={icon} size={18} color={color} />
      <Text style={[s.noticeText, { color: kind === "info" ? theme.textStrong : color }]}>{children}</Text>
    </View>
  )
}

export function StatusDot({ state }: { state: "ok" | "busy" | "bad" | "off" }) {
  const { theme } = useStyles()
  const color = { ok: theme.success, busy: theme.warning, bad: theme.error, off: theme.textWeaker }[state]
  return <View style={{ width: 8, height: 8, borderRadius: 4, backgroundColor: color }} />
}

/** Card that slides up from the bottom, for short menus and small forms. */
export function BottomCard({
  visible,
  onClose,
  title,
  children,
}: {
  visible: boolean
  onClose: () => void
  title?: string
  children: ReactNode
}) {
  const { s } = useStyles()
  const insets = useSafeAreaInsets()
  return (
    <Modal visible={visible} transparent animationType="slide" onRequestClose={onClose} statusBarTranslucent>
      <View style={s.overlay}>
        <Pressable style={StyleSheet.absoluteFill} onPress={onClose} accessibilityLabel="Close" />
        <View style={[s.bottomCard, { paddingBottom: Math.max(16, insets.bottom + 8) }]} accessibilityViewIsModal>
          <View style={s.handle} />
          {title ? (
            <Text style={s.bottomTitle} accessibilityRole="header">
              {title}
            </Text>
          ) : null}
          {children}
        </View>
      </View>
    </Modal>
  )
}

const createStyles = (t: Theme) =>
  StyleSheet.create({
    pressed: { opacity: 0.6 },
    disabled: { opacity: 0.4 },
    iconButton: { width: 40, height: 40, borderRadius: 20, alignItems: "center", justifyContent: "center" },
    button: {
      minHeight: 44,
      paddingHorizontal: 18,
      borderRadius: 14,
      flexDirection: "row",
      alignItems: "center",
      justifyContent: "center",
      gap: 8,
    },
    buttonOutline: { borderWidth: 1, borderColor: t.borderWeak, backgroundColor: t.surfaceRaised },
    buttonText: { fontSize: 15, fontWeight: "600" },
    section: { gap: 8 },
    sectionTitle: { fontSize: 14, fontWeight: "600", color: t.textBase, marginLeft: 4 },
    card: { backgroundColor: t.surfaceRaised, borderRadius: 18, borderWidth: 1, borderColor: t.borderWeaker, overflow: "hidden" },
    footer: { fontSize: 13, lineHeight: 18, color: t.textWeak, marginHorizontal: 4 },
    row: { minHeight: 52, flexDirection: "row", alignItems: "center", gap: 14, paddingHorizontal: 16, paddingVertical: 11 },
    rowText: { flex: 1, gap: 2 },
    rowTitle: { fontSize: 16, color: t.textStrong },
    rowSubtitle: { fontSize: 13, lineHeight: 18, color: t.textWeak },
    field: { gap: 6 },
    fieldLabel: { fontSize: 13, fontWeight: "600", color: t.textBase },
    input: {
      minHeight: 46,
      borderRadius: 12,
      borderWidth: 1,
      borderColor: t.borderWeak,
      backgroundColor: t.background,
      paddingHorizontal: 14,
      paddingVertical: 10,
      fontSize: 15,
      color: t.textStrong,
    },
    inputMultiline: { minHeight: 96, textAlignVertical: "top" },
    notice: { flexDirection: "row", gap: 10, padding: 12, borderRadius: 14 },
    noticeText: { flex: 1, fontSize: 14, lineHeight: 20 },
    overlay: { flex: 1, justifyContent: "flex-end", backgroundColor: "rgba(0,0,0,0.45)" },
    bottomCard: {
      maxHeight: "85%",
      backgroundColor: t.surfaceRaised,
      borderTopLeftRadius: 26,
      borderTopRightRadius: 26,
      paddingTop: 8,
    },
    handle: { alignSelf: "center", width: 36, height: 4, borderRadius: 2, backgroundColor: t.textWeaker, marginBottom: 8 },
    bottomTitle: { fontSize: 18, fontWeight: "700", color: t.textStrong, paddingHorizontal: 20, paddingBottom: 8 },
  })
