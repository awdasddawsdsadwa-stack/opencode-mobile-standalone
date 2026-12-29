import { useState, useCallback, useRef, useEffect } from "react"
import { Platform } from "react-native"
import { ExpoSpeechRecognitionModule, useSpeechRecognitionEvent } from "expo-speech-recognition"
import { deviceLocaleTags } from "./i18n/config"
import StandaloneRuntime from "../../modules/standalone-runtime"
import { isBenignSpeechError, isServiceProblem, voiceAttempts, type VoiceAttempt } from "./speech-errors"

interface SpeechState {
  listening: boolean
  transcript: string
  error: string | null
}

interface SpeechActions {
  start: () => Promise<void>
  stop: () => void
  cancel: () => void
}

export function useSpeech(onResult: (text: string) => void): SpeechState & SpeechActions {
  const [listening, setListening] = useState(false)
  const [transcript, setTranscript] = useState("")
  const [error, setError] = useState<string | null>(null)
  const pending = useRef("")
  // The events below are app-wide, and more than one composer can be mounted
  // (home stays under an open chat). Only the one that started listens.
  const mine = useRef(false)

  useSpeechRecognitionEvent("start", () => {
    if (!mine.current) return
    setListening(true)
    setError(null)
    setTranscript("")
    pending.current = ""
  })

  // Voice services still to try, and whether the last one just failed.
  const attempts = useRef<VoiceAttempt[]>([])
  const failed = useRef(false)
  /** The user is done, so a service that fails now is not a reason to start another one. */
  const stopped = useRef(false)

  const listen = () => {
    const attempt = attempts.current.shift()
    if (!attempt) return void askPhone()
    failed.current = false
    ExpoSpeechRecognitionModule.start({
      // Another service gets its own language: the first may have failed over ours.
      ...(attempt.service ? { androidRecognitionServicePackage: attempt.service } : { lang: deviceLocaleTags()[0] ?? "en-US" }),
      interimResults: true,
      continuous: attempt.continuous,
    } as Parameters<typeof ExpoSpeechRecognitionModule.start>[0])
  }

  /** No service works from inside the app. The phone's own voice pop-up often still does. */
  const askPhone = async () => {
    mine.current = false
    setListening(false)
    if (!StandaloneRuntime) return setError("unavailable")
    try {
      const words = await StandaloneRuntime.dictate()
      if (words?.trim()) onResult(words.trim())
    } catch {
      setError("unavailable")
    }
  }

  useSpeechRecognitionEvent("end", () => {
    if (!mine.current) return
    if (failed.current && !stopped.current) return listen()
    mine.current = false
    setListening(false)
    // Deliver final transcript
    if (pending.current.trim()) {
      onResult(pending.current.trim())
    }
    setTranscript("")
    pending.current = ""
  })

  useSpeechRecognitionEvent("result", (event) => {
    if (!mine.current) return
    const text = event.results[0]?.transcript || ""
    pending.current = text
    setTranscript(text)
  })

  useSpeechRecognitionEvent("error", (event) => {
    if (!mine.current) return
    // "no-speech" and "aborted" aren't failures — see src/lib/speech-errors.ts.
    // These events are module-global: another screen's cleanup abort() lands
    // here too, and alerting on it blamed voice input the user never used.
    if (isBenignSpeechError(event.error)) {
      setListening(false)
      return
    }
    if (isServiceProblem(event.error) && !pending.current) {
      failed.current = true
      return
    }
    if (event.error === "speech-timeout") return setListening(false)
    setError(event.error)
    setListening(false)
  })

  const start = useCallback(async () => {
    const result = await ExpoSpeechRecognitionModule.requestPermissionsAsync()
    if (!result.granted) {
      setError("not-allowed")
      return
    }
    setError(null)
    setTranscript("")
    // The service can take seconds to report that it started. Show the tap right away.
    setListening(true)
    mine.current = true
    stopped.current = false
    attempts.current = voiceAttempts(Platform.OS === "android" ? ExpoSpeechRecognitionModule.getSpeechRecognitionServices() : [])
    listen()
  }, [onResult])

  const stop = useCallback(() => {
    stopped.current = true
    ExpoSpeechRecognitionModule.stop()
  }, [])

  const cancel = useCallback(() => {
    pending.current = ""
    attempts.current = []
    failed.current = false
    ExpoSpeechRecognitionModule.abort()
    setListening(false)
    setTranscript("")
  }, [])

  // Stop the native recognition session when the screen unmounts — otherwise
  // the mic stays hot in the background. abort() is NOT a no-op when idle:
  // Android emits a global "aborted" error event, which other mounted
  // session screens receive (the back-from-subagent alert). Only abort
  // when this hook actually started listening.
  const listeningRef = useRef(false)
  useEffect(() => {
    listeningRef.current = listening
  }, [listening])
  useEffect(() => {
    return () => {
      if (listeningRef.current) ExpoSpeechRecognitionModule.abort()
    }
  }, [])

  return { listening, transcript, error, start, stop, cancel }
}
