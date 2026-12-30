import assert from 'node:assert/strict'
import test, { beforeEach } from 'node:test'
import { useAnalysisWorkspace } from './useAnalysisWorkspace.js'
import { clearAuthToken, setAuthToken } from './api.js'

const item = { id: 7, filename: 'sample.mp4' }
const json = data => Response.json({ code: 0, message: 'success', data })
const deferred = () => {
  let resolve
  const promise = new Promise(done => { resolve = done })
  return { promise, resolve }
}

beforeEach(() => {
  const storage = new Map()
  globalThis.localStorage = {
    getItem: key => storage.get(key) ?? null,
    setItem: (key, value) => storage.set(key, value),
    removeItem: key => storage.delete(key)
  }
  setAuthToken('token')
})

function setup(demoMode = false) {
  const starts = []
  const workspace = useAnalysisWorkspace({
    demoMode,
    taskStreams: { has: () => false, start: (...args) => starts.push(args), stopMedia() {} },
    showMessage() {}, refreshMediaList: async () => {}, findMediaItem: () => item
  })
  return { ...workspace, starts }
}

test('late history cannot replace a new submission and old metadata is cleared', async () => {
  const history = deferred()
  globalThis.fetch = async url => {
    if (url.startsWith('/analysis/analysis-status')) return history.promise
    if (url.startsWith('/media/playback')) return json('https://example.com/video.mp4')
    return json(null)
  }
  const workspace = setup()
  const opening = workspace.openAgent(item)
  workspace.sidebar.value.plan = { tasks: ['old plan'] }
  workspace.sidebar.value.evaluation = { criticPassed: true }
  workspace.sidebar.value.feedback = 1
  await workspace.submitAgent()
  history.resolve(json({ state: 'COMPLETED', result: 'old result' }))
  await opening
  assert.equal(workspace.sidebar.value.mode, 'result')
  assert.equal(workspace.sidebar.value.content, '')
  assert.equal(workspace.sidebar.value.evaluation, null)
  assert.equal(workspace.sidebar.value.feedback, null)
  assert.equal(workspace.sidebar.value.plan, null)
  assert.equal(workspace.starts.length, 1)
})

test('a late submission keeps its stream without invalidating the timeline of another video', async () => {
  const submission = deferred()
  const timelineStarted = deferred()
  const timeline = deferred()
  const clips = { waveform: [5, 60], evidence: [{ timestampMs: 128500 }] }
  globalThis.fetch = async url => {
    const { pathname, searchParams } = new URL(url, 'http://localhost')
    if (pathname === '/analysis/ai') return submission.promise
    if (pathname === '/analysis/analysis-status') {
      return json(searchParams.get('id') === '7'
        ? { state: 'NOT_STARTED' }
        : { state: 'COMPLETED', result: 'report B' })
    }
    if (pathname === '/analysis/timeline') {
      timelineStarted.resolve()
      return timeline.promise
    }
    if (pathname === '/analysis/agent-plan') return json({ tasks: ['task B'] })
    return json(null)
  }
  const workspace = setup()
  await workspace.openAgent(item)
  const submitting = workspace.submitAgent()
  workspace.closeSidebar()
  const opening = workspace.openAgent({ id: 8, filename: 'another.mp4' })
  await timelineStarted.promise
  submission.resolve(json(null))
  await submitting
  assert.equal(workspace.starts.length, 1)
  const [id, type, , , onEvent] = workspace.starts[0]
  assert.equal(id, item.id)
  assert.equal(type, 'ai')
  await onEvent({ state: 'COMPLETED', result: 'report A' })
  timeline.resolve(json(clips))
  await opening
  assert.equal(workspace.sidebar.value.mediaId, 8)
  assert.equal(workspace.sidebar.value.content, 'report B')
  assert.deepEqual(workspace.sidebar.value.timeline, clips)
  assert.deepEqual(workspace.sidebar.value.plan, { tasks: ['task B'] })
})

test('a new analysis uses the routed mode for its draft, stream and completed timeline', async () => {
  const clips = { waveform: [90], evidence: [{ timestampMs: 2900 }] }
  let timelineParams
  globalThis.fetch = async url => {
    if (url.startsWith('/analysis/analysis-status')) return json({ state: 'NOT_STARTED' })
    if (url.startsWith('/analysis/route')) return json({ mode: 'REVIEW', reason: '核验' })
    if (url.startsWith('/analysis/timeline')) {
      timelineParams = new URLSearchParams(url.split('?')[1])
      return json(clips)
    }
    return json(null)
  }
  const workspace = setup()
  await workspace.openAgent(item)
  workspace.sidebar.value.analysisMode = 'AUTO'
  workspace.sidebar.value.goal = '  核验结论  '
  await workspace.submitAgent()
  const [, , scope, , onEvent] = workspace.starts[0]
  assert.equal(scope, 'REVIEW:核验结论')
  assert.equal(localStorage.getItem('folio:mode:7'), 'REVIEW')
  assert.equal(localStorage.getItem('folio:goal:7'), '核验结论')
  await onEvent({ state: 'PROCESSING', stage: 'PLANNER' })
  assert.equal(workspace.sidebar.value.stage, 'PLANNER')
  assert.equal(timelineParams, undefined)
  await onEvent({ state: 'COMPLETED', result: 'new report' })
  assert.equal(timelineParams.get('goal'), '核验结论')
  assert.equal(timelineParams.get('mode'), 'REVIEW')
  assert.deepEqual(workspace.sidebar.value.timeline, clips)
  assert.equal(workspace.sidebar.value.content, 'new report')
})

test('logout during submission cannot restart task streams', async () => {
  const submission = deferred()
  globalThis.fetch = async url => url.startsWith('/analysis/ai?')
    ? submission.promise : json({ state: 'NOT_STARTED' })
  const workspace = setup()
  await workspace.openAgent(item)
  const submitting = workspace.submitAgent()
  clearAuthToken()
  workspace.resetWorkspace()
  submission.resolve(json(null))
  await submitting
  assert.equal(workspace.starts.length, 0)
  assert.equal(workspace.sidebar.value.mediaId, null)
})

test('terminal stream errors return the analysis panel to a visible retry state', async () => {
  globalThis.fetch = async () => json({ state: 'NOT_STARTED' })
  const workspace = setup()
  await workspace.openAgent(item)
  await workspace.submitAgent()
  const onError = workspace.starts[0][5]
  onError(new Error('没有权限读取任务'), 1, true)
  assert.equal(workspace.sidebar.value.loading, false)
  assert.equal(workspace.sidebar.value.mode, 'compose')
  assert.equal(workspace.sidebar.value.error, '没有权限读取任务')
})

test('closing an evidence search releases its busy state and discards the late result', async () => {
  const evidence = deferred()
  globalThis.fetch = async url => url.startsWith('/analysis/evidence-search')
    ? evidence.promise : json({ state: 'NOT_STARTED' })
  const workspace = setup()
  await workspace.openAgent(item)
  workspace.sidebar.value.evidenceQuery = 'queue'
  const searching = workspace.searchEvidence()
  workspace.closeSidebar()
  assert.equal(workspace.sidebar.value.evidenceLoading, false)
  evidence.resolve(json([{ snippet: 'late result' }]))
  await searching
  assert.deepEqual(workspace.sidebar.value.evidenceResults, [])
})

test('switching panels while transcription is submitted keeps its background stream', async () => {
  const submission = deferred()
  let submitted
  const started = new Promise(resolve => { submitted = resolve })
  globalThis.fetch = async url => {
    if (url.startsWith('/analysis/transcribe?')) {
      submitted()
      return submission.promise
    }
    return json({ state: 'NOT_STARTED' })
  }
  const workspace = setup()
  const transcribing = workspace.transcribe(item.id)
  await started
  await workspace.openAgent({ id: 8, filename: 'another.mp4' })
  submission.resolve(json(null))
  await transcribing
  assert.equal(workspace.sidebar.value.mediaId, 8)
  assert.equal(workspace.starts.length, 1)
  assert.equal(workspace.starts[0][0], 7)
  assert.equal(workspace.starts[0][1], 'text')
})

const sse = (...frames) => {
  const encoder = new TextEncoder()
  const body = new ReadableStream({
    start(controller) {
      for (const frame of frames) controller.enqueue(encoder.encode(frame))
      controller.close()
    }
  })
  return new Response(body, { headers: { 'content-type': 'text/event-stream' } })
}
const frame = (event, data) => `event:${event}\ndata:${JSON.stringify(data)}\n\n`

async function openCompleted(followUpResponse) {
  globalThis.fetch = async url => {
    if (url.startsWith('/analysis/follow-up/stream')) return followUpResponse()
    if (url.startsWith('/analysis/analysis-status')) return json({ state: 'COMPLETED', result: '## 结论\n原报告' })
    return json(null)
  }
  const workspace = setup()
  await workspace.openAgent(item)
  return workspace
}

test('streamed follow-up tokens append to the report and record citation support', async () => {
  const workspace = await openCompleted(() => sse(
    frame('evidence', [{ startMs: 522000, endMs: 582000 }]),
    frame('token', { text: '用显式栈 ' }),
    // 一个事件被拆在两个网络分片里，解析器必须能拼回来。
    'event:token\ndata:{"text":"[08',
    ':42]"}\n\n',
    frame('done', { citations: [{ label: '[08:42]', supported: true }], supportRate: 1 })
  ))
  workspace.sidebar.value.followUp = '迭代版怎么写？'
  await workspace.submitFollowUp()
  assert.equal(workspace.sidebar.value.content, '## 结论\n原报告\n\n## 追问\n迭代版怎么写？\n\n用显式栈 [08:42]')
  assert.deepEqual(workspace.sidebar.value.followUpMeta, [{ citations: 1, supportRate: 1 }])
  assert.equal(workspace.sidebar.value.followUpLoading, false)
  assert.equal(workspace.sidebar.value.followUp, '')
})

test('a new goal drops old citations, follow-ups and late searches while keeping the media and draft', async () => {
  const workspace = await openCompleted(() => sse(
    frame('token', { text: 'previous answer [00:02]' }),
    frame('done', { citations: [{}], supportRate: 1 })
  ))
  const panel = workspace.sidebar.value
  panel.followUp = 'previous question'
  await workspace.submitFollowUp()
  panel.timeline = { evidence: [{ timestampMs: 2000 }] }
  panel.playbackUrl = 'https://example.com/video.mp4'
  panel.goal = 'original goal'
  panel.analysisMode = 'LEARNING'
  panel.followUp = 'unsent question'
  const evidence = deferred()
  globalThis.fetch = async () => evidence.promise
  panel.evidenceQuery = 'old search'
  const searching = workspace.searchEvidence()
  workspace.startNewAnalysis()
  evidence.resolve(json([{ snippet: 'stale' }]))
  await searching
  assert.equal(panel.mode, 'compose')
  assert.equal(panel.content, '')
  assert.equal(panel.timeline, null)
  assert.equal(panel.followUp, '')
  assert.deepEqual(panel.followUpMeta, [])
  assert.equal(panel.evidenceQuery, '')
  assert.equal(panel.evidenceLoading, false)
  assert.deepEqual(panel.evidenceResults, [])
  assert.equal(panel.playbackUrl, 'https://example.com/video.mp4')
  assert.equal(panel.goal, 'original goal')
  assert.equal(panel.analysisMode, 'LEARNING')
})

test('opening the transcript clears the previous report and keeps the current playback', async () => {
  const workspace = setup(true)
  await workspace.openAgent({ id: 1001, filename: 'demo.mp4' })
  const panel = workspace.sidebar.value
  assert.ok(panel.timeline.evidence.length)
  panel.followUp = 'old question'
  panel.followUpMeta = [{ citations: 1 }]
  panel.playbackUrl = 'https://example.com/video.mp4'
  await workspace.transcribe(panel.mediaId)
  assert.equal(panel.type, 'text')
  assert.equal(panel.mediaId, 1001)
  assert.equal(panel.playbackUrl, 'https://example.com/video.mp4')
  assert.equal(panel.timeline, null)
  assert.equal(panel.followUp, '')
  assert.deepEqual(panel.followUpMeta, [])
  assert.ok(panel.content)
  panel.playbackUrl = 'https://example.com/refreshed.mp4'
  await workspace.returnToAnalysis({ id: 1001 })
  assert.equal(panel.type, 'ai')
  assert.equal(panel.followUp, 'old question')
  assert.deepEqual(panel.followUpMeta, [{ citations: 1 }])
  assert.ok(panel.timeline.evidence.length)
  assert.equal(panel.playbackUrl, 'https://example.com/refreshed.mp4')
})

test('a follow-up stream error rolls back the partial answer and keeps the question', async () => {
  const workspace = await openCompleted(() => sse(
    frame('token', { text: '半截回答' }),
    frame('error', { message: '这次追问超过了时长预算' })
  ))
  workspace.sidebar.value.followUp = '继续讲讲'
  await workspace.submitFollowUp()
  assert.equal(workspace.sidebar.value.content, '## 结论\n原报告')
  assert.equal(workspace.sidebar.value.followUp, '继续讲讲')
  assert.equal(workspace.sidebar.value.followUpLoading, false)
})

test('switching videos aborts the follow-up stream and drops late tokens', async () => {
  let cancelled = false
  const workspace = await openCompleted(() => new Response(new ReadableStream({
    cancel() { cancelled = true }
  }), { headers: { 'content-type': 'text/event-stream' } }))
  workspace.sidebar.value.followUp = '问一个问题'
  const asking = workspace.submitFollowUp()
  await new Promise(resolve => setTimeout(resolve, 0))
  await workspace.openAgent({ id: 8, filename: 'another.mp4' })
  await asking
  assert.equal(cancelled, true)
  assert.equal(workspace.sidebar.value.mediaId, 8)
  assert.equal(workspace.sidebar.value.content.includes('问一个问题'), false)
})

test('a late follow-up from the previous plan cannot append to a revision of the same goal', async () => {
  const answer = deferred()
  globalThis.fetch = async url => {
    if (url.startsWith('/analysis/follow-up')) return answer.promise
    if (url.startsWith('/analysis/analysis-status')) return json({ state: 'COMPLETED', result: 'old report' })
    return json(null)
  }
  const workspace = setup()
  await workspace.openAgent(item)
  workspace.sidebar.value.timeline = { evidence: [{ timestampMs: 127800 }] }
  workspace.sidebar.value.evidenceResults = [{ snippet: 'old hit' }]
  workspace.sidebar.value.followUp = 'old plan question'
  const asking = workspace.submitFollowUp()
  workspace.sidebar.value.planDraft = ['new task']
  await workspace.rerunWithPlan()
  answer.resolve(json('late old answer'))
  await asking
  assert.equal(workspace.sidebar.value.content, '')
  assert.equal(workspace.sidebar.value.timeline, null)
  assert.equal(workspace.sidebar.value.followUp, '')
  assert.deepEqual(workspace.sidebar.value.evidenceResults, [])
  assert.deepEqual(workspace.sidebar.value.plan.tasks, ['new task'])
  assert.equal(workspace.sidebar.value.loading, true)
  assert.equal(workspace.sidebar.value.followUpLoading, false)
  assert.equal(workspace.sidebar.value.rerunLoading, false)
})

test('a rejected plan revision preserves the existing report and edited tasks', async () => {
  const workspace = await openCompleted()
  const panel = workspace.sidebar.value
  panel.timeline = { evidence: [{ timestampMs: 3000 }] }
  panel.followUp = 'unfinished question'
  workspace.startPlanEdit()
  panel.planDraft = ['edited task']
  globalThis.fetch = async () => new Response('revision rejected', { status: 409 })
  await workspace.rerunWithPlan()
  assert.equal(panel.content, '## 结论\n原报告')
  assert.equal(panel.followUp, 'unfinished question')
  assert.equal(panel.timeline.evidence[0].timestampMs, 3000)
  assert.deepEqual(panel.planDraft, ['edited task'])
  assert.equal(panel.editingPlan, true)
  assert.equal(panel.rerunLoading, false)
  assert.equal(workspace.starts.length, 0)
})

test('the demo does not migrate or overwrite real drafts sharing a media id', async () => {
  localStorage.setItem('dovideo:goal:1001', 'real goal')
  localStorage.setItem('dovideo:mode:1001', 'REVIEW')
  const workspace = setup(true)
  await workspace.openAgent({ id: 1001, filename: 'demo.mp4' })
  workspace.closeSidebar()
  assert.equal(localStorage.getItem('dovideo:goal:1001'), 'real goal')
  assert.equal(localStorage.getItem('dovideo:mode:1001'), 'REVIEW')
  assert.equal(localStorage.getItem('folio:goal:1001'), null)
  assert.equal(localStorage.getItem('folio:mode:1001'), null)
})

test('legacy dovideo draft keys migrate smoothly to folio keys on open', async () => {
  localStorage.setItem('dovideo:goal:7', '整理课程要点')
  localStorage.setItem('dovideo:mode:7', 'LEARNING')
  const requested = []
  globalThis.fetch = async url => {
    requested.push(url)
    return json({ state: 'NOT_STARTED' })
  }
  const workspace = setup()
  await workspace.openAgent(item)
  assert.equal(workspace.sidebar.value.goal, '整理课程要点')
  assert.equal(workspace.sidebar.value.analysisMode, 'LEARNING')
  assert.equal(localStorage.getItem('folio:goal:7'), '整理课程要点')
  assert.equal(localStorage.getItem('folio:mode:7'), 'LEARNING')
  assert.equal(localStorage.getItem('dovideo:goal:7'), null)
  assert.equal(localStorage.getItem('dovideo:mode:7'), null)
  const statusUrl = requested.find(url => url.startsWith('/analysis/analysis-status'))
  assert.ok(statusUrl)
  const params = new URLSearchParams(statusUrl.split('?')[1])
  assert.equal(params.get('goal'), '整理课程要点')
  assert.equal(params.get('mode'), 'LEARNING')
})

test('existing folio draft keys take precedence and new saves write only folio keys', async () => {
  localStorage.setItem('folio:goal:7', '新版目标')
  localStorage.setItem('folio:mode:7', 'REVIEW')
  localStorage.setItem('dovideo:goal:7', '旧版目标')
  localStorage.setItem('dovideo:mode:7', 'LEARNING')
  globalThis.fetch = async () => json({ state: 'NOT_STARTED' })
  const workspace = setup()
  await workspace.openAgent(item)
  assert.equal(workspace.sidebar.value.goal, '新版目标')
  assert.equal(workspace.sidebar.value.analysisMode, 'REVIEW')

  workspace.sidebar.value.goal = '  更新后的目标  '
  workspace.sidebar.value.analysisMode = 'CREATION'
  await workspace.submitAgent()
  assert.equal(localStorage.getItem('folio:goal:7'), '更新后的目标')
  assert.equal(localStorage.getItem('folio:mode:7'), 'CREATION')
  assert.equal(localStorage.getItem('dovideo:goal:7'), null)
  assert.equal(localStorage.getItem('dovideo:mode:7'), null)
})

test('failed storage migration preserves legacy drafts and keeps them usable', async () => {
  localStorage.setItem('dovideo:goal:7', '保留旧草稿')
  localStorage.setItem('dovideo:mode:7', 'REVIEW')
  localStorage.setItem = () => { throw new DOMException('Storage full', 'QuotaExceededError') }
  globalThis.fetch = async () => json({ state: 'NOT_STARTED' })
  const workspace = setup()
  await workspace.openAgent(item)
  assert.equal(workspace.sidebar.value.goal, '保留旧草稿')
  assert.equal(workspace.sidebar.value.analysisMode, 'REVIEW')
  assert.equal(localStorage.getItem('dovideo:goal:7'), '保留旧草稿')
  assert.equal(localStorage.getItem('dovideo:mode:7'), 'REVIEW')
})

test('discardMediaWorkspace removes both folio and legacy dovideo draft keys', () => {
  localStorage.setItem('folio:goal:7', '新目标')
  localStorage.setItem('folio:mode:7', 'LEARNING')
  localStorage.setItem('dovideo:goal:7', '旧目标')
  localStorage.setItem('dovideo:mode:7', 'REVIEW')
  const workspace = setup()
  workspace.discardMediaWorkspace(7)
  assert.equal(localStorage.getItem('folio:goal:7'), null)
  assert.equal(localStorage.getItem('folio:mode:7'), null)
  assert.equal(localStorage.getItem('dovideo:goal:7'), null)
  assert.equal(localStorage.getItem('dovideo:mode:7'), null)
})

test('a fresh browser restores the latest report and its verified turns, then switches scopes', async () => {
  let historyRequests = 0
  const reports = [
    { mode: 'LEARNING', goal: '第一份报告' },
    { mode: 'GENERAL', goal: '另外一个目标' }
  ]
  globalThis.fetch = async url => {
    const { pathname, searchParams } = new URL(url, 'http://localhost')
    if (pathname === '/analysis/history') {
      historyRequests++
      return json(reports)
    }
    if (pathname === '/media/playback') return json('http://localhost/movie.mp4')
    if (pathname === '/analysis/analysis-status') return json({ state: 'COMPLETED', result: searchParams.get('goal') })
    if (pathname === '/analysis/turns') return json(searchParams.get('mode') === 'LEARNING'
      ? [{ question: '一段问题\n\n第二段', answer: '第一段\n\n## 追问\n[00:15]', citations: 1, supportRate: 0 }]
      : [])
    return json(null)
  }
  const workspace = setup()
  await workspace.openAgent(item)
  const panel = workspace.sidebar.value
  assert.equal(panel.reportText, reports[0].goal)
  assert.equal(panel.analysisMode, 'LEARNING')
  assert.equal(panel.turns.length, 1)
  assert.equal(panel.turns[0].question, '一段问题\n\n第二段')
  assert.deepEqual(panel.followUpMeta, [{ citations: 1, supportRate: 0 }])
  assert.match(panel.content, /第二段/)
  await workspace.openAgent(item, reports[1])
  assert.equal(workspace.sidebar.value.content, reports[1].goal)
  assert.equal(workspace.sidebar.value.analysisMode, 'GENERAL')
  assert.equal(workspace.sidebar.value.playbackUrl, panel.playbackUrl)
  assert.deepEqual(workspace.sidebar.value.turns, [])
  assert.equal(localStorage.getItem('folio:goal:7'), reports[1].goal)
  assert.equal(historyRequests, 1)
})

test('a delayed turns request cannot write to a different video', async () => {
  const pending = deferred()
  const started = deferred()
  globalThis.fetch = async url => {
    if (url.startsWith('/analysis/analysis-status')) return json({ state: 'COMPLETED', result: '正文' })
    if (url.startsWith('/analysis/turns?id=7')) {
      started.resolve()
      return pending.promise
    }
    return json(null)
  }
  const workspace = setup()
  const first = workspace.openAgent(item)
  await started.promise
  await workspace.openAgent({ id: 8, filename: 'other.mp4' })
  pending.resolve(json([{ question: '过时的问题', answer: '旧回答' }]))
  await first
  assert.deepEqual(workspace.sidebar.value.turns, [])
  assert.equal(workspace.sidebar.value.content, '正文')
  assert.equal(workspace.sidebar.value.restoringTurns, false)
})

const transcript = [
  { startMs: 1250, endMs: 2000, text: '第一段' },
  { startMs: 3010, endMs: 4980, text: '下一段' }
]
const fullText = transcript.map(s => s.text).join('\n')

test('opening a saved transcript reuses the report timeline, preserves drafts and never submits ASR', async () => {
  const requests = []
  globalThis.fetch = async (url, options) => {
    requests.push([url, options.method || 'GET'])
    if (url.startsWith('/analysis/analysis-status')) return json({ state: 'COMPLETED', result: '报告' })
    if (url.startsWith('/analysis/timeline')) return json({ waveform: [7, 55], evidence: [{ timestampMs: 1250 }] })
    if (url.startsWith('/analysis/transcription-status')) return json({ state: 'COMPLETED', result: fullText })
    if (url === '/analysis/transcript?id=7') return json({ segments: transcript, incomplete: true })
    return json(null)
  }
  const workspace = setup()
  await workspace.openAgent(item)
  const panel = workspace.sidebar.value
  panel.followUp = '草稿'
  await workspace.transcribe(item.id)
  assert.equal(panel.content, fullText)
  assert.deepEqual(panel.transcript.segments, transcript)
  assert.equal(panel.transcript.incomplete, true)
  assert.deepEqual(workspace.playbackReport.value.timeline.waveform, [7, 55])
  await workspace.returnToAnalysis(item)
  assert.equal(panel.content, '报告')
  assert.equal(panel.followUp, '草稿')
  assert.deepEqual(panel.transcript.segments, [])
  assert.ok(requests.every(([, method]) => method === 'GET'))
  assert.equal(workspace.starts.length, 0)
})

test('timestamps from another version or an unavailable endpoint never replace plain text', async () => {
  const workspace = setup()
  let response = new Response('', { status: 404 })
  globalThis.fetch = async url => url.startsWith('/analysis/transcription-status')
    ? json({ state: 'COMPLETED', result: fullText }) : response
  await workspace.transcribe(item.id)
  const panel = workspace.sidebar.value
  assert.equal(panel.content, fullText)
  assert.equal(panel.transcript.supported, false)
  assert.equal(panel.transcript.error, '')
  response = new Response('', { status: 503 })
  await workspace.loadTranscript()
  assert.match(panel.transcript.error, /加载失败/)
  response = json({ segments: transcript.slice(1) })
  await workspace.loadTranscript()
  assert.match(panel.transcript.error, /文字稿已更新/)
  assert.deepEqual(panel.transcript.segments, [])
  response = json({ segments: transcript })
  await workspace.loadTranscript()
  assert.equal(panel.transcript.error, '')
  assert.deepEqual(panel.transcript.segments, transcript)
  assert.equal(panel.content, fullText)
})

test('late transcript timing cannot overwrite a reopened reader for the same media', async () => {
  const first = deferred()
  const sent = deferred()
  let count = 0
  globalThis.fetch = async url => {
    if (url.startsWith('/analysis/transcription-status')) return json({ state: 'COMPLETED', result: fullText })
    if (url === '/analysis/transcript?id=7') {
      if (++count > 1) return json({ segments: transcript, incomplete: false })
      sent.resolve()
      return first.promise
    }
    return json(null)
  }
  const workspace = setup()
  await workspace.openAgent(item)
  const panel = workspace.sidebar.value
  panel.goal = '手动编辑的分析目标'
  const loading = workspace.transcribe(item.id)
  await sent.promise
  assert.equal(panel.content, fullText)
  assert.equal(panel.transcript.loading, true)
  await workspace.returnToAnalysis(item)
  assert.equal(panel.mode, 'compose')
  assert.equal(panel.goal, '手动编辑的分析目标')
  await workspace.transcribe(item.id)
  first.resolve(json({ segments: [], incomplete: true }))
  await loading
  assert.equal(panel.transcript.incomplete, false)
  assert.deepEqual(panel.transcript.segments, transcript)
})

test('concurrent transcription attaches to SSE and loads timing separately on completion', async () => {
  const timing = deferred()
  globalThis.fetch = async url => {
    if (url.startsWith('/analysis/transcription-status')) return json({ state: 'NOT_STARTED' })
    if (url.startsWith('/analysis/transcribe?')) return new Response('', { status: 409 })
    if (url === '/analysis/transcript?id=7') return timing.promise
    return json(null)
  }
  const workspace = setup()
  await workspace.transcribe(item.id)
  const panel = workspace.sidebar.value
  const [, type, , path, onEvent] = workspace.starts[0]
  assert.equal(type, 'text')
  assert.equal(path, '/analysis/transcription-events?id=7')
  await onEvent({ state: 'COMPLETED', result: fullText })
  assert.equal(panel.loading, false)
  assert.equal(panel.content, fullText)
  assert.equal(panel.transcript.loading, true)
  timing.resolve(json({ segments: transcript }))
  await new Promise(resolve => setImmediate(resolve))
  assert.deepEqual(panel.transcript.segments, transcript)
})

test('a failed explicit retranscription retains previous timed text and report', async () => {
  let submitted = 0
  globalThis.fetch = async url => {
    if (url.startsWith('/analysis/analysis-status')) return json({ state: 'COMPLETED', result: '原报告' })
    if (url.startsWith('/analysis/transcription-status')) return json({ state: 'COMPLETED', result: fullText })
    if (url.startsWith('/analysis/transcribe?')) {
      submitted++
      return new Response(null, { status: 202 })
    }
    if (url === '/analysis/transcript?id=7') return json({ segments: transcript, incomplete: true })
    return json(null)
  }
  const workspace = setup()
  await workspace.openAgent(item)
  const panel = workspace.sidebar.value
  await workspace.transcribe(item.id)
  assert.equal(submitted, 0)
  await workspace.transcribe(item.id, true)
  await workspace.transcribe(item.id, true)
  assert.equal(submitted, 1)
  await workspace.starts[0][4]({ state: 'FAILED', message: '转写失败' })
  assert.equal(panel.error, '转写失败')
  assert.equal(panel.content, fullText)
  assert.deepEqual(panel.transcript.segments, transcript)
  await workspace.returnToAnalysis(item)
  assert.equal(panel.content, '原报告')
  assert.equal(panel.error, '')
})

test('opening the reader before history arrives does not create a draft that hides the latest report', async () => {
  const history = deferred()
  const latest = [{ goal: '我的上次目标', mode: 'LEARNING' }]
  let calls = 0
  globalThis.fetch = async url => {
    if (url.startsWith('/analysis/history')) return ++calls === 1 ? history.promise : json(latest)
    if (url.startsWith('/analysis/transcription-status')) return json({ state: 'COMPLETED', result: '' })
    if (url.startsWith('/analysis/analysis-status')) return json({ state: 'COMPLETED', result: '最新报告' })
    return json(null)
  }
  const workspace = setup()
  const initialLoad = workspace.openAgent(item)
  await workspace.transcribe(item.id)
  history.resolve(json(latest))
  await initialLoad
  assert.equal(workspace.sidebar.value.type, 'text')
  assert.equal(localStorage.getItem('folio:goal:7'), null)
  await workspace.returnToAnalysis(item)
  assert.equal(workspace.sidebar.value.goal, latest[0].goal)
  assert.equal(workspace.sidebar.value.content, '最新报告')
})
