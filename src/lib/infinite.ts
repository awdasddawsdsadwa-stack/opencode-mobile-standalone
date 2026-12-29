/**
 * OpenCode Infinite recovery helpers (ported from jekooo/opencode-infinite).
 * Detects free-tier usage/rate limits and rotates HTTPS-capable HTTP proxies
 * for the local standalone opencode server so sessions can resume seamlessly.
 */

export const DEFAULT_PROXY_LIST_URL =
  "https://api.proxyscrape.com/v4/free-proxy-list/get?request=display_proxies&protocol=http&ssl=yes&timeout=5000&proxy_format=protocolipport&format=text"

export const FALLBACK_PROXY_LIST_URLS: readonly string[] = [
  "https://raw.githubusercontent.com/TheSpeedX/PROXY-List/master/http.txt",
  "https://raw.githubusercontent.com/monosans/proxy-list/main/proxies/http.txt",
  "https://cdn.jsdelivr.net/gh/proxifly/free-proxy-list@main/proxies/protocols/http/data.txt",
  "https://proxylist.geonode.com/api/proxy-list?limit=150&page=1&sort_by=lastChecked&sort_type=desc&protocols=http%2Chttps",
]

const PAT_NOOP =
  /context_length_exceeded|maximum context length|context window|invalid_api_key|authentication_error|model_not_found/i

const PAT_ROTATE =
  /usage limit|quota exceeded|free[- ]tier|daily limit|monthly limit|credit balance|insufficient_quota|billing/i

const PAT_ASK =
  /rate limit|rate_limit_exceeded|too many requests|status(Code)?[=: ]*429|HTTP 429/i

export type ErrorRecoveryAction = "rotate" | "ask" | "noop"

export function classifyOpenCodeError(message: string): ErrorRecoveryAction {
  if (!message) return "noop"
  if (PAT_NOOP.test(message)) return "noop"
  if (PAT_ROTATE.test(message)) return "rotate"
  if (PAT_ASK.test(message)) return "ask"
  return "noop"
}

export const classifyInfiniteError = classifyOpenCodeError

export function parseProxyList(raw: string): string[] {
  const seen = new Set<string>()
  const out: string[] = []
  const trimmedRaw = raw.trim()
  if (!trimmedRaw) return out

  // Support Geonode JSON format: { data: [{ ip: "...", port: "8080" }] }
  if (trimmedRaw.startsWith("{")) {
    try {
      const parsed = JSON.parse(trimmedRaw) as { data?: Array<{ ip?: string; port?: string | number }> }
      if (Array.isArray(parsed.data)) {
        for (const item of parsed.data) {
          if (!item?.ip || !item?.port) continue
          const candidate = `http://${item.ip}:${item.port}`
          if (!seen.has(candidate)) {
            seen.add(candidate)
            out.push(candidate)
          }
        }
        return out
      }
    } catch {
      // Fall through to line regex parsing
    }
  }

  for (const line of trimmedRaw.split(/\r?\n/)) {
    const trimmed = line.trim()
    if (!trimmed || trimmed.startsWith("#")) continue
    const match = trimmed.match(/(?:https?:\/\/)?(\d{1,3}(?:\.\d{1,3}){3}:\d{2,5})/i)
    if (!match) continue
    const normalized = `http://${match[1]}`
    if (!seen.has(normalized)) {
      seen.add(normalized)
      out.push(normalized)
    }
  }
  return out
}

function shuffleInPlace<T>(arr: T[]): T[] {
  for (let i = arr.length - 1; i > 0; i--) {
    const j = Math.floor(Math.random() * (i + 1))
    const tmp = arr[i]
    arr[i] = arr[j]
    arr[j] = tmp
  }
  return arr
}

async function fetchOneList(url: string, timeoutMs = 8_000): Promise<string[]> {
  const controller = new AbortController()
  const timer = setTimeout(() => controller.abort(), timeoutMs)
  try {
    const res = await fetch(url, { signal: controller.signal })
    if (!res.ok) return []
    const text = await res.text()
    return parseProxyList(text)
  } catch {
    return []
  } finally {
    clearTimeout(timer)
  }
}

/**
 * Fetches candidate HTTP proxies from the user's custom list + configured URL
 * + curated fallback sources in parallel. Custom proxies always stay first;
 * public proxies are deduplicated and shuffled so rotations don't repeatedly
 * hit the same dead entries at the top of a static list.
 */
export async function fetchProxyCandidates(
  sourceUrl: string = DEFAULT_PROXY_LIST_URL,
  customProxiesRaw: string = "",
  excludeProxies: Iterable<string> = [],
): Promise<string[]> {
  const excluded = new Set(excludeProxies)
  const custom = customProxiesRaw.trim()
    ? parseProxyList(customProxiesRaw).filter((p) => !excluded.has(p))
    : []

  const trimmedSource = sourceUrl.trim()
  if (trimmedSource === "-") {
    return custom
  }

  const urls = Array.from(
    new Set([
      ...(trimmedSource ? [trimmedSource] : [DEFAULT_PROXY_LIST_URL]),
      ...FALLBACK_PROXY_LIST_URLS,
    ]),
  )

  const results = await Promise.all(urls.map((u) => fetchOneList(u)))
  const customSet = new Set(custom)
  const publicSeen = new Set<string>()
  const publicList: string[] = []

  for (const list of results) {
    for (const proxy of list) {
      if (excluded.has(proxy) || customSet.has(proxy) || publicSeen.has(proxy)) continue
      publicSeen.add(proxy)
      publicList.push(proxy)
    }
  }

  shuffleInPlace(publicList)
  return [...custom, ...publicList]
}

export async function probeFastestProxy(
  candidates: string[],
  excludeProxy?: string | null,
  maxToProbe = 12,
): Promise<string | null> {
  const list = candidates.filter((p) => p !== excludeProxy).slice(0, maxToProbe)
  return list[0] ?? null
}
