import { useState, useCallback, useRef, useEffect } from "react"
import { ExpoSpeechRecognitionModule, useSpeechRecognitionEvent } from "expo-speech-recognition"
import { deviceLocaleTags } from "./i18n/config"
import { isBenignSpeechError } from "./speech-errors"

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

  useSpeechRecognitionEvent("end", () => {
    if (!mine.current) return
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
    setError(event.message || event.error)
    setListening(false)
  })

  const start = useCallback(async () => {
    const result = await ExpoSpeechRecognitionModule.requestPermissionsAsync()
    if (!result.granted) {
      setError("Microphone permission denied")
      return
    }
    mine.current = true
    ExpoSpeechRecognitionModule.start({
      lang: deviceLocaleTags()[0] ?? "en-US",
      interimResults: true,
      continuous: true,
    })
  }, [])

  const stop = useCallback(() => {
    ExpoSpeechRecognitionModule.stop()
  }, [])

  const cancel = useCallback(() => {
    pending.current = ""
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
