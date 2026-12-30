import { useEffect, useState } from "react"
import { StyleSheet, Text, View } from "react-native"
import { Ionicons } from "@expo/vector-icons"
import { useTranslation } from "react-i18next"
import StandaloneRuntime from "../../../modules/standalone-runtime"
import { LEAST_CONTEXT, runningContext } from "../../lib/local-models"
import { askPc } from "../../lib/pc-request"
import { useCatalog } from "../../stores/catalog"
import { BUILT_IN_ID, useConnections } from "../../stores/connections"
import { useTheme } from "../../stores/theme"

/** Says so when the chosen model can't do the work: it has no tools, or the PC gives it too little memory. */
export function ModelWarning() {
  const theme = useTheme()
  const { t } = useTranslation()
  const model = useCatalog((c) => c.model)
  const noTools = useCatalog((c) => c.providers.find((p) => p.id === c.model?.providerID)?.models.find((m) => m.id === c.model?.modelID)?.tool_call === false)
  const onPhone = useConnections((c) => c.activeConnection?.id === BUILT_IN_ID)
  const [measured, setMeasured] = useState<{ key: string; context: number } | null>(null)
  const pc = onPhone && !noTools && model?.providerID.startsWith("pc-") ? model : null
  const provider = pc?.providerID
  const id = pc?.modelID

  useEffect(() => {
    if (!provider || !id) return
    let live = true
    const look = async () => {
      const at = (await StandaloneRuntime?.getLocalProviders())?.find((p) => p.id === provider)?.address
      // Null until the PC has loaded the model, which the first message does.
      const context = at ? await runningContext(at, id, (url, body) => askPc(url, "", body, 4000)) : null
      if (live && context !== null) setMeasured({ key: `${provider}/${id}`, context })
    }
    const run = () => void look().catch(() => {})
    run()
    const timer = setInterval(run, 15_000)
    return () => {
      live = false
      clearInterval(timer)
    }
  }, [provider, id])

  const context = measured && measured.key === `${provider}/${id}` ? measured.context : null
  const text = noTools ? t("composer.noTools") : context !== null && context < LEAST_CONTEXT ? t("composer.lowMemory", { tokens: context.toLocaleString() }) : null
  if (!text) return null
  return (
    <View style={[styles.box, { backgroundColor: theme.surfaceInteractiveWeak }]} accessibilityLiveRegion="polite" testID="model-warning">
      <Ionicons name="warning-outline" size={16} color={theme.interactive} />
      <Text style={[styles.text, { color: theme.textBase }]}>{text}</Text>
    </View>
  )
}

const styles = StyleSheet.create({
  box: { flexDirection: "row", gap: 8, borderRadius: 14, paddingHorizontal: 12, paddingVertical: 10, marginBottom: 8 },
  text: { flex: 1, fontSize: 13, lineHeight: 18 },
})
