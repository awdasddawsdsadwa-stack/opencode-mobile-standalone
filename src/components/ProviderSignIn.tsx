import { useEffect, useRef, useState } from "react"
import { AppState, Linking, StyleSheet, Text, View } from "react-native"
import { useTranslation } from "react-i18next"
import * as Clipboard from "expo-clipboard"
import { signInCode, type SignInAttempt, type SignInMethod } from "../lib/provider-auth"
import type { Client } from "../lib/sdk"
import { useTheme } from "../stores/theme"
import { Button, Field, Notice } from "./ui"

interface Props {
  client: Client
  providerID: string
  methods: SignInMethod[]
  /** The engine has the sign-in. */
  onDone: () => void
}

const messageOf = (err: unknown) => (err instanceof Error ? err.message : String(err))

/**
 * Sign in on the provider's own page, in the browser. The password never comes
 * near this app: the engine waits for the page to send it a token.
 */
export function ProviderSignIn({ client, providerID, methods, onDone }: Props) {
  const theme = useTheme()
  const { t } = useTranslation()
  const [attempt, setAttempt] = useState<SignInAttempt | null>(null)
  const [starting, setStarting] = useState<string | null>(null)
  const [error, setError] = useState<string | null>(null)
  const [pasted, setPasted] = useState("")
  const [sending, setSending] = useState(false)
  const done = useRef(onDone)
  useEffect(() => {
    done.current = onDone
  }, [onDone])

  const code = attempt ? signInCode(attempt.instructions) : null

  const start = async (method: SignInMethod) => {
    setStarting(method.id)
    setError(null)
    setPasted("")
    try {
      const next = await client.provider.signIn(providerID, method.id)
      setAttempt(next)
      // With a code to type over, let the user see it before the page covers it.
      if (!signInCode(next.instructions)) await Linking.openURL(next.url)
    } catch (err) {
      setError(messageOf(err))
    } finally {
      setStarting(null)
    }
  }

  useEffect(() => {
    if (!attempt) return
    let over = false
    let asking = false
    const finish = () => {
      over = true
      setAttempt(null)
    }
    const look = async () => {
      if (over || asking) return
      asking = true
      try {
        const now = await client.provider.signInStatus(providerID, attempt.attemptID)
        if (over) return
        if (now.status === "complete") {
          finish()
          done.current()
        } else if (now.status !== "pending") {
          finish()
          setError(now.message || t("providers.signInExpired"))
        }
      } catch {
        // The engine can be busy for a moment. It stays the judge of when time is up.
        if (!over && Date.now() > attempt.expires) {
          finish()
          setError(t("providers.signInExpired"))
        }
      } finally {
        asking = false
      }
    }
    const timer = setInterval(() => void look(), 2000)
    // Back from the browser: don't make them wait for the next round.
    const sub = AppState.addEventListener("change", (state) => {
      if (state === "active") void look()
    })
    return () => {
      clearInterval(timer)
      sub.remove()
      if (!over) void client.provider.cancelSignIn(providerID, attempt.attemptID).catch(() => {})
      over = true
    }
  }, [attempt, client, providerID, t])

  const sendPasted = async () => {
    if (!attempt) return
    setSending(true)
    try {
      await client.provider.completeSignIn(providerID, attempt.attemptID, pasted.trim())
    } catch (err) {
      setError(messageOf(err))
    } finally {
      setSending(false)
    }
  }

  if (attempt) {
    return (
      <View style={styles.stack}>
        {code ? (
          <>
            <Text style={[styles.text, { color: theme.textBase }]}>{t("providers.enterCode")}</Text>
            <Text style={[styles.code, { color: theme.textStrong }]} selectable testID="sign-in-code">
              {code}
            </Text>
          </>
        ) : (
          <Text style={[styles.text, { color: theme.textBase }]}>{t("providers.finishInBrowser")}</Text>
        )}
        {error ? <Notice kind="error">{error}</Notice> : null}
        <Button
          kind="primary"
          icon="open-outline"
          title={code ? t("providers.copyAndOpen") : t("providers.openAgain")}
          onPress={() => void (code ? Clipboard.setStringAsync(code) : Promise.resolve()).then(() => Linking.openURL(attempt.url)).catch((err) => setError(messageOf(err)))}
          testID="sign-in-open"
        />
        {attempt.paste ? (
          <>
            <Field label={t("providers.pasteAddress")} value={pasted} onChangeText={setPasted} testID="sign-in-paste" />
            {pasted.trim() ? <Button title={t("providers.connect")} busy={sending} onPress={() => void sendPasted()} /> : null}
          </>
        ) : null}
        <Button title={t("common.cancel")} onPress={() => setAttempt(null)} testID="sign-in-cancel" />
      </View>
    )
  }

  return (
    <View style={styles.stack}>
      {error ? <Notice kind="error">{error}</Notice> : null}
      {methods.map((method, i) => (
        <View key={method.id} style={styles.method}>
          <Button
            kind={i === 0 ? "primary" : "secondary"}
            title={t(`providers.methods.${method.id}.title`, { defaultValue: method.label })}
            busy={starting === method.id}
            disabled={starting !== null}
            onPress={() => void start(method)}
            testID={`sign-in-${method.id}`}
          />
          <Text style={[styles.hint, { color: theme.textWeak }]}>{t(`providers.methods.${method.id}.hint`, { defaultValue: "" })}</Text>
        </View>
      ))}
    </View>
  )
}

const styles = StyleSheet.create({
  stack: { gap: 12 },
  method: { gap: 4 },
  text: { fontSize: 14, lineHeight: 20 },
  hint: { fontSize: 13, lineHeight: 18, textAlign: "center" },
  code: { fontSize: 30, fontWeight: "600", letterSpacing: 2, textAlign: "center", paddingVertical: 4 },
})
