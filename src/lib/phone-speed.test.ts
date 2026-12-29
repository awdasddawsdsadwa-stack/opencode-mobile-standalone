import { test } from "node:test"
import assert from "node:assert/strict"
import { calibrationResult, lastTask } from "./phone-speed.ts"

test("the last task says who was slow", () => {
  assert.equal(lastTask({ turns: 3, aiMs: 41_200, phoneMs: 6_540 }), "Last task: the AI thought for 41 s between 3 actions, and the phone needed 6.5 s.")
  assert.equal(lastTask(null), undefined)
})

test("calibration is reported in words", () => {
  const calibration = { readMs: 180, reactionMs: 90, animationMs: 420, corrected: false }
  assert.match(calibrationResult({ skipAnimations: true, calibration }), /saves about 0\.4 s/)
  assert.doesNotMatch(calibrationResult({ skipAnimations: false, calibration }), /Animations/)
  assert.match(calibrationResult({ skipAnimations: false, calibration: { ...calibration, corrected: true } }), /corrected now/)
})
