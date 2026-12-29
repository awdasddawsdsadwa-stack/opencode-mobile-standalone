import { test } from "node:test"
import assert from "node:assert/strict"
import { isServiceProblem, voiceAttempts } from "./speech-errors.ts"

test("every voice service on the phone gets a try, Google's first after the default", () => {
  assert.deepEqual(voiceAttempts(["com.maker.voice", "com.google.android.tts", "com.google.android.tts"]), [
    { continuous: true },
    { service: "com.google.android.tts", continuous: false },
    { service: "com.maker.voice", continuous: false },
  ])
  assert.deepEqual(voiceAttempts([]), [{ continuous: true }])
})

test("a broken service moves on, silence and refusal do not", () => {
  for (const code of ["client", "service-not-allowed", "language-not-supported", "network", "busy", "audio-capture", "unknown"]) assert.ok(isServiceProblem(code), code)
  for (const code of ["no-speech", "aborted", "speech-timeout", "not-allowed"]) assert.ok(!isServiceProblem(code), code)
})
