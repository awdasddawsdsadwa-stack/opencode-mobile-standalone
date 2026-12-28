import { useEffect, useState } from "react"
import { Alert, ScrollView, StyleSheet, Text, View } from "react-native"
import { useSafeAreaInsets } from "react-native-safe-area-context"
import { BottomCard, Button, Field, IconButton, Notice, Row, Section, ToggleRow } from "../src/components/ui"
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
    setAdding(kind)
  }

  const apply = async (action: () => Promise<void>) => {
    try {
      await action()
      setAdding(null)
      setChanged(true)
    } catch (err) {
      Alert.alert("Couldn't save", err instanceof Error ? err.message : String(err))
    }
  }

  const confirmRemove = (what: string, action: () => Promise<void>) =>
    Alert.alert(`Remove ${what}?`, undefined, [
      { text: "Cancel", style: "cancel" },
      { text: "Remove", style: "destructive", onPress: () => void apply(action) },
    ])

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

        <Section title="MCP servers" footer="Extra tools the assistant can call. Every enabled server adds to each request, so keep only what you use.">
          {mcps.map((m) => (
            <View key={m.name} style={styles.item}>
              <View style={styles.grow}>
                <ToggleRow
                  title={m.name === DEVICE_MCP ? "Phone tools" : m.name}
                  subtitle={m.name === DEVICE_MCP ? "Built in. Needs phone access" : m.target}
                  value={m.enabled}
                  onChange={(enabled) => void apply(() => saveMcp(m.name, m.type, m.target, enabled))}
                />
              </View>
              {m.name === DEVICE_MCP ? null : <IconButton icon="trash-outline" size={19} color={theme.textWeak} label={`Remove ${m.name}`} onPress={() => confirmRemove(m.name, () => deleteMcp(m.name))} />}
            </View>
          ))}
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
          <Field label="Name" value={name} onChangeText={setName} />
          <View style={styles.inline}>
            {(["remote", "local"] as const).map((kind) => (
              <View key={kind} style={styles.grow}>
                <Button kind={type === kind ? "primary" : "secondary"} title={kind === "remote" ? "Web address" : "Command"} onPress={() => setType(kind)} />
              </View>
            ))}
          </View>
          <Field label={type === "remote" ? "Address" : "Command"} value={target} onChangeText={setTarget} placeholder={type === "remote" ? "https://example.com/mcp" : "sh /path/to/server.sh"} />
          {type === "local" ? <Text style={[styles.hint, { color: theme.textWeak }]}>Android has no Node or Python built in, so npx and uvx commands don't work here.</Text> : null}
          <Button kind="primary" title="Add" disabled={!name.trim() || !target.trim()} onPress={() => void apply(() => saveMcp(name.trim(), type, target.trim(), true))} />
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
  inline: { flexDirection: "row", gap: 10 },
  form: { paddingHorizontal: 20, gap: 14 },
  skill: { minHeight: 160, maxHeight: 280 },
  hint: { fontSize: 13, lineHeight: 18 },
})
