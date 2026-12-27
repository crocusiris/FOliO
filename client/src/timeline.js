export function clock(seconds) {
  const value = Number.isFinite(seconds) ? Math.max(0, Math.floor(seconds)) : 0
  const fields = [Math.floor(value / 60) % 60, value % 60]
  if (value >= 3600) fields.unshift(Math.floor(value / 3600))
  return fields.map(n => String(n).padStart(2, '0')).join(':')
}

export function sourceLabel(source) {
  const value = String(source).toUpperCase()
  const audio = /ASR|语音/.test(value)
  const frame = /OCR|画面/.test(value)
  if (audio && frame) return '语音 + 画面'
  if (audio) return '语音'
  if (frame) return '画面'
  return '原片'
}

// Older servers only send AnalysisResult.toMarkdown(). Never parse code or follow-up answers as clips.
function legacyEvidence(markdown) {
  const report = markdown.split('\n\n## 追问\n', 1)[0]
  const section = report.split('\n## 视频证据\n')[1]?.split('\n## ')[0] || ''
  return section.split('\n').flatMap(line => {
    const match = /^- \[(\d+):([0-5]\d)\]\s+([^：:]+)[：:]\s*(.*)$/.exec(line)
    if (!match) return []
    return [{ timestampMs: (Number(match[1]) * 60 + Number(match[2])) * 1000, source: match[3], content: match[4] }]
  })
}

export function timelineClips(evidence, markdown = '') {
  const entries = Array.isArray(evidence) && evidence.length ? evidence : legacyEvidence(markdown)
  return entries.filter(item => Number.isSafeInteger(item?.timestampMs) && item.timestampMs >= 0)
    .map(item => {
      const text = String(item.content || '').trim()
      const title = String(item.claim || '').trim() || text.split(/[，。！？；]/)[0] || '原片引用'
      return { seconds: item.timestampMs / 1000, title, text: text === title ? '' : text, source: sourceLabel(item.source) }
    }).sort((a, b) => a.seconds - b.seconds)
}

export function currentClip(clips, time) {
  return clips.findLast(clip => clip.seconds <= time)?.seconds ?? null
}

// A new region starts at each distinct cited instant. Keep tightly spaced references
// accessible via the inspector and previous/next even when labels cannot fit.
export function cueRegions(clips, duration) {
  if (!duration) return []
  const cues = clips.filter((clip, i) => clip.seconds < duration && clip.seconds !== clips[i - 1]?.seconds)
  if (!cues.length) return []
  if (cues[0].seconds > 0) cues.unshift({ seconds: 0, title: '开场' })
  return cues.map((cue, i) => ({ ...cue, end: cues[i + 1]?.seconds ?? duration }))
}

// Label round times at their actual positions. Leave room for the exact end time.
export function rulerTicks(duration, width) {
  if (!(duration > 0)) return [0, 0]
  const gap = duration >= 3600 ? 110 : 84
  const interval = duration * gap / Math.max(width, 1)
  const step = [1, 2, 5, 10, 15, 30, 60, 120, 300, 600, 900, 1800, 3600]
    .find(value => value >= interval) || Math.ceil(interval / 3600) * 3600
  const ticks = [0]
  for (let t = step; t <= duration - interval; t += step) ticks.push(t)
  ticks.push(duration)
  return ticks
}

export function waveformPath(samples, start, end, width) {
  if (!samples.length || width <= 0 || end <= start) return ''
  const lines = []
  const bars = Math.max(1, Math.floor(width / 3))
  const span = (end - start) * samples.length / bars
  for (let i = 0; i < bars; i++) {
    const from = start * samples.length + i * span
    let level = 0
    for (let j = Math.floor(from); j < Math.min(samples.length, Math.ceil(from + span)); j++) {
      level = Math.max(level, samples[j])
    }
    const half = Math.max(1, Math.round(level * .18))
    lines.push(`M${i * 3 + 1} ${20 - half}v${half * 2}`)
  }
  return lines.join('')
}
