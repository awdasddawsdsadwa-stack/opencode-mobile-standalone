# OpenCode Mobile
React Native/Expo app (cc.agentlabs.opencode). Scripts and layout: package.json, app/, src/.
Verify: npm run typecheck && npm test
Invariants: node scripts/check-agent-text.mjs

- Android runtime: modules/standalone-runtime. AgentEnvironment, DeviceTools, BridgeHttp and LocalShell have no Android APIs, so they can be unit tested on a JVM.
- Text the on-device model reads lives in AgentEnvironment.kt and DeviceTools.kt. It is sent with every request: keep it short and test it.
- Support opencode 1.x and 2.x (sdk-v1.ts, sdk.ts). Tool names and arguments differ; go through src/lib/tool-summary.ts.
- UI: use src/components/ui.tsx and theme tokens. No hardcoded colours; check light and dark.
- New strings go in all four files in src/lib/i18n.
