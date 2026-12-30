import { useCallback, useEffect, useState } from "react"
import { useFocusEffect } from "expo-router"
import { Alert, ScrollView, StyleSheet, Text, View } from "react-native"
import { useSafeAreaInsets } from "react-native-safe-area-context"
import { ProviderSignIn } from "../src/components/ProviderSignIn"
import { BottomCard, Button, Field, IconButton, Notice, Row, Section, ToggleRow } from "../src/components/ui"
import { explainMcp, readMcpInput, type McpServer } from "../src/lib/mcp"
import type { SignInMethod } from "../src/lib/provider-auth"
import { BUILT_IN_ID, useConnections } from "../src/stores/connections"
import { useStandalone } from "../src/stores/standalone"
import { useTheme } from "../src/stores/theme"

const DEVICE_MCP = "android_device"
const BUILT_IN_SKILL = "android-device"

const describe = (content: string) =>
  content.match(/^description:\s*(.+)$/m)?.[1] ?? content.replace(/^---[\s\S]*?---/, "").replace(/\s+/g, " ").trim().slice(0, 120)

/** MCP servers and skills for the engine on this phone. */
export default function ExtensionsScreen() {
  const theme = useTheme()
  const insets = useSafeAreaInsets()
  const mcps = useStandalone((s) => s.mcps)
  const skills = useStandalone((s) => s.skills)
  const busy = useStandalone((s) => s.busy)
  const proxy = useStandalone((s) => s.infiniteActiveProxy)
  const { loadExtensions, saveMcp, deleteMcp, saveSkill, deleteSkill, startServer } = useStandalone.getState()

  const connection = useConnections((c) => c.activeConnection)
  const anyClient = useConnections((c) => c.client)
  // This page is about the engine on this phone, whatever else the app is connected to.
  const client = connection?.id === BUILT_IN_ID ? anyClient : null
  const [servers, setServers] = useState<McpServer[] | null>(null)
  const [signingIn, setSigningIn] = useState<{ name: string; integrationID: string; methods: SignInMethod[] } | null>(null)
  const [token, setToken] = useState("")

  const look = useCallback(async () => {
    if (client) setServers(await client.mcp.list().catch(() => null))
  }, [client])

  useFocusEffect(
    useCallback(() => {
      void look()
      const timer = setInterval(() => void look(), 2500)
      return () => clearInterval(timer)
    }, [look]),
  )

  // The 2.x engine follows its settings file; an older one reads it only when it starts.
  const needsRestart = !client || connection?.api === "v1"

  const reconnect = async (name: string) => {
    setServers((all) => all?.map((x) => (x.name === name ? { ...x, status: "pending" } : x)) ?? null)
    await client?.mcp.connect(name).catch(() => {})
    await look()
  }

  const signIn = async (server: McpServer) => {
    try {
      const methods = server.integrationID ? await client!.mcp.signIns(server.integrationID) : []
      if (methods.length === 0) return Alert.alert("It wants an access token", "This server has no sign-in page. Remove it and add it again with the token it gave you.")
      setSigningIn({ name: server.name, integrationID: server.integrationID!, methods })
    } catch (err) {
      Alert.alert("Couldn't sign in", err instanceof Error ? err.message : String(err))
    }
  }

  const [adding, setAdding] = useState<"mcp" | "skill" | null>(null)
  const [changed, setChanged] = useState(false)
  const [name, setName] = useState("")
  const [type, setType] = useState<"remote" | "local">("remote")
  const [target, setTarget] = useState("")
  const [content, setContent] = useState("")

  useEffect(() => {
    void loadExtensions()
  }, [])

  const open = (kind: "mcp" | "skill", initial = { name: "", content: "" }) => {
    setName(initial.name)
    setContent(initial.content)
    setTarget("")
    setToken("")
    setAdding(kind)
  }

  const apply = async (action: () => Promise<void>, restart = true) => {
    try {
      await action()
      setAdding(null)
      if (restart) setChanged(true)
      else setTimeout(() => void look(), 800)
    } catch (err) {
      Alert.alert("Couldn't save", err instanceof Error ? err.message : String(err))
    }
  }

  const confirmRemove = (what: string, action: () => Promise<void>, restart = true) =>
    Alert.alert(`Remove ${what}?`, undefined, [
      { text: "Cancel", style: "cancel" },
      { text: "Remove", style: "destructive", onPress: () => void apply(action, restart) },
    ])

  const pasted = type === "remote" ? readMcpInput(target) : null

  const add = () => {
    if (type === "local") return void apply(() => saveMcp(name.trim(), type, target.trim(), true), needsRestart)
    if (!pasted) return
    const secret = token.trim().replace(/^Bearer\s+/i, "")
    const headers = secret ? { ...pasted.headers, Authorization: `Bearer ${secret}` } : pasted.headers
    let id = name.trim() || pasted.name
    // A suggested name must not replace a server that is already there.
    if (!name.trim()) for (let n = 2; mcps.some((m) => m.name === id); n++) id = `${pasted.name}-${n}`
    void apply(() => saveMcp(id, type, pasted.url, true, headers), needsRestart)
  }

  return (
    <>
      <ScrollView style={{ backgroundColor: theme.background }} contentContainerStyle={[styles.content, { paddingBottom: insets.bottom + 32 }]}>
        {changed ? (
          <>
            <Notice kind="info">Restart the engine to use your changes. A running task will stop.</Notice>
            <Button
              kind="primary"
              title="Restart engine"
              busy={busy}
              onPress={() =>
                void startServer(proxy).then(() => {
                  setChanged(false)
                })
              }
            />
          </>
        ) : null}

        <Section title="MCP servers" footer="Extra tools the assistant can call, also from other apps on this phone. Those have to stay open: float your chat over them with the button at the top of the chat. Every enabled server adds to each request, so keep only what you use.">
          {mcps.map((m) => {
            const builtIn = m.name === DEVICE_MCP || m.name === "phone"
            const server = m.enabled ? servers?.find((x) => x.name === m.name) : undefined
            return (
              <View key={m.name} style={styles.item}>
                <View style={styles.grow}>
                  <ToggleRow
                    title={m.name === DEVICE_MCP ? "Phone tools" : m.name === "phone" ? "Phone control" : m.name}
                    subtitle={builtIn ? "Built in. Needs phone access" : server ? explainMcp(server, m.target) : m.target}
                    value={m.enabled}
                    onChange={(enabled) => void apply(() => saveMcp(m.name, m.type, m.target, enabled), needsRestart)}
                  />
                  {!builtIn && (server?.status === "needs_auth" || server?.status === "failed") ? (
                    <View style={styles.action}>
                      {server.status === "needs_auth" ? <Button kind="primary" title="Sign in" onPress={() => void signIn(server)} testID={`mcp-sign-in-${m.name}`} /> : <Button title="Try again" onPress={() => void reconnect(m.name)} testID={`mcp-retry-${m.name}`} />}
                    </View>
                  ) : null}
                </View>
                {builtIn ? null : <IconButton icon="trash-outline" size={19} color={theme.textWeak} label={`Remove ${m.name}`} onPress={() => confirmRemove(m.name, () => deleteMcp(m.name), needsRestart)} />}
              </View>
            )
          })}
          <Row icon="add" title="Add server" onPress={() => open("mcp")} />
        </Section>

        <Section title="Skills" footer="Instructions the assistant reads only when a task calls for them.">
          {skills.map((skill) => (
            <View key={skill.name} style={styles.item}>
              <View style={styles.grow}>
                <Row
                  icon="book-outline"
                  title={skill.name}
                  subtitle={skill.name === BUILT_IN_SKILL ? "Built in. How to work with this phone" : describe(skill.content)}
                  onPress={skill.name === BUILT_IN_SKILL ? undefined : () => open("skill", skill)}
                />
              </View>
              {skill.name === BUILT_IN_SKILL ? null : <IconButton icon="trash-outline" size={19} color={theme.textWeak} label={`Remove ${skill.name}`} onPress={() => confirmRemove(skill.name, () => deleteSkill(skill.name))} />}
            </View>
          ))}
          <Row icon="add" title="Add skill" onPress={() => open("skill")} />
        </Section>
      </ScrollView>

      <BottomCard visible={adding === "mcp"} onClose={() => setAdding(null)} title="Add MCP server">
        <View style={styles.form}>
          <View style={styles.inline}>
            {(["remote", "local"] as const).map((kind) => (
              <View key={kind} style={styles.grow}>
                <Button kind={type === kind ? "primary" : "secondary"} title={kind === "remote" ? "Web address" : "Command"} onPress={() => setType(kind)} />
              </View>
            ))}
          </View>
          <Field
            label={type === "remote" ? "Address, or the settings an app gave you" : "Command"}
            value={target}
            onChangeText={setTarget}
            multiline={type === "remote"}
            placeholder={type === "remote" ? "http://127.0.0.1:8090/mcp" : "sh /path/to/server.sh"}
            testID="mcp-target"
          />
          {type === "local" ? <Text style={[styles.hint, { color: theme.textWeak }]}>Android has no Node or Python built in, so npx and uvx commands don't work here.</Text> : null}
          <Field label="Name" value={name} onChangeText={setName} placeholder={(type === "remote" && pasted?.name) || "my-server"} testID="mcp-name" />
          {type === "remote" ? <Field label="Access token, if it gave you one" value={token} onChangeText={setToken} secureTextEntry autoComplete="off" importantForAutofill="no" testID="mcp-token" /> : null}
          <Button kind="primary" title="Add" disabled={type === "remote" ? !pasted : !name.trim() || !target.trim()} onPress={add} testID="mcp-add" />
        </View>
      </BottomCard>

      <BottomCard visible={signingIn !== null} onClose={() => setSigningIn(null)} title={signingIn ? `Sign in to ${signingIn.name}` : undefined}>
        <View style={styles.form}>
          {signingIn && client ? (
            <ProviderSignIn
              key={signingIn.name}
              client={client}
              providerID={signingIn.integrationID}
              methods={signingIn.methods}
              onDone={() => {
                const { name: done } = signingIn
                setSigningIn(null)
                void reconnect(done)
              }}
            />
          ) : null}
        </View>
      </BottomCard>

      <BottomCard visible={adding === "skill"} onClose={() => setAdding(null)} title="Skill">
        <View style={styles.form}>
          <Field label="Name" value={name} onChangeText={setName} placeholder="release-notes" />
          <Field label="When to use it, and what to do" value={content} onChangeText={setContent} multiline style={styles.skill} autoCapitalize="sentences" />
          <Button
            kind="primary"
            title="Save"
            disabled={!name.trim() || !content.trim()}
            onPress={() => {
              // opencode ignores a skill without this header, so add it when it's missing.
              const id = name.trim().toLowerCase().replace(/[^a-z0-9]+/g, "-").replace(/^-|-$/g, "")
              const body = content.trimStart().startsWith("---") ? content : `---\nname: ${id}\ndescription: ${JSON.stringify(content.trim().split("\n")[0].slice(0, 200))}\n---\n${content}`
              void apply(() => saveSkill(id, body))
            }}
          />
        </View>
      </BottomCard>
    </>
  )
}

const styles = StyleSheet.create({
  content: { padding: 16, gap: 18 },
  item: { flexDirection: "row", alignItems: "center", paddingRight: 8 },
  grow: { flex: 1 },
  action: { flexDirection: "row", paddingHorizontal: 16, paddingBottom: 12 },
  inline: { flexDirection: "row", gap: 10 },
  form: { paddingHorizontal: 20, gap: 14 },
  skill: { minHeight: 160, maxHeight: 280 },
  hint: { fontSize: 13, lineHeight: 18 },
})
