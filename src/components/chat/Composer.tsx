import { useCallback, useEffect, useMemo, useRef, useState, type ReactNode } from "react"
import { Alert, Linking, Pressable, StyleSheet, Text, TextInput, View } from "react-native"
import { Ionicons } from "@expo/vector-icons"
import { useTranslation } from "react-i18next"
import * as Clipboard from "expo-clipboard"
import * as ImageManipulator from "expo-image-manipulator"
import * as ImagePicker from "expo-image-picker"
import type BottomSheet from "@gorhom/bottom-sheet"
import type { Theme } from "../../lib/theme"
import StandaloneRuntime from "../../../modules/standalone-runtime"
import { useConnections } from "../../stores/connections"
import { ModelWarning } from "./ModelWarning"
import { fastTwin } from "../../lib/fast-mode"
import { useSpeech } from "../../lib/speech"
import { useCatalog } from "../../stores/catalog"
import { useTheme } from "../../stores/theme"
import { BottomCard, IconButton, Row, type IconName } from "../ui"
import { ImageAttachments, type Attachment } from "./ImageAttachments"
import { ModelPicker } from "./ModelPicker"
import { SlashPopover, type SlashCommand } from "./SlashPopover"
import { VariantPicker } from "./VariantPicker"

// Longest side the vision models use; anything larger only costs upload time.
const MAX_DIMENSION = 1568
const MAX_TEXT = 100_000

/** Re-encode to JPEG, which also covers HEIC photos the models can't read. */
async function toJpeg(uri: string, width: number, height: number): Promise<Attachment> {
  const longest = Math.max(width, height)
  const scale = MAX_DIMENSION / longest
  const actions = longest > MAX_DIMENSION ? [{ resize: { width: Math.round(width * scale), height: Math.round(height * scale) } }] : []
  const result = await ImageManipulator.manipulateAsync(uri, actions, {
    format: ImageManipulator.SaveFormat.JPEG,
    compress: 0.8,
    base64: true,
  })
  return {
    uri: result.uri,
    mime: "image/jpeg",
    filename: "image.jpg",
    width: result.width,
    height: result.height,
    base64: result.base64 || undefined,
  }
}

/** Commands every composer understands; "model" and "agent" are handled right here. */
export const BUILTIN_COMMANDS: SlashCommand[] = [
  { trigger: "new", title: "New chat", description: "Start a new chat", icon: "create-outline", type: "builtin" },
  { trigger: "model", title: "Model", description: "Choose a different model", icon: "hardware-chip-outline", type: "builtin" },
  { trigger: "agent", title: "Agent", description: "Choose how the assistant works", icon: "person-outline", type: "builtin" },
]

export interface ComposerSheets {
  modelRef: React.RefObject<BottomSheet | null>
  variantRef: React.RefObject<BottomSheet | null>
}

export function useComposerSheets(): ComposerSheets {
  // Not inline in the object: the React Compiler would cache it and skip the
  // hooks on the next render (see compiled-hooks.regression.test.ts).
  const modelRef = useRef<BottomSheet>(null)
  const variantRef = useRef<BottomSheet>(null)
  return { modelRef, variantRef }
}

interface Props {
  value: string
  onChange: (update: string | ((previous: string) => string)) => void
  attachments: Attachment[]
  onAttachmentsChange: (update: (previous: Attachment[]) => Attachment[]) => void
  onSend: () => void
  onStop?: () => void
  /** The assistant is working; an empty composer offers Stop instead of the microphone. */
  busy?: boolean
  /** Nothing can be sent yet, e.g. while the engine starts. */
  disabled?: boolean
  submitting?: boolean
  placeholder: string
  maxInputHeight: number
  sheets: ComposerSheets
  /** The chat this is in, so its choices are remembered there. */
  sessionID?: string
  onBuiltinCommand: (trigger: string) => void
  builtinCommands: SlashCommand[]
  /** Shown above the input, e.g. the workspace chip. */
  accessory?: ReactNode
}

export function Composer({
  value,
  onChange,
  attachments,
  onAttachmentsChange,
  onSend,
  onStop,
  busy,
  disabled,
  submitting,
  placeholder,
  maxInputHeight,
  sheets,
  sessionID,
  onBuiltinCommand,
  builtinCommands,
  accessory,
}: Props) {
  const theme = useTheme()
  const s = useMemo(() => createStyles(theme), [theme])
  const { t } = useTranslation()
  const [attachOpen, setAttachOpen] = useState(false)
  const [agentOpen, setAgentOpen] = useState(false)
  const [focused, setFocused] = useState(false)

  const agents = useCatalog((c) => c.agents)
  const agent = useCatalog((c) => c.agent)
  const setAgent = useCatalog((c) => c.setAgent)
  const model = useCatalog((c) => c.model)
  const providers = useCatalog((c) => c.providers)
  const variant = useCatalog((c) => c.variant)
  const serverCommands = useCatalog((c) => c.commands)

  const selectedModel = model ? providers.find((p) => p.id === model.providerID)?.models.find((m) => m.id === model.modelID) : undefined
  const modelLabel = selectedModel?.name ?? model?.modelID.split("/").pop() ?? t("composer.defaultModel")
  const hasVariants = Object.keys(selectedModel?.variants ?? {}).length > 0
  const primaryAgents = agents.filter((a) => a.mode === "primary" || a.mode === "all")

  const speech = useSpeech(useCallback((text: string) => onChange((prev) => (prev ? `${prev} ${text}` : text)), [onChange]))
  useEffect(() => {
    if (!speech.error) return
    const denied = speech.error === "not-allowed"
    const missing = speech.error === "unavailable"
    Alert.alert(
      t("session.alerts.speechErrorTitle"),
      denied ? t("session.alerts.speechDenied") : missing ? t("session.alerts.speechMissing") : t("session.alerts.speechErrorMessage"),
      [
        { text: t("common.cancel"), style: "cancel" },
        ...(denied ? [{ text: t("nav.openSettings"), onPress: () => void Linking.openSettings() }] : []),
        ...(missing ? [{ text: t("session.alerts.speechInstall"), onPress: () => void StandaloneRuntime?.installVoiceTyping() }] : []),
      ],
    )
  }, [speech.error, t])

  const commands = useMemo<SlashCommand[]>(
    () => [
      ...builtinCommands,
      ...serverCommands.map((cmd) => ({
        trigger: cmd.name,
        title: cmd.name,
        description: cmd.description,
        icon: "code-slash-outline",
        type: "custom" as const,
      })),
    ],
    [builtinCommands, serverCommands],
  )
  const slashQuery = /^\/\S*$/.test(value) ? value.slice(1) : null

  const imageFailed = () => Alert.alert(t("session.alerts.imageFailedTitle"), t("session.alerts.imageFailedMessage"))

  const siblings = model ? providers.find((p) => p.id === model.providerID)?.models : undefined
  const fast = fastTwin(model?.modelID, siblings)
  const toggleFast = () => {
    if (!fast || !model) return
    const { chooseModel, setVariant } = useCatalog.getState()
    // The same model at another speed, so it keeps thinking as hard as before.
    const keep = variant && siblings?.find((m) => m.id === fast.other)?.variants?.[variant] ? variant : null
    chooseModel({ providerID: model.providerID, modelID: fast.other }, sessionID)
    setVariant(keep, sessionID)
  }

  const addPhotos = async (source: "library" | "camera") => {
    setAttachOpen(false)
    try {
      if (source === "camera" && !(await ImagePicker.requestCameraPermissionsAsync()).granted) {
        Alert.alert(t("session.alerts.cameraPermissionTitle"), t("session.alerts.cameraPermissionMessage"))
        return
      }
      const result =
        source === "camera"
          ? await ImagePicker.launchCameraAsync({ quality: 1 })
          : await ImagePicker.launchImageLibraryAsync({ mediaTypes: ["images"], allowsMultipleSelection: true, selectionLimit: 10, quality: 1 })
      if (result.canceled) return
      const settled = await Promise.allSettled(result.assets.map((a) => toJpeg(a.uri, a.width, a.height)))
      const items = settled.flatMap((r) => (r.status === "fulfilled" ? [r.value] : []))
      if (items.length) onAttachmentsChange((prev) => [...prev, ...items])
      if (items.length < settled.length) imageFailed()
    } catch (err) {
      console.error("Adding a photo failed:", err)
      imageFailed()
    }
  }

  const paste = async () => {
    setAttachOpen(false)
    try {
      if (await Clipboard.hasImageAsync()) {
        const image = await Clipboard.getImageAsync({ format: "png" })
        if (image?.data) {
          const uri = image.data.startsWith("data:") ? image.data : `data:image/png;base64,${image.data}`
          const item = await toJpeg(uri, image.size.width, image.size.height)
          onAttachmentsChange((prev) => [...prev, item])
          return
        }
      }
      const text = await Clipboard.getStringAsync()
      if (text) onChange((prev) => prev + text)
      else Alert.alert(t("session.alerts.emptyClipboardTitle"), t("session.alerts.emptyClipboardMessage"))
    } catch (err) {
      console.error("Paste failed:", err)
      imageFailed()
    }
  }

  const hasContent = value.trim().length > 0 || attachments.length > 0

  let action: { icon: IconName; label: string; onPress: () => void; filled?: boolean; testID?: string; danger?: boolean }
  if (speech.listening) action = { icon: "checkmark", label: t("composer.stop"), onPress: speech.stop, filled: true }
  else if (hasContent) action = { icon: "arrow-up", label: t("composer.send"), onPress: onSend, filled: true, testID: "chat-send-button" }
  else if (busy && onStop) action = { icon: "stop", label: t("composer.stop"), onPress: onStop, filled: true, testID: "chat-stop-button" }
  else action = { icon: "mic-outline", label: t("composer.dictate"), onPress: speech.start }

  return (
    <View>
      <ModelWarning />
      {slashQuery !== null ? (
        <SlashPopover
          query={slashQuery}
          commands={commands}
          onSelect={(cmd) => {
            if (cmd.type === "custom") {
              onChange(`/${cmd.trigger} `)
              return
            }
            onChange("")
            if (cmd.trigger === "model") sheets.modelRef.current?.expand()
            else if (cmd.trigger === "agent") setAgentOpen(true)
            else onBuiltinCommand(cmd.trigger)
          }}
        />
      ) : null}

      <View style={[s.box, focused && s.boxFocused, speech.listening && s.boxListening]}>
        {accessory}
        <ImageAttachments attachments={attachments} onRemove={(index) => onAttachmentsChange((prev) => prev.filter((_, i) => i !== index))} />
        <TextInput
          style={[s.input, { maxHeight: maxInputHeight }]}
          value={speech.listening ? speech.transcript : value}
          onChangeText={speech.listening ? undefined : onChange}
          editable={!speech.listening}
          placeholder={speech.listening ? t("session.input.placeholderListening") : placeholder}
          placeholderTextColor={theme.textWeak}
          multiline
          scrollEnabled
          maxLength={MAX_TEXT}
          onFocus={() => setFocused(true)}
          onBlur={() => setFocused(false)}
          testID="chat-message-input"
        />
        <View style={s.bar}>
          <IconButton icon="add" size={24} label={t("composer.attach")} onPress={() => setAttachOpen(true)} testID="composer-attach" />
          <View style={s.chips}>
            {primaryAgents.length > 1 ? (
              <Chip label={agent || t("composer.agent")} a11y={`${t("composer.agent")}: ${agent}`} onPress={() => setAgentOpen(true)} testID="agent-chip" capitalize />
            ) : null}
            <Chip label={modelLabel} a11y={`${t("composer.model")}: ${modelLabel}`} onPress={() => sheets.modelRef.current?.expand()} testID="model-chip" shrink />
            {hasVariants ? (
              <Chip label={variant ?? t("session.toolbar.auto")} a11y={`${t("chat.variantPicker.title")}: ${variant ?? t("session.toolbar.auto")}`} onPress={() => sheets.variantRef.current?.expand()} testID="variant-chip" capitalize />
            ) : null}
            {fast ? (
              <Pressable
                onPress={toggleFast}
                accessibilityRole="switch"
                accessibilityState={{ checked: fast.on }}
                accessibilityLabel={t("composer.fast")}
                hitSlop={{ top: 6, bottom: 6 }}
                style={({ pressed }) => [s.fast, fast.on && s.fastOn, pressed && s.chipPressed]}
                testID="fast-chip"
              >
                <Ionicons name={fast.on ? "flash" : "flash-outline"} size={16} color={fast.on ? theme.interactive : theme.textWeak} />
              </Pressable>
            ) : null}
          </View>
          <IconButton
            icon={action.icon}
            size={action.filled ? 20 : 23}
            label={action.label}
            onPress={action.onPress}
            filled={action.filled}
            disabled={submitting || (disabled && hasContent && !speech.listening)}
            testID={action.testID}
          />
        </View>
      </View>

      <BottomCard visible={attachOpen} onClose={() => setAttachOpen(false)} title={t("composer.attach")}>
        <Row icon="image-outline" title={t("composer.photo")} onPress={() => void addPhotos("library")} />
        <Row icon="camera-outline" title={t("composer.camera")} onPress={() => void addPhotos("camera")} />
        <Row icon="clipboard-outline" title={t("composer.paste")} onPress={() => void paste()} />
      </BottomCard>

      <BottomCard visible={agentOpen} onClose={() => setAgentOpen(false)} title={t("composer.agent")}>
        {primaryAgents.map((a) => (
          <Row
            key={a.name}
            title={a.name.charAt(0).toUpperCase() + a.name.slice(1)}
            subtitle={a.description}
            selected={a.name === agent}
            onPress={() => {
              setAgent(a.name)
              setAgentOpen(false)
            }}
          />
        ))}
      </BottomCard>
    </View>
  )
}

/** The pickers cover the whole screen, so the screen renders them next to its content rather than inside the composer. */
export function ComposerPickers({ sheets, sessionID }: { sheets: ComposerSheets; sessionID?: string }) {
  const providers = useCatalog((c) => c.providers)
  const model = useCatalog((c) => c.model)
  const variant = useCatalog((c) => c.variant)
  const chooseModel = useCatalog((c) => c.chooseModel)
  const setVariant = useCatalog((c) => c.setVariant)
  const variants = model ? providers.find((p) => p.id === model.providerID)?.models.find((m) => m.id === model.modelID)?.variants : undefined
  return (
    <>
      <ModelPicker onOpen={() => void useCatalog.getState().load(useConnections.getState().activeConnection?.directory)} sheetRef={sheets.modelRef} providers={providers} selected={model} onSelect={(providerID, modelID) => chooseModel({ providerID, modelID }, sessionID)} />
      <VariantPicker sheetRef={sheets.variantRef} variants={variants} selected={variant} onSelect={(next) => setVariant(next, sessionID)} />
    </>
  )
}

function Chip({ label, a11y, onPress, testID, capitalize, shrink }: { label: string; a11y: string; onPress: () => void; testID: string; capitalize?: boolean; shrink?: boolean }) {
  const theme = useTheme()
  const s = useMemo(() => createStyles(theme), [theme])
  return (
    <Pressable onPress={onPress} accessibilityRole="button" accessibilityLabel={a11y} testID={testID} hitSlop={{ top: 6, bottom: 6 }} style={({ pressed }) => [s.chip, shrink && s.chipShrink, pressed && s.chipPressed]}>
      <Text style={[s.chipText, capitalize && s.capitalize]} numberOfLines={1}>
        {label}
      </Text>
      <Ionicons name="chevron-down" size={12} color={theme.textWeak} />
    </Pressable>
  )
}

const createStyles = (t: Theme) =>
  StyleSheet.create({
    box: {
      backgroundColor: t.surfaceRaised,
      borderRadius: 26,
      borderWidth: 1,
      borderColor: t.borderWeak,
      paddingTop: 4,
    },
    boxFocused: { borderColor: t.textWeaker },
    boxListening: { borderColor: t.interactive },
    input: {
      minHeight: 46,
      paddingHorizontal: 18,
      paddingTop: 12,
      paddingBottom: 6,
      fontSize: 16,
      lineHeight: 22,
      color: t.textStrong,
      textAlignVertical: "top",
    },
    bar: { flexDirection: "row", alignItems: "center", gap: 4, paddingHorizontal: 8, paddingBottom: 8 },
    chips: { flex: 1, flexDirection: "row", alignItems: "center", gap: 2 },
    chip: { flexDirection: "row", alignItems: "center", gap: 4, height: 34, paddingHorizontal: 10, borderRadius: 17 },
    chipShrink: { flexShrink: 1 },
    chipPressed: { backgroundColor: t.surfaceInteractiveWeak },
    fast: { width: 32, height: 32, borderRadius: 16, alignItems: "center", justifyContent: "center" },
    fastOn: { backgroundColor: t.surfaceInteractiveWeak },
    chipText: { fontSize: 14, color: t.textBase, flexShrink: 1 },
    capitalize: { textTransform: "capitalize" },
  })
