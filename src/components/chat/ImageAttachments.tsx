import { useMemo } from "react"
import type { Theme } from "../../lib/theme"
import { useTheme } from "../../stores/theme"
import { View, Image, TouchableOpacity, StyleSheet, ScrollView } from "react-native"
import { Ionicons } from "@expo/vector-icons"

export interface Attachment {
  uri: string
  mime: string
  filename?: string
  width?: number
  height?: number
  base64?: string
}

interface Props {
  attachments: Attachment[]
  onRemove: (index: number) => void
}

export function ImageAttachments({ attachments, onRemove }: Props) {
  const theme = useTheme()
  const s = useMemo(() => createStyles(theme), [theme])
  if (attachments.length === 0) return null

  return (
    <View style={[s.container, ]}>
      <ScrollView horizontal showsHorizontalScrollIndicator={false} contentContainerStyle={s.scroll}>
        {attachments.map((att, idx) => (
          <View key={`${att.uri}-${idx}`} style={s.thumb}>
            <Image source={{ uri: att.uri }} style={s.image} resizeMode="cover" />
            <TouchableOpacity style={[s.remove, ]} onPress={() => onRemove(idx)} hitSlop={10} accessibilityRole="button" accessibilityLabel={`Remove image ${idx + 1}`}>
              <Ionicons name="close" size={14} color={theme.buttonPrimaryText} />
            </TouchableOpacity>
          </View>
        ))}
      </ScrollView>
    </View>
  )
}

const createStyles = (t: Theme) => StyleSheet.create({
container: {
    paddingHorizontal: 12,
    paddingTop: 10,
  },
scroll: { gap: 12, paddingTop: 6, paddingRight: 8 },
thumb: { position: "relative" },
image: {
    width: 72,
    height: 72,
    borderRadius: 14,
    backgroundColor: t.borderWeaker,
  },
remove: {
    position: "absolute",
    top: -6,
    right: -6,
    width: 22,
    height: 22,
    borderRadius: 11,
    backgroundColor: t.buttonPrimary,
    justifyContent: "center",
    alignItems: "center",
    borderWidth: 2,
    borderColor: t.surfaceRaised,
  },
})
