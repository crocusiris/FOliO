// Index the normalized, start-sorted track once. An earlier speaker can still
// be talking after a shorter, overlapping utterance ends.
export function speechLookup(segments) {
  let latestEnd = 0
  const ends = segments.map(({ endMs }) => (latestEnd = Math.max(latestEnd, endMs)))
  return seconds => {
    if (!Number.isFinite(seconds) || seconds < 0) return -1
    const ms = Math.round(seconds * 1000)
    let left = 0
    let right = segments.length
    while (left < right) {
      const mid = Math.floor((left + right) / 2)
      if (segments[mid].startMs <= ms) left = mid + 1
      else right = mid
    }
    for (let i = left - 1; i >= 0 && ends[i] > ms; i--) {
      if (segments[i].endMs > ms) return i
    }
    return -1
  }
}

// With no report yet, show speech on the timeline. Zooming exposes shorter
// phrases without creating thousands of tiny controls for a long recording.
export function groupSpeech(segments, duration, width) {
  if (!width || !duration) return []
  const minSpacingMs = 64 * duration * 1000 / width
  const groups = []
  for (const segment of segments) {
    const last = groups.at(-1)
    if (last && (segment.startMs < last.endMs || segment.startMs - last.startMs < minSpacingMs)) {
      last.endMs = Math.max(last.endMs, segment.endMs)
    } else {
      groups.push({ ...segment })
    }
  }
  return groups
}

// Odd parts are literal matches. Vue renders both matched and unmatched text
// without interpreting ASR output or search input as HTML.
export function transcriptRows(segments, content, query) {
  const entries = segments.length ? segments : content.split(/\r?\n/).filter(line => line.trim()).map(text => ({ text }))
  const term = query.trim()
  const matcher = term && new RegExp('(' + term.replace(/[.*+?^{}$()|[\]\\]/g, '\\$&') + ')', 'iu')
  const rows = []
  entries.forEach(({ text, startMs }, index) => {
    const parts = matcher ? text.split(matcher) : [text]
    if (!matcher || parts.length > 1) rows.push({ index, startMs, parts })
  })
  return rows
}
