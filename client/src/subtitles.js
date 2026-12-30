export function normalizeSegments(raw, durationSeconds = 0) {
  if (!Array.isArray(raw)) return []
  const limit = Number.isFinite(durationSeconds) && durationSeconds > 0
    ? Math.round(durationSeconds * 1000) : Infinity
  const ranges = new Map()
  for (const segment of raw) {
    if (typeof segment?.text !== 'string') continue
    const { startMs, endMs } = segment
    if (!Number.isSafeInteger(startMs) || !Number.isSafeInteger(endMs)
      || startMs < 0 || startMs >= limit || endMs <= startMs) continue
    const text = segment.text.replace(/[\s\x00-\x1f]+/g, ' ').trim()
    if (!text) continue
    // ASR without sentence timing can return several phrases sharing one chunk.
    const end = Math.min(endMs, limit)
    const key = `${startMs}:${end}`
    if (!ranges.has(key)) ranges.set(key, { startMs, endMs: end, lines: new Set() })
    ranges.get(key).lines.add(text)
  }
  return Array.from(ranges.values(), ({ startMs, endMs, lines }) => ({
    startMs, endMs, text: [...lines].join('\n')
  })).sort((a, b) => a.startMs - b.startMs)
}

function timestamp(ms, separator) {
  const seconds = Math.floor(ms / 1000)
  const parts = [Math.floor(seconds / 3600), Math.floor(seconds / 60) % 60, seconds % 60]
  return parts.map(n => String(n).padStart(2, '0')).join(':') + separator + String(ms % 1000).padStart(3, '0')
}

function cueText(text, vtt) {
  if (vtt) return text.replaceAll('&', '&amp;').replaceAll('<', '&lt;').replaceAll('>', '&gt;')
  // SRT players differ on entity decoding. Keep markup and ASS overrides literal.
  return text.replaceAll('<', '＜').replaceAll('>', '＞').replaceAll('{\\', '｛\\')
}

// Split at speech boundaries so players that show one cue at a time retain
// both voices during overlaps, including a short line nested in a longer one.
export function formatSubtitles(segments, format) {
  if (format !== 'srt' && format !== 'vtt') throw new RangeError('不支持的字幕格式')
  const vtt = format === 'vtt'
  const separator = vtt ? '.' : ','
  const events = segments.flatMap(segment => [
    { time: segment.startMs, segment }, { time: segment.endMs, segment }
  ]).sort((a, b) => a.time - b.time)
  const active = new Set()
  const cues = []
  let start = 0
  for (const { time, segment } of events) {
    if (time > start && active.size) {
      const index = vtt ? '' : `${cues.length + 1}\n`
      const range = `${timestamp(start, separator)} --> ${timestamp(time, separator)}`
      const text = Array.from(active, item => item.text).join('\n')
      cues.push(`${index}${range}\n${cueText(text, vtt)}\n`)
    }
    if (time === segment.startMs) active.add(segment)
    else active.delete(segment)
    start = time
  }
  return (vtt ? 'WEBVTT\n\n' : '') + cues.join('\n')
}
