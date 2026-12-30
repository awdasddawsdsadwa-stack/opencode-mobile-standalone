/** Ask a model server on the user's own computer. Throws with a reason to show. */
export async function askPc(url: string, key: string, body?: unknown, timeoutMs = 8000): Promise<unknown> {
  const controller = new AbortController()
  const timer = setTimeout(() => controller.abort(), timeoutMs)
  try {
    const res = await fetch(url, {
      signal: controller.signal,
      method: body ? "POST" : "GET",
      headers: { ...(body ? { "Content-Type": "application/json" } : {}), ...(key ? { Authorization: `Bearer ${key}` } : {}) },
      body: body ? JSON.stringify(body) : undefined,
    })
    if (res.status === 401 || res.status === 403) throw new Error("It wants an API key. Fill it in and try again.")
    if (!res.ok) throw new Error(`It answered with an error (${res.status}).`)
    return await res.json()
  } finally {
    clearTimeout(timer)
  }
}
