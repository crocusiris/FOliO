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

function setup() {
  const starts = []
  const workspace = useAnalysisWorkspace({
    demoMode: false,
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
  workspace.sidebar.value.followUp = 'old plan question'
  const asking = workspace.submitFollowUp()
  workspace.sidebar.value.planDraft = ['new task']
  await workspace.rerunWithPlan()
  answer.resolve(json('late old answer'))
  await asking
  assert.equal(workspace.sidebar.value.content, '')
  assert.equal(workspace.sidebar.value.loading, true)
  assert.equal(workspace.sidebar.value.followUpLoading, false)
  assert.equal(workspace.sidebar.value.rerunLoading, false)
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
