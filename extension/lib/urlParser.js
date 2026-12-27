/** 自动抓取和时间戳定位只解析完整地址，手动分享文案由 normalizeHttpUrl 提取。 */
function toUrl(raw) {
  const text = String(raw || '').trim()
  if (!text || text.length > 8192 || text.includes('\\')) return null
  try {
    const url = new URL(text.includes('://') ? text : 'https://' + text)
    if (!['http:', 'https:'].includes(url.protocol) || !url.hostname.includes('.') ||
        url.username || url.password) return null
    return url
  } catch {
    return null
  }
}

const BILI_HOST = /^(?:(?:www\.|m\.)?bilibili\.com|b23\.tv)$/
const YOUTUBE_HOST = /^(?:(?:www\.|m\.|music\.)?youtube\.com|www\.youtube-nocookie\.com)$/

/**
 * 严格识别「当前标签页是否是可提交给后端 yt-dlp 的视频页」。
 * 返回 { ok: true, url } 或 { ok: false }；url 保留原始查询参数，
 * 由后端 yt-dlp 自行解析（清晰度、分 P 等参数都交给它处理）。
 */
export function parseVideoUrl(rawUrl) {
  const url = toUrl(rawUrl)
  if (!url) return { ok: false }

  if (url.hostname === 'b23.tv' || url.hostname === 'v.douyin.com') {
    return /^\/[\w-]+\/?$/.test(url.pathname) ? { ok: true, url: url.href } : { ok: false }
  }
  if (/^(www\.)?douyin\.com$/.test(url.hostname)) {
    const ids = url.searchParams.getAll('modal_id')
    const valid = /^\/video\/\d{1,24}\/?$/.test(url.pathname) || (ids.length === 1 && /^\d{1,24}$/.test(ids[0]))
    return valid ? { ok: true, url: url.href } : { ok: false }
  }
  return identity(url) ? { ok: true, url: url.href } : { ok: false }
}

/**
 * 手动粘贴兜底：后端 yt-dlp 支持大量站点，这里只做最基本的 http/https 校验，
 * 不做站点白名单限制。
 */
export function isValidHttpUrl(rawUrl) {
  return normalizeHttpUrl(rawUrl) !== null
}

/** 校验与提交使用同一个规范化结果，避免无协议链接通过校验后仍以原文提交。 */
export function normalizeHttpUrl(rawUrl) {
  let text = String(rawUrl || '').trim()
  if (text.length > 8192) return null
  if (/^(BV[a-z0-9]{10}|av\d+)$/i.test(text)) text = 'https://www.bilibili.com/video/' + text
  const links = text.match(/https?:\/\/[^\s<>"“”【】。，！？；、（）]+/gi)
  if (links?.length > 1) return null
  if (links && links[0] !== text) text = links[0].replace(/[.,;!?)\]》]+$/, '')
  return toUrl(text)?.href ?? null
}

/**
 * 视频身份：把同一视频的不同写法（带/不带查询参数、短链域名差异）归一成同一个键。
 * 无法确定身份时返回 null —— 调用方据此拒绝操作，避免在错误的页面上跳转。
 * b23.tv 短链需要发请求才能展开，这里不做解析，一律视为无法判定。
 */
export function videoKey(rawUrl) {
  const url = toUrl(rawUrl)
  return url ? identity(url) : null
}

function identity(url) {
  if (BILI_HOST.test(url.hostname)) {
    if (url.hostname.endsWith('b23.tv')) return null
    const match = /^\/video\/(BV[a-z0-9]{10}|av\d+)\/?$/i.exec(url.pathname)
    const parts = url.searchParams.getAll('p')
    if (parts.length > 1 || (parts.length && !/^[1-9][0-9]{0,8}$/.test(parts[0]))) return null
    const part = Number(parts[0] || 1)
    if (!match) return null
    // BV 编码大小写敏感，且分 P 对应不同视频内容；只忽略追踪/时间参数。
    const id = match[1].slice(0, 2).toLowerCase() + match[1].slice(2)
    return `bilibili:${id}:p${part}`
  }
  if (YOUTUBE_HOST.test(url.hostname)) {
    if (url.searchParams.getAll('v').length > 1) return null
    const id = url.pathname === '/watch'
      ? url.searchParams.get('v')
      : /^\/(?:shorts|live|embed)\/([\w-]+)\/?$/.exec(url.pathname)?.[1]
    return id && /^[\w-]{11}$/.test(id) ? `youtube:${id}` : null
  }
  if (url.hostname === 'youtu.be') {
    const id = /^\/([\w-]{11})\/?$/.exec(url.pathname)?.[1]
    return id ? `youtube:${id}` : null
  }
  return null
}

/** 判断两个地址是否是同一个视频；任一方无法判定时返回 false。 */
export function isSameVideo(left, right) {
  const leftKey = videoKey(left)
  return leftKey !== null && leftKey === videoKey(right)
}

/**
 * 给视频地址附加起播时间。B 站与 YouTube 都用 t 参数，但 YouTube 要求带单位后缀。
 * 无法解析时返回 null，调用方应放弃跳转。
 */
export function withTimestamp(rawUrl, seconds) {
  const url = toUrl(rawUrl)
  if (!url || !Number.isFinite(seconds) || Math.abs(seconds) > Number.MAX_SAFE_INTEGER) return null
  const offset = Math.max(0, Math.floor(seconds))
  const needsUnit = YOUTUBE_HOST.test(url.hostname) || url.hostname === 'youtu.be'
  url.searchParams.set('t', needsUnit ? `${offset}s` : String(offset))
  return url.href
}

// 标题只能来自匹配的标签页。粘贴其他地址后，退回到站点与来源类型。
export function sourcePreview(rawUrl, tab) {
  const url = normalizeHttpUrl(rawUrl)
  if (!url) return { source: 'B 站 · YouTube · 抖音', title: '导入视频' }

  const { hostname, searchParams } = new URL(url)
  const current = tab && (url === tab.url || isSameVideo(url, tab.url))
  const title = current && tab.title?.trim()
  let source = hostname
  if (BILI_HOST.test(hostname)) {
    source = 'B 站'
    const part = searchParams.get('p')
    if (part && /^[1-9]\d{0,8}$/.test(part)) source += ' · P' + part
  } else if (YOUTUBE_HOST.test(hostname) || hostname === 'youtu.be') {
    source = 'YouTube'
  } else if (/^(?:www\.|v\.)?douyin\.com$/.test(hostname)) {
    source = '抖音'
  }

  return { source, title: title || (current ? '当前标签页的视频' : '从链接导入视频') }
}
