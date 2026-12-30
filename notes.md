- Sign in with ChatGPT to use your plan, under AI providers > OpenAI. It opens OpenAI's own page, so the app never sees your password
- Browser sign-in for other providers that offer it

Also new since 0.5.2:
- Upgraded egress and IP rotation: Auto, WARP, Mobile Data (Airplane mode via Device Shell), and verified HTTPS Proxy modes.
- Added native concurrent HTTPS proxy verifier (ProxyProbe.kt) checking Cloudflare trace for real TLS tunneling, latency, and exit IP.
- Expanded proxy discovery to multiple public HTTPS sources in parallel with dead-proxy cooldowns and exhausted exit-IP tracking.
- Added local WARP proxy URL setting (default 127.0.0.1:40000), Restart WARP, and Reset WARP (pm clear + relaunch) via Device Shell.
- Airplane mode always switches itself off again, and is only used on mobile data.
- Resetting WARP asks first, since it erases that app's data.
- Finishing dictation no longer starts another voice service.

**Install:** download `opencode-mobile-0.5.4-arm64.apk` below and open it on your phone (ARM64, Android 7 or later). It installs over earlier versions and keeps your chats.
