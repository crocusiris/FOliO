// 只把分享文案中的单个地址发给服务端。分 P、短链跳转和公网地址检查由服务端负责。
export function parseVideoLink(input) {
  let text = input.trim()
  if (!text || text.length > 8192) return null
  if (/^(BV[a-z0-9]{10}|av\d+)$/i.test(text)) text = 'https://www.bilibili.com/video/' + text
  const links = text.match(/https?:\/\/[^\s<>"“”【】。，！？；、（）]+/gi)
  if (links?.length > 1) return null
  if (links && links[0] !== text) text = links[0].replace(/[.,;!?)\]》]+$/, '')
  if (!text.includes('://')) text = 'https://' + text
  try {
    const url = new URL(text)
    if (!['http:', 'https:'].includes(url.protocol) || !url.hostname.includes('.') ||
        url.username || url.password || text.includes('\\')) return null
    return url
  } catch {
    return null
  }
}
