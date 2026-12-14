const API_BASE = (import.meta.env?.VITE_API_BASE_URL || '').replace(/\/$/, '')
const TOKEN_KEY = 'authToken'
let sessionRevision = 0

/** Capture both local login changes and tokens changed by another tab. */
export function captureAuthSession() {
  const token = localStorage.getItem(TOKEN_KEY)
  const revision = sessionRevision
  return () => revision === sessionRevision && token === localStorage.getItem(TOKEN_KEY)
}

export function hasAuthToken() {
  return Boolean(localStorage.getItem(TOKEN_KEY))
}

export function setAuthToken(token) {
  if (!token) throw new Error('登录接口未返回有效令牌')
  localStorage.setItem(TOKEN_KEY, token)
  sessionRevision += 1
}

export function clearAuthToken() {
  localStorage.removeItem(TOKEN_KEY)
  sessionRevision += 1
}

/**
 * 后端已统一响应体为 { code, message, data }（code === 0 表示成功；业务码放 body，
 * HTTP 状态只表达传输语义）。为了不让每个调用点都去关心这层信封，这里集中解包：
 *
 *   res.json()  ->  信封里的 data（数组 / 对象 / 字符串原样返回）
 *   res.text()  ->  成功时是 data 的文本形式；失败时是 message，
 *                   让现有的 `throw new Error(await res.text())` 直接拿到可读文案
 *   res.ok / res.status / res.headers  ->  保持原始 HTTP 语义（202 受理仍然 ok）
 *
 * 重要：只对 application/json 响应解包。SSE（text/event-stream，taskEvents.js 依赖
 * response.body 流式读取）和音频下载等非 JSON 响应必须原样透传——一旦在这里把 body
 * 读掉，流式传输会直接失效。
 */
// 以 code + message 判定信封，刻意不依赖 data 键：错误响应的 data 恒为 null，
// 若后端将来配置了 non_null 序列化（data 键被省略），依赖 data 会让所有错误响应
// 退回透传，用户就会看到整串原始 JSON。
function isEnvelope(payload) {
  return payload !== null
    && typeof payload === 'object'
    && !Array.isArray(payload)
    && typeof payload.code === 'number'
    && 'message' in payload
}

/** 把 data 转成文本：字符串直接用，空值给空串，其余序列化。 */
function dataAsText(data) {
  if (data === null || data === undefined) return ''
  return typeof data === 'string' ? data : JSON.stringify(data)
}

function unwrap(response, envelope) {
  const payload = envelope.data ?? null

  return {
    ok: response.ok,
    status: response.status,
    statusText: response.statusText,
    headers: response.headers,
    redirected: response.redirected,
    url: response.url,
    json: async () => payload,
    text: async () => (response.ok ? dataAsText(payload) : (envelope.message || '')),
    raw: response
  }
}

export async function apiRequest(path, options = {}) {
  const headers = new Headers(options.headers || {})
  const token = localStorage.getItem(TOKEN_KEY)
  const isCurrentSession = captureAuthSession()
  if (token) headers.set('Authorization', `Bearer ${token}`)

  let response
  try {
    response = await fetch(`${API_BASE}${path}`, { ...options, headers })
  } catch (error) {
    if (error?.name === 'AbortError') throw error
    throw new Error('无法连接后端服务，请确认后端已启动且地址配置正确', { cause: error })
  }
  if (response.status === 401 && token && isCurrentSession() && !path.startsWith('/user/')) {
    clearAuthToken()
    window.dispatchEvent(new Event('auth-expired'))
  }

  // 非 JSON（SSE / 音频流 / 空响应）原样返回，绝不触碰 body。
  const contentType = response.headers.get('content-type') || ''
  if (!contentType.includes('application/json')) return response

  let envelope
  try {
    envelope = await response.clone().json()
  } catch {
    // 声明是 JSON 却解析不了（例如空 body），退回原始响应交给调用方处理。
    return response
  }
  if (!isEnvelope(envelope)) return response

  return unwrap(response, envelope)
}

/** 解析一帧 SSE：返回 { event, data }，data 按 JSON 解析；没有 data 行时返回 null。 */
export function parseSseFrame(frame) {
  let event = 'message'
  const lines = []
  for (const line of frame.split(/\r?\n/)) {
    if (line.startsWith('event:')) event = line.slice(6).trim()
    else if (line.startsWith('data:')) lines.push(line.slice(5).replace(/^ /, ''))
  }
  if (!lines.length) return null
  const raw = lines.join('\n')
  try {
    return { event, data: JSON.parse(raw) }
  } catch {
    return { event, data: raw }
  }
}

/**
 * 以 fetch 读取带事件名的 SSE（EventSource 不支持 POST 和自定义鉴权头）。
 * handlers 以事件名为键；handler 抛出的异常会中止读取并向上抛出。
 */
export async function streamRequest(path, { method = 'POST', body, headers, signal } = {}, handlers = {}) {
  const response = await apiRequest(path, { method, body, headers, signal })
  if (!response.ok) {
    throw new Error((await response.text()) || `请求失败（HTTP ${response.status}）`)
  }
  const contentType = response.headers.get('content-type') || ''
  if (!contentType.includes('text/event-stream') || !response.body) {
    throw new Error('服务端没有返回流式响应，请确认后端已升级')
  }
  const reader = response.body.getReader()
  const decoder = new TextDecoder()
  let buffer = ''
  const cancel = () => { reader.cancel().catch(() => {}) }
  signal?.addEventListener('abort', cancel, { once: true })
  try {
    while (true) {
      const { value, done } = await reader.read()
      if (signal?.aborted) throw new DOMException('流式请求已中止', 'AbortError')
      buffer += decoder.decode(value || new Uint8Array(), { stream: !done })
      const frames = buffer.split(/\r?\n\r?\n/)
      buffer = done ? '' : frames.pop() || ''
      for (const frame of frames) {
        const parsed = parseSseFrame(frame)
        if (parsed) handlers[parsed.event]?.(parsed.data)
      }
      if (done) return
    }
  } finally {
    signal?.removeEventListener('abort', cancel)
    await reader.cancel().catch(() => {})
    reader.releaseLock()
  }
}
