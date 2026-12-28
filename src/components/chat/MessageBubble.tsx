import type { Theme } from "../../lib/theme"
import { useTheme } from "../../stores/theme"
import { memo, useMemo, useState } from "react"
import { View, Text, Image, StyleSheet, ScrollView, Dimensions, Platform } from "react-native"
import * as Clipboard from "expo-clipboard"
import { useTranslation } from "react-i18next"
import { Markdown, LinkifiedText } from "../markdown"
import { IconButton } from "../ui"
import { ToolGroup } from "./ToolGroup"
import { ReasoningBlock } from "./ReasoningBlock"
import type { Message, Part } from "../../lib/sdk"
import { hasSelectableContent } from "../../lib/message-text"
import { messageBlocks } from "../../lib/tool-summary"

const SCREEN_WIDTH = Dimensions.get("window").width

function isImageMime(mime?: string): boolean {
  return !!mime && mime.startsWith("image/")
}

interface Props {
  message: Message
  parts: Part[]
  isDark: boolean
  // Message actions are buttons under the message (see the comment in the
  // render). There is deliberately no bubble-wide press or
  // long-press: it competed with horizontal scrolling in code blocks and with
  // text selection, and holding a message no longer pops anything. Handlers are
  // identified by messageID (not a closure over parts) so they stay correct even
  // if the memo below bails on a stale render.
  onSelectText?: (messageID: string) => void
  onEdit?: (messageID: string) => void
}

// TODO: Replace with streamdown-rn once React 19 types PR lands - it has
// built-in block-level memoization that eliminates re-renders for stable blocks
export const MessageBubble = memo(
  function MessageBubble({ message, parts, isDark, onSelectText, onEdit }: Props) {
    const theme = useTheme()
    const s = useMemo(() => createStyles(theme), [theme])
    const { t } = useTranslation()
    const isUser = message.role === "user"
    const [copied, setCopied] = useState(false)

    const fileParts = parts.filter((p) => p.type === "file" && isImageMime(p.mime))
    const blocks = useMemo(() => messageBlocks(parts), [parts])
    const text = blocks.flatMap((b) => (b.type === "text" ? [b.text] : [])).join("\n\n")
    // One answer is several messages, one per step. Actions go under the last
    // one only, or they would break it into pieces.
    const showActions = isUser || (text.length > 0 && !!message.time.completed && message.finish !== "tool-calls")

    const copy = async () => {
      await Clipboard.setStringAsync(text)
      setCopied(true)
      setTimeout(() => setCopied(false), 1500)
    }

    return (
      <View
        style={[
          s.bubble,
          isUser ? s.user : s.assistant,
        ]}
        testID={`chat-bubble-${message.role}`}
      >
        <View style={isUser ? s.userBody : undefined}>
          {fileParts.length > 0 && (
            <ScrollView
              horizontal
              showsHorizontalScrollIndicator={false}
              contentContainerStyle={s.imageRow}
              style={s.imageScroll}
            >
              {fileParts.map((fp) => (
                <Image key={fp.id} source={{ uri: fp.url }} style={s.attachedImage} resizeMode="cover" accessibilityLabel={fp.filename ?? "Attached image"} />
              ))}
            </ScrollView>
          )}

          {isUser
            ? // Android: inline selection in a list row is unreliable (RN#46999),
              // so user text selects through the "Select text" sheet. Bare URLs
              // linkify through LinkifiedText (issue #284).
              text.length > 0 && <LinkifiedText text={text} style={s.messageText} selectable={Platform.OS === "ios"} isDark={isDark} />
            : // In the order the agent produced them: text, then the tools it
              // ran, then what it said about the result.
              blocks.map((block) =>
                block.type === "tools" ? (
                  <ToolGroup key={block.key} tools={block.tools} isDark={isDark} />
                ) : block.type === "reasoning" ? (
                  <ReasoningBlock key={block.key} text={block.text} isDark={isDark} />
                ) : (
                  <Markdown key={block.key}>{block.text}</Markdown>
                ),
              )}

          {/* Run-level failure (assistant message carries `error` when the agent
              errored out). Without this an errored run looked identical to a
              successful one when reading history. */}
          {message.error?.message && (
            <View style={s.errorBlock}>
              <Text style={s.errorBlockText} selectable={Platform.OS === "ios"}>
                {message.error.message}
              </Text>
            </View>
          )}
        </View>

        {/* Message actions are taps in a row under the message. Nothing here is
            a bubble-wide gesture: a long-press on the bubble competed with
            horizontal drags in code blocks and with text selection. */}
        {showActions && (
          <View style={[s.actions, isUser && s.actionsUser]}>
            {text.length > 0 && (
              <IconButton icon={copied ? "checkmark" : "copy-outline"} size={17} color={theme.textWeak} label={copied ? t("chat.message.copied") : t("chat.message.copy")} onPress={() => void copy()} testID={`message-copy-${message.id}`} />
            )}
            {onSelectText && hasSelectableContent(parts) && (
              <IconButton icon="text-outline" size={18} color={theme.textWeak} label={t("chat.message.selectText")} onPress={() => onSelectText(message.id)} testID={`message-select-text-${message.id}`} />
            )}
            {isUser && onEdit && (
              <IconButton icon="pencil-outline" size={17} color={theme.textWeak} label={t("chat.message.edit")} onPress={() => onEdit(message.id)} testID={`message-edit-${message.id}`} />
            )}
          </View>
        )}
      </View>
    )
  },
  (prev, next) => {
    // Only re-render if message content actually changed
    // This prevents completed messages from re-rendering during streaming.
    // The store replaces changed parts/messages with NEW object references,
    // so a reference-equality sweep over every part catches every real change
    // (including tool parts, which have no `.text`) while still skipping
    // unchanged (completed) messages during other messages' streaming.
    if (prev.message !== next.message) return false
    if (prev.isDark !== next.isDark) return false
    if (prev.onSelectText !== next.onSelectText) return false
    if (prev.onEdit !== next.onEdit) return false
    if (prev.parts.length !== next.parts.length) return false
    for (let i = 0; i < prev.parts.length; i++) {
      if (prev.parts[i] !== next.parts[i]) return false
    }
    return true
  },
)

const createStyles = (t: Theme) => StyleSheet.create({
bubble: { maxWidth: "100%" },
user: { alignItems: "flex-end", marginTop: 12, marginBottom: 4, marginLeft: 44 },
userBody: { maxWidth: "100%", backgroundColor: t.surfaceInteractiveWeak, borderRadius: 22, paddingHorizontal: 16, paddingVertical: 11 },
assistant: { marginBottom: 2 },
actions: { flexDirection: "row", alignItems: "center", marginLeft: -11, marginBottom: 6 },
actionsUser: { marginLeft: 0, marginRight: -6, marginBottom: 0 },
messageText: { fontSize: 16, lineHeight: 24, color: t.textStrong },
errorBlock: { marginTop: 8, padding: 12, borderRadius: 14, backgroundColor: t.surfaceCritical },
errorBlockText: { color: t.error, fontSize: 14, lineHeight: 20 },
imageScroll: { marginBottom: 8, flexGrow: 0 },
imageRow: { gap: 8 },
attachedImage: {
    width: Math.min(200, SCREEN_WIDTH * 0.5),
    height: Math.min(200, SCREEN_WIDTH * 0.5),
    borderRadius: 14,
    backgroundColor: t.borderWeak,
  },
})
