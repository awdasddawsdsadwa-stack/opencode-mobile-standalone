import { useCallback, useState } from "react"
import { Alert, ScrollView, StyleSheet, Text } from "react-native"
import { useFocusEffect } from "expo-router"
import { useSafeAreaInsets } from "react-native-safe-area-context"
import StandaloneRuntime from "../modules/standalone-runtime"
import { Button, Field, Notice, Row, Section } from "../src/components/ui"
import { addressesOf, cleanAddress, LEAST_CONTEXT, loadedContext, isThisPhone, LM_STUDIO_PORT, OLLAMA_PORT, providerConfig, providerID, providerName, readServer, runningContext, type LocalModel, type LocalServer } from "../src/lib/local-models"
import { askPc } from "../src/lib/pc-request"
import { useCatalog, waitForProvider } from "../src/stores/catalog"
import { BUILT_IN_ID, useConnections } from "../src/stores/connections"
import { useStandalone } from "../src/stores/standalone"
import { useTheme } from "../src/stores/theme"

interface Saved {
  id: string
  address: string
  models: number
}

const messageOf = (err: unknown) => (err instanceof Error ? err.message : String(err))

/** Use models that run on the user's own computer. */
export default function LocalModelsScreen() {
  const theme = useTheme()
  const insets = useSafeAreaInsets()
  const connection = useConnections((c) => c.activeConnection)
  const servers = useConnections((c) => c.connections)
  const onPhone = !connection || connection.id === BUILT_IN_ID
  const [memory, setMemory] = useState<{ state: "checking" } | { state: "done"; context: number } | null>(null)
  const [address, setAddress] = useState("")
  const [key, setKey] = useState("")
  const [busy, setBusy] = useState<"search" | "connect" | null>(null)
  const [found, setFound] = useState<LocalServer[] | null>(null)
  const [saved, setSaved] = useState<Saved[]>([])
  const [help, setHelp] = useState(false)
  const [listing, setListing] = useState(false)
  const [models, setModels] = useState<LocalModel[]>([])

  const load = useCallback(async () => {
    setSaved((await StandaloneRuntime?.getLocalProviders().catch(() => [])) ?? [])
  }, [])

  useFocusEffect(
    useCallback(() => {
      void load()
    }, [load]),
  )

  const refreshModels = () => {
    if (!onPhone) return
    for (const ms of [1500, 5000, 15_000]) setTimeout(() => void useCatalog.getState().load(connection?.directory), ms)
  }

  /** Only say the models are in the list once they are. */
  const showInList = async (id: string, count: number) => {
    setListing(true)
    const there = await waitForProvider(id)
    setListing(false)
    if (there) return Alert.alert("Connected", `${count === 1 ? "1 model is" : `${count} models are`} at the top of the model list now, under “${providerName(id)}”.`)
    Alert.alert("One more step", "Your models are saved, but the engine hasn't picked them up. Restart it to finish. That stops anything the AI is doing now.", [
      { text: "Later", style: "cancel" },
      {
        text: "Restart engine",
        onPress: () => {
          setListing(true)
          const { startServer, infiniteActiveProxy } = useStandalone.getState()
          void startServer(infiniteActiveProxy)
            .then(() => waitForProvider(id, 60_000))
            .then((ok) => Alert.alert(ok ? "Connected" : "Still not there", ok ? `Your models are at the top of the model list, under “${providerName(id)}”.` : "Send a screenshot of this page and of the model list."))
            .finally(() => setListing(false))
        },
      },
    ])
  }

  /** Too little memory makes a model forget its instructions, such as that it works on a phone. */
  const checkMemory = async (server: LocalServer) => {
    const get = (url: string, body?: unknown) => askPc(url, key.trim(), body, 180_000)
    const first = server.models[0].id
    setMemory({ state: "checking" })
    // Loading a model from disk can take a while.
    const context = await (server.kind === "ollama" ? loadedContext(server.address, first, get) : runningContext(server.address, first, get)).catch(() => null)
    setMemory(context === null ? null : { state: "done", context })
    // So the engine shortens long chats itself, before the PC cuts off their start.
    if (context !== null && context >= LEAST_CONTEXT && server.models.some((m) => m.context > context)) {
      const fitting = { ...server, models: server.models.map((m) => ({ ...m, context: Math.min(m.context, context) })) }
      await StandaloneRuntime?.saveProviderConfig(providerID(server), JSON.stringify(providerConfig(fitting, key)))
      refreshModels()
    }
  }

  const save = async (server: LocalServer) => {
    if (server.models.length === 0) return Alert.alert("No models yet", "Your PC answered, but it has no chat models. On the PC, run for example: ollama pull qwen3:8b")
    const id = providerID(server)
    await StandaloneRuntime?.saveProviderConfig(id, JSON.stringify(providerConfig(server, key)))
    setFound(null)
    await load()
    void checkMemory(server)
    setModels(server.models)
    if (onPhone) return void showInList(id, server.models.length)
    Alert.alert("Connected", `Your models are saved for this phone. You're connected to ${connection?.name ?? "another computer"} now, so the AI works there. To let it work on this phone, switch to this phone.`, [
      { text: "Not now", style: "cancel" },
      { text: "Use this phone", onPress: () => void useStandalone.getState().ensureBuiltInServerRunning({ activate: true }).then((ok) => (ok ? showInList(id, server.models.length) : undefined)) },
    ])
  }

  const search = async () => {
    setBusy("search")
    setFound(null)
    try {
      const nearby = (await StandaloneRuntime?.findOnNetwork([OLLAMA_PORT, LM_STUDIO_PORT])) ?? []
      const places = [...new Set([...nearby, ...addressesOf(servers)])]
      const answers = await Promise.all(places.map((a) => readServer(a, (url, body) => askPc(url, key.trim(), body)).catch(() => null)))
      const good = answers.filter((x): x is LocalServer => x !== null)
      setFound(good)
      if (good.length === 0) setHelp(true)
    } catch (err) {
      Alert.alert("Couldn't search", messageOf(err))
    } finally {
      setBusy(null)
    }
  }

  const connect = async () => {
    const clean = cleanAddress(address)
    if (!clean) return Alert.alert("That's not an address", "It looks like 192.168.1.20 or 192.168.1.20:11434.")
    setBusy("connect")
    try {
      // A phone that runs a model itself has little memory left to answer quickly.
      const patience = isThisPhone(clean) ? 45_000 : 8000
      await save(await readServer(clean, (url, body) => askPc(url, key.trim(), body, patience)))
    } catch (err) {
      const slow = /abort|timed? ?out/i.test(messageOf(err))
      const refused = /network request failed/i.test(messageOf(err))
      const here = isThisPhone(clean)
      if ((slow || refused) && !here) setHelp(true)
      Alert.alert(
        "Couldn't connect",
        slow
          ? `${clean} didn't answer in time. ${here ? "Keep the app that runs the model on screen, close other apps, and try again." : "Check that the PC is on and on the same network."}`
          : refused
            ? here
              ? `Nothing is running at ${clean}. Start the model in its app first, and check that Android didn't close it.`
              : `Nothing answers at ${clean}. Check that the PC is on, on the same Wi-Fi, and set up as described on this page.`
            : messageOf(err),
      )
    } finally {
      setBusy(null)
    }
  }

  const remove = (item: Saved) =>
    Alert.alert(`Remove ${providerName(item.id)}?`, "The models stay on your PC.", [
      { text: "Cancel", style: "cancel" },
      { text: "Remove", style: "destructive", onPress: () => void StandaloneRuntime?.saveProviderConfig(item.id, null).then(load).then(refreshModels) },
    ])

  return (
    <ScrollView style={{ backgroundColor: theme.background }} contentContainerStyle={[styles.content, { paddingBottom: insets.bottom + 32 }]} keyboardShouldPersistTaps="handled">
      <Text style={[styles.text, { color: theme.textBase }]}>Use AI models that run on your own computer with Ollama or LM Studio. It costs nothing per message, and your chats stay between your phone and your PC. The AI thinks on the PC, but works on this phone.</Text>

      {saved.length > 0 ? (
        <Section title="Connected">
          {saved.map((item) => (
            <Row key={item.id} icon="desktop-outline" title={providerName(item.id)} subtitle={`${item.address} · ${item.models} ${item.models === 1 ? "model" : "models"}. Tap to remove`} onPress={() => remove(item)} />
          ))}
        </Section>
      ) : null}

      {listing ? <Notice kind="info">Adding your models to the list…</Notice> : null}
      {memory?.state === "checking" ? <Notice kind="info">Checking how much your PC lets the AI remember. This can take a minute…</Notice> : null}
      {memory?.state === "done" && memory.context < LEAST_CONTEXT ? (
        <Notice kind="error">{`Your PC lets the AI remember only ${memory.context.toLocaleString()} tokens. OpenCode's instructions alone need about 7,000, so the PC throws half of them away. The AI then can't use tools and doesn't know it's on your phone. On the PC, open the settings of Ollama or LM Studio and set the context length to 32k.`}</Notice>
      ) : memory?.state === "done" ? (
        <Notice kind="info">{`Your PC is set up well. The AI can remember ${memory.context.toLocaleString()} tokens.`}</Notice>
      ) : null}

      {models.length > 0 ? (
        <Section title="Which models can use tools" footer="Without tools a model can only talk. It can't make or change files, or use your phone. Models that can: qwen3, gpt-oss, llama3.1 and others marked “tools” on ollama.com. Small ones often get it wrong, so take the largest that fits your PC.">
          {models.map((m) => (
            <Row
              key={m.id}
              icon={m.tools === null ? "help-circle-outline" : m.tools ? "checkmark-circle-outline" : "close-circle-outline"}
              title={m.id}
              subtitle={m.tools === null ? "Your PC doesn't say" : m.tools ? "Can use tools" : "Chat only, can't use tools"}
            />
          ))}
        </Section>
      ) : null}

      <Button kind="primary" icon="search-outline" title={busy === "search" ? "Searching…" : "Find my PC"} busy={busy === "search"} disabled={busy !== null} onPress={() => void search()} testID="local-search" />
      {found?.length ? (
        <Section title="Found">
          {found.map((server) => (
            <Row
              key={server.address}
              icon="desktop-outline"
              title={providerName(providerID(server)).replace(" on my PC", "")}
              subtitle={`${server.address.replace(/^https?:\/\//, "")} · ${server.models.length} ${server.models.length === 1 ? "model" : "models"}`}
              chevron
              onPress={() => void save(server).catch((err) => Alert.alert("Couldn't save", messageOf(err)))}
              testID="local-found"
            />
          ))}
        </Section>
      ) : found ? (
        <Notice kind="info">No PC found. Follow the steps below, or type its address.</Notice>
      ) : null}

      <Field label="Or type its address" value={address} onChangeText={setAddress} placeholder="192.168.1.20" keyboardType="url" testID="local-address" />
      <Field label="API key, only if you set one" value={key} onChangeText={setKey} secureTextEntry autoComplete="off" importantForAutofill="no" />
      <Button title="Connect" busy={busy === "connect"} disabled={busy !== null || !address.trim()} onPress={() => void connect()} testID="local-connect" />

      <Row icon="help-circle-outline" title="How to set up the PC" chevron={!help} onPress={() => setHelp((v) => !v)} />
      {help ? (
        <Section title="Ollama" footer="Anyone on the same Wi-Fi can use it then, so only do this at home. Never open this port to the internet.">
          {[
            "Install Ollama from ollama.com, then get a model that can use tools, for example: ollama pull qwen3:8b",
            "Open Ollama's settings and turn on “Expose Ollama to the network”. Without that switch, set OLLAMA_HOST to 0.0.0.0 and restart Ollama.",
            "In the same settings, set the context length to at least 32k. With less, the AI forgets its instructions and stops using tools.",
            "If Windows asks about the firewall, allow private networks.",
            "Put your phone on the same Wi-Fi as the PC and tap “Find my PC”. Over Tailscale, type the PC's 100.… address instead.",
          ].map((step, i) => (
            <Text key={step} style={[styles.step, { color: theme.textBase }]} selectable>
              {i + 1}. {step}
            </Text>
          ))}
        </Section>
      ) : null}
      {help ? (
        <Section title="LM Studio">
          <Text style={[styles.step, { color: theme.textBase }]}>Load a model, open the Developer tab, start the server, and turn on “Serve on local network”. Set the context length to at least 32k when you load the model.</Text>
        </Section>
      ) : null}
    </ScrollView>
  )
}

const styles = StyleSheet.create({
  content: { padding: 16, gap: 16 },
  text: { fontSize: 14, lineHeight: 20 },
  step: { fontSize: 14, lineHeight: 20, paddingHorizontal: 16, paddingVertical: 8 },
})
