import { computed, ref } from 'vue'
import { apiRequest, captureAuthSession, streamRequest } from './api.js'
import { DEMO_EVALUATION, DEMO_ITEM, DEMO_PLAN, DEMO_TRACE, DEMO_WAVEFORM, demoLesson } from './demoData.js'
import { clock } from './timeline.js'
import { renderMarkdown } from './markdown.js'

const FOLLOW_UP_MARKER = '\n\n## 追问\n'
const DEFAULT_GOAL = '理解视频核心内容，提炼关键结论，并给出带时间戳的证据和可执行建议'

// 分析模式选项。GENERAL/LEARNING/REVIEW/CREATION 与后端 AnalysisMode 枚举一一对应,value 直接作为 mode 参数;
// AUTO 是纯前端选项:提交前先调 /analysis/route 让 AI 判定出具体模式,再据此发起分析——
// AUTO 本身绝不会作为 mode 发到任何带 key 的后端接口,从根上避免读写端 key 不对称。
const ANALYSIS_MODES = [
  { value: 'AUTO', title: '自动', description: 'AI 按目标智能选择模式' },
  { value: 'GENERAL', title: '通用', description: '结论 · 时间戳证据 · 建议' },
  { value: 'LEARNING', title: '学习', description: '知识点大纲 · 重点难点 · 自测题' },
  { value: 'REVIEW', title: '审查', description: '逻辑漏洞 · 夸大表述 · 遗漏点' },
  { value: 'CREATION', title: '创作', description: '爆点片段 · 标题 · 口播脚本' }
]
const GOAL_PRESETS = [
  {
    title: '学习笔记',
    description: '章节、知识点与复习建议',
    prompt: '生成结构化学习笔记，按章节提炼知识点，引用关键时间戳，并给出复习建议'
  },
  {
    title: '会议纪要',
    description: '结论、分歧与待办事项',
    prompt: '生成会议纪要，整理核心议题、明确结论、分歧点和待办事项，并引用对应时间戳'
  },
  {
    title: '操作手册',
    description: '步骤、条件与异常处理',
    prompt: '生成可执行操作手册，提取前置条件、操作步骤、注意事项和异常处理，并引用对应时间戳'
  }
]
const STAGE_LABELS = {
  VIDEO_CONTEXT: '解析语音与画面',
  RETRIEVAL: '检索相关证据',
  PLANNER: '拆解分析任务',
  EXECUTOR: '生成结构化结果',
  CRITIC: '核验结论与证据'
}

function createTranscript() {
  return { segments: [], incomplete: false, loading: false, error: '', supported: false }
}

function createReportState() {
  return {
    content: '',
    error: '',
    loading: false,
    statusMessage: '',
    stage: '',
    timeline: null,
    transcript: createTranscript(),
    streamOffline: false,
    streamRetry: 0,
    followUp: '',
    followUpLoading: false,
    followUpStreaming: false,
    followUpMeta: [],
    turns: [],
    reportText: '',
    restoringTurns: false,
    evidenceQuery: '',
    evidenceLoading: false,
    evidenceResults: [],
    evidenceError: '',
    plan: null,
    trace: null,
    evaluation: null,
    feedback: null,
    feedbackLoading: false,
    editingPlan: false,
    planDraft: [],
    rerunLoading: false
  }
}

function createSidebarState() {
  return {
    visible: false,
    type: 'ai',
    mode: 'compose',
    title: '',
    mediaId: null,
    reports: [],
    restoringReport: false,
    goal: DEFAULT_GOAL,
    analysisMode: 'GENERAL',
    playbackUrl: '',
    playbackLoading: false,
    playbackError: '',
    ...createReportState()
  }
}

export function useAnalysisWorkspace({
  demoMode,
  taskStreams,
  showMessage,
  refreshMediaList,
  findMediaItem,
  onAnswerAppended = () => {}
}) {
  const sidebar = ref(createSidebarState())
  let evidenceRequestVersion = 0
  let historyRequestVersion = 0
  let metadataRequestVersion = 0
  // Keep a generation for view reuse: the same video/goal can be opened twice
  // while an earlier request is still in flight.
  let workspaceVersion = 0
  let savedAnalysis = null
  // Switching to the transcript must not remove the report's waveform or navigation targets.
  const playbackReport = computed(() => {
    const panel = sidebar.value
    if (panel.type === 'text') return panel.visible && savedAnalysis?.mode === 'result' ? savedAnalysis : null
    return panel.mode === 'result' && !panel.loading ? panel : null
  })
  let followUpController = null
  const abortFollowUp = () => {
    followUpController?.abort()
    followUpController = null
  }
  const captureWorkspace = () => {
    const version = workspaceVersion
    const isCurrentSession = captureAuthSession()
    return () => version === workspaceVersion && isCurrentSession()
  }
  const traceStages = computed(() => Object.entries(sidebar.value.trace?.stageDurationMs || {})
    .map(([stage, duration]) => [STAGE_LABELS[stage] || stage, formatDuration(duration)]))
  const renderedMarkdown = computed(() => renderMarkdown(sidebar.value.content))
  const isCurrentWorkspace = (id, type, goal = null, analysisMode = null) => sidebar.value.mediaId === id
    && sidebar.value.type === type
    && (goal === null || sidebar.value.goal === goal)
    && (analysisMode === null || sidebar.value.analysisMode === analysisMode)

  // 换目标、重跑计划或查看文字稿时，保留播放器和目标草稿，丢弃上一份报告的请求和内容。
  const clearReport = () => {
    abortFollowUp()
    evidenceRequestVersion += 1
    metadataRequestVersion += 1
    Object.assign(sidebar.value, createReportState())
  }

  const persistDraft = () => {
    if (!demoMode && sidebar.value.type === 'ai' && sidebar.value.mediaId && !sidebar.value.restoringReport) {
      // goal 与 mode 一起持久化:二者共同决定任务身份,重开时必须成对恢复,
      // 否则会用错模式去查状态,导致"上次的非通用分析结果查不到"。
      saveGoalDraft(sidebar.value.mediaId, sidebar.value.goal)
      saveModeDraft(sidebar.value.mediaId, sidebar.value.analysisMode)
    }
  }

  const closeSidebar = () => {
    savedAnalysis = null
    persistDraft()
    evidenceRequestVersion += 1
    historyRequestVersion += 1
    abortFollowUp()
    sidebar.value.evidenceLoading = false
    sidebar.value.followUpLoading = false
    sidebar.value.followUpStreaming = false
    sidebar.value.visible = false
  }

  const loadPlayback = async id => {
    const panel = sidebar.value
    const isCurrentSession = captureAuthSession()
    const isCurrent = () => sidebar.value === panel && isCurrentSession()
    sidebar.value.playbackLoading = true
    sidebar.value.playbackError = ''
    try {
      const response = await apiRequest(`/media/playback?id=${id}`)
      const url = await response.text()
      if (!response.ok) throw new Error(url || '视频加载失败')
      if (isCurrent() && sidebar.value.mediaId === id) {
        sidebar.value.playbackUrl = url
        sidebar.value.playbackError = ''
      }
    } catch (error) {
      console.warn('Video preview unavailable', error)
      if (isCurrent() && sidebar.value.mediaId === id) {
        sidebar.value.playbackUrl = ''
        sidebar.value.playbackError = error.message || '原视频暂时无法加载'
      }
    } finally {
      if (isCurrent() && sidebar.value.mediaId === id) sidebar.value.playbackLoading = false
    }
  }

  const refreshAgentMeta = async (
    id,
    goal,
    includeEvaluation,
    analysisMode = sidebar.value.analysisMode || 'GENERAL',
    refreshHistory = true
  ) => {
    // 后台提交仍需接通 SSE，但不得递增当前报告的请求版本，导致正在载入的时间线被丢弃。
    if (!sidebar.value.visible || sidebar.value.mode !== 'result' || (!includeEvaluation && !sidebar.value.loading)
      || !isCurrentWorkspace(id, 'ai', goal, analysisMode)) return
    const isCurrent = captureWorkspace()
    const version = ++metadataRequestVersion
    const params = new URLSearchParams({ id: String(id), goal, mode: analysisMode })
    const requests = [
      apiRequest(`/analysis/agent-plan?${params}`),
      apiRequest(`/analysis/agent-trace?${params}`)
    ]
    if (includeEvaluation) requests.push(
      apiRequest(`/analysis/agent-evaluation?${params}`),
      apiRequest(`/analysis/timeline?${params}`),
      apiRequest(`/analysis/turns?${params}`)
    )
    if (includeEvaluation && refreshHistory) requests.push(apiRequest(`/analysis/history?id=${id}`))

    if (includeEvaluation) sidebar.value.restoringTurns = true
    const settled = await Promise.allSettled(requests)
    const [plan, trace, evaluation, timeline, turns, reports] = await Promise.all(settled.map(readSettledJson))
    if (!isCurrent() || version !== metadataRequestVersion
      || !isCurrentWorkspace(id, 'ai', goal, analysisMode)) return
    if (plan && !sidebar.value.editingPlan) sidebar.value.plan = plan
    if (trace) sidebar.value.trace = trace
    if (includeEvaluation) {
      const panel = sidebar.value
      panel.restoringTurns = false
      panel.timeline = timeline
      if (Array.isArray(reports)) panel.reports = reports
      if (Array.isArray(turns) && !panel.followUpLoading && !panel.turns.length) {
        panel.reportText = panel.content
        panel.turns = turns.map(({ question, answer }) => ({ question, answer }))
        panel.followUpMeta = turns.map(({ citations, supportRate }) =>
          citations == null ? null : { citations, supportRate })
        panel.content += turns.map(({ question, answer }) =>
          `${FOLLOW_UP_MARKER}${question}\n\n${answer}`).join('')
      }
    }
    if (includeEvaluation && evaluation) sidebar.value.evaluation = evaluation
  }

  const startTaskStream = (id, type, goal = '', analysisMode = 'GENERAL') => {
    const isCurrentSession = captureAuthSession()
    const resolvedMode = analysisMode || 'GENERAL'
    const scope = type === 'ai' ? analysisScope(goal, resolvedMode) : ''
    const isCurrentTask = () => isCurrentSession() && isCurrentWorkspace(
      id, type, type === 'ai' ? goal : null, type === 'ai' ? resolvedMode : null)
      && (type !== 'ai' || sidebar.value.mode === 'result')
    const taskLabel = type === 'ai' ? 'AI 分析' : '文字提取'
    const finish = async (result, failed = false, signal) => {
      if (!isCurrentSession() || signal?.aborted) return
      const watching = sidebar.value.visible && isCurrentTask()
      if (watching) {
        sidebar.value.stage = ''
        if (!failed) sidebar.value.content = result
        else if (type === 'ai') sidebar.value.content = ''
        sidebar.value.loading = false
        sidebar.value.statusMessage = ''
        sidebar.value.streamOffline = false
        sidebar.value.streamRetry = 0
        sidebar.value.error = failed ? result : ''
        if (failed && type === 'ai') sidebar.value.mode = 'compose'
        if (type === 'ai' && !failed) await refreshAgentMeta(id, goal, true, resolvedMode)
        // Release the terminal SSE stream immediately, even if loading timestamps is slow.
        if (type === 'text' && !failed) {
          sidebar.value.transcript = createTranscript()
          loadTranscript()
        }
      }
      if (!isCurrentSession() || signal?.aborted) return
      // 用户可能已经关掉面板去看别的视频，带上文件名才知道是哪个任务结束了。
      const filename = watching ? '' : findMediaItem(id)?.filename || ''
      const suffix = filename ? ` · ${filename}` : ''
      showMessage(
        failed
          ? `${taskLabel}失败${suffix}：${result || '请稍后重试'}`
          : `${taskLabel}完成${suffix}`,
        failed
      )
    }

    const params = new URLSearchParams({ id: String(id) })
    if (type === 'ai') {
      params.set('goal', goal)
      params.set('mode', resolvedMode)
    }
    const path = type === 'ai'
      ? `/analysis/analysis-events?${params}`
      : `/analysis/transcription-events?${params}`

    taskStreams.start(id, type, scope, path, async (status, signal) => {
      if (!isCurrentSession() || signal?.aborted) return
      if (isCurrentTask()) {
        // 收到任何事件都说明连接是通的，先把“重连中”提示撤掉。
        sidebar.value.streamOffline = false
        sidebar.value.streamRetry = 0
        if (status.stage) sidebar.value.stage = status.stage
        if (status.message && (status.state === 'PROCESSING' || status.state === 'QUEUED')) {
          sidebar.value.statusMessage = status.message
        }
      }
      if (type === 'ai' && status.stage && status.state !== 'COMPLETED' && isCurrentTask()) {
        await refreshAgentMeta(id, goal, false, resolvedMode)
      }
      if (!isCurrentSession() || signal?.aborted) return
      if (status.state === 'COMPLETED') {
        await refreshMediaList()
        await finish(status.result || (type === 'ai' ? '分析完成' : ''), false, signal)
      } else if (status.state === 'FAILED') {
        await finish(status.message || '任务执行失败', true, signal)
      }
    }, (error, attempt, terminal = false) => {
      // isCurrentTask 保证用户已切换视频或关闭面板时，旧任务的错误不会写到新页面上。
      if (terminal) {
        console.warn('task event stream stopped', error)
        if (!isCurrentTask()) return
        sidebar.value.streamOffline = false
        sidebar.value.streamRetry = 0
        sidebar.value.loading = false
        sidebar.value.error = error?.message || '任务事件流已断开，请稍后重试'
        sidebar.value.statusMessage = ''
        if (type === 'ai') sidebar.value.mode = 'compose'
        return
      }
      console.warn('task event stream reconnecting', error)
      if (!isCurrentTask()) return
      sidebar.value.streamOffline = true
      sidebar.value.streamRetry = attempt || 1
    })
  }

  // 切换文字稿时保留报告和未发送的草稿，播放地址仍可独立刷新。
  const returnToAnalysis = item => {
    const panel = sidebar.value
    if (!savedAnalysis || panel.type !== 'text' || panel.mediaId !== item.id) return openAgent(item)
    workspaceVersion += 1
    Object.assign(panel, savedAnalysis, { type: 'ai', visible: true })
    savedAnalysis = null
    panel.restoringTurns = false
    if (!demoMode && panel.mode === 'result' && !panel.timeline) {
      return refreshAgentMeta(item.id, panel.goal, true, panel.analysisMode)
    }
  }

  const loadTranscript = async () => {
    const panel = sidebar.value
    if (demoMode || panel.type !== 'text' || !panel.content || panel.transcript.loading) return
    const isCurrent = captureWorkspace()
    const track = panel.transcript
    track.loading = true
    track.error = ''
    try {
      const response = await apiRequest(`/analysis/transcript?id=${panel.mediaId}`)
      if (response.status === 404) return // Older servers only provide plain text.
      if (!response.ok) throw new Error()
      const data = await response.json()
      if (!isCurrent() || !panel.visible || panel.transcript !== track) return
      if (!Array.isArray(data?.segments)) throw new Error()
      // Another task can update the transcript between the status and timing reads.
      if (data.segments.length && data.segments.map(s => s.text).join('\n') !== panel.content) {
        track.error = '文字稿已更新，请返回分析后重新打开。'
        return
      }
      track.segments = data.segments
      track.incomplete = data.incomplete === true
      track.supported = true
    } catch {
      if (isCurrent() && panel.visible) track.error = '时间码加载失败，仍可阅读和导出文本。'
    } finally {
      if (isCurrent()) track.loading = false
    }
  }

  const transcribe = async (id, rerun = false) => {
    const panel = sidebar.value
    if (rerun) {
      if (!isCurrentWorkspace(id, 'text') || panel.loading || panel.transcript.loading) return
      panel.error = ''
      panel.loading = true
    } else {
      if (panel.type === 'ai') {
        if (panel.followUpLoading || panel.rerunLoading) return
        persistDraft()
        savedAnalysis = null
        if (panel.mediaId === id && !panel.loading && !panel.restoringReport) {
          savedAnalysis = { title: panel.title, mode: panel.mode }
          for (const key of Object.keys(createReportState())) savedAnalysis[key] = panel[key]
          savedAnalysis.feedbackLoading = false
          savedAnalysis.evidenceLoading = false
        }
      }
      workspaceVersion += 1
      historyRequestVersion += 1
      clearReport()
      Object.assign(panel, { type: 'text', title: '文字稿', mediaId: id, loading: true, visible: true })
    }
    if (demoMode) {
      panel.transcript.segments = demoLesson(id).transcript
      panel.content = panel.transcript.segments.map(s => s.text).join('\n')
      panel.loading = false
      return
    }
    if (taskStreams.has(id, 'text')) {
      panel.statusMessage = '文字提取正在后台继续，进度会自动同步'
      return
    }
    const isCurrent = captureWorkspace()
    const isCurrentSession = captureAuthSession()
    panel.statusMessage = '正在读取文字稿'
    try {
      if (!rerun) {
        const current = await apiRequest(`/analysis/transcription-status?id=${id}`)
        if (!current.ok) throw new Error(await current.text())
        const currentStatus = await current.json()
        if (!isCurrent() || !panel.visible) return
        if (currentStatus.state === 'COMPLETED') {
          panel.content = currentStatus.result || ''
          panel.statusMessage = ''
          panel.loading = false
          return loadTranscript()
        }
        if (currentStatus.state === 'QUEUED' || currentStatus.state === 'PROCESSING') {
          panel.statusMessage = currentStatus.message || '正在识别语音'
          startTaskStream(id, 'text')
          return
        }
      }
      panel.statusMessage = '正在提交语音识别任务'
      const response = await apiRequest(`/analysis/transcribe?id=${id}`, { method: 'POST' })
      if (!response.ok && response.status !== 409) throw new Error(await response.text())
      if (!isCurrentSession()) return
      startTaskStream(id, 'text')
    } catch (error) {
      if (isCurrent() && isCurrentWorkspace(id, 'text')) {
        sidebar.value.statusMessage = ''
        sidebar.value.error = error.message || '文字提取失败，请稍后重试'
        sidebar.value.loading = false
      }
    }
  }

  const analyze = async (id, goal, mode = 'GENERAL') => {
    const isCurrentSession = captureAuthSession()
    const isCurrent = captureWorkspace()
    const resolvedMode = mode || 'GENERAL'
    const scope = analysisScope(goal, resolvedMode)
    if (taskStreams.has(id, 'ai', scope)) {
      sidebar.value.mode = 'result'
      sidebar.value.loading = true
      sidebar.value.statusMessage = '这个目标已有分析在进行，正在接管进度'
      return
    }

    sidebar.value.loading = true
    sidebar.value.mode = 'result'
    sidebar.value.content = ''
    sidebar.value.statusMessage = '任务已提交，正在排队进入 Agent 流水线'
    sidebar.value.streamOffline = false
    sidebar.value.streamRetry = 0
    try {
      const params = new URLSearchParams({ id: String(id), goal, mode: resolvedMode })
      const response = await apiRequest(`/analysis/ai?${params}`, { method: 'POST' })
      const message = await response.text()
      if (!isCurrentSession()) return
      if (response.status === 409) {
        startTaskStream(id, 'ai', goal, resolvedMode)
        refreshAgentMeta(id, goal, false, resolvedMode)
        return
      }
      if (!response.ok) {
        if (isCurrent() && isCurrentWorkspace(id, 'ai', goal, resolvedMode)) {
          showMessage(message, true)
          sidebar.value.loading = false
          sidebar.value.statusMessage = ''
          sidebar.value.mode = 'compose'
          sidebar.value.error = message
        }
        return
      }
      startTaskStream(id, 'ai', goal, resolvedMode)
      refreshAgentMeta(id, goal, false, resolvedMode)
    } catch (error) {
      if (isCurrent() && isCurrentWorkspace(id, 'ai', goal, resolvedMode)) {
        sidebar.value.mode = 'compose'
        sidebar.value.error = error.message || String(error)
        sidebar.value.loading = false
        sidebar.value.statusMessage = ''
      }
    }
  }

  const openAgent = async (item, selectedReport = null) => {
    savedAnalysis = null
    abortFollowUp()
    workspaceVersion += 1
    const historyVersion = ++historyRequestVersion
    const isCurrent = captureWorkspace()
    evidenceRequestVersion += 1
    let goal = demoMode
      ? (item.id === DEMO_ITEM.id ? DEMO_PLAN.understoodGoal : '整理遍历顺序与实现方法')
      : selectedReport?.goal || loadGoalDraft(item.id)
    // 恢复上次使用的模式,与 goal 一起构成任务身份;缺省为通用模式。
    let analysisMode = demoMode ? 'LEARNING' : selectedReport?.mode || loadModeDraft(item.id)
    const prior = sidebar.value
    const switching = selectedReport && prior.mediaId === item.id
    const returning = prior.visible && prior.type === 'text' && prior.mediaId === item.id
    const draftExists = !demoMode && readMigratedDraft(goalDraftKey(item.id), legacyGoalDraftKey(item.id), '')
    sidebar.value = {
      ...createSidebarState(),
      visible: true,
      title: `Video Agent · ${item.filename}`,
      playbackUrl: switching || returning ? prior.playbackUrl : '',
      reports: switching ? prior.reports : [],
      mediaId: item.id,
      goal,
      analysisMode
    }
    if (demoMode) {
      showDemoResult()
      return
    }

    const panel = sidebar.value
    panel.restoringReport = true
    if (!panel.playbackUrl) loadPlayback(item.id)
    try {
      if (switching) {
        saveGoalDraft(item.id, goal)
        saveModeDraft(item.id, analysisMode)
      } else {
        // A new browser has no local goal/mode. The server's latest report is its starting point.
        const [outcome] = await Promise.allSettled([apiRequest(`/analysis/history?id=${item.id}`)])
        const reports = await readSettledJson(outcome)
        if (!isCurrent() || historyVersion !== historyRequestVersion || sidebar.value.goal !== goal
          || sidebar.value.analysisMode !== analysisMode) return
        if (Array.isArray(reports)) sidebar.value.reports = reports
        if (!draftExists && sidebar.value.reports.length) {
          const latest = sidebar.value.reports[0]
          goal = sidebar.value.goal = latest.goal
          analysisMode = sidebar.value.analysisMode = latest.mode
        }
      }
      const params = new URLSearchParams({ id: String(item.id), goal, mode: sidebar.value.analysisMode || 'GENERAL' })
      const response = await apiRequest(`/analysis/analysis-status?${params}`)
      if (!response.ok) {
        const detail = await response.text()
        throw new Error(detail || '历史分析状态加载失败')
      }
      const status = await response.json()
      if (!isCurrent() || historyVersion !== historyRequestVersion || sidebar.value.mediaId !== item.id
        || sidebar.value.goal !== goal
        || sidebar.value.analysisMode !== analysisMode) return

      if (status.state === 'COMPLETED') {
        panel.restoringReport = false
        sidebar.value.mode = 'result'
        sidebar.value.content = status.result || ''
        sidebar.value.loading = false
        await refreshAgentMeta(item.id, goal, true, analysisMode, false)
      } else if (status.state === 'QUEUED' || status.state === 'PROCESSING') {
        sidebar.value.mode = 'result'
        sidebar.value.loading = true
        sidebar.value.statusMessage = status.message || '正在恢复上一次未完成的分析任务'
        startTaskStream(item.id, 'ai', goal, analysisMode)
        await refreshAgentMeta(item.id, goal, false, analysisMode)
      } else if (status.state === 'FAILED') {
        sidebar.value.error = status.message || '上次分析未完成，可以重新提交'
      }
    } catch (error) {
      console.warn('Previous analysis unavailable', error)
      if (isCurrent() && historyVersion === historyRequestVersion && sidebar.value.mediaId === item.id
        && sidebar.value.goal === goal
        && sidebar.value.analysisMode === analysisMode) {
        sidebar.value.error = error.message || '历史分析状态加载失败，可以重新提交'
      }
    } finally {
      panel.restoringReport = false
    }
  }

  const showDemoResult = () => {
    sidebar.value.mode = 'result'
    sidebar.value.loading = false
    const lesson = demoLesson(sidebar.value.mediaId)
    const notes = lesson.evidence.map(item =>
      `- [${clock(item.timestampMs / 1000)}] ${item.source}：${item.content}`).join('\n')
    sidebar.value.content = `## 核心结论\n${lesson.summary}\n\n## 视频证据\n${notes}\n\n## 复习建议\n${lesson.exercise}`
    sidebar.value.timeline = { evidence: lesson.evidence, waveform: DEMO_WAVEFORM }
    if (!sidebar.value.plan) sidebar.value.plan = DEMO_PLAN
    sidebar.value.trace = DEMO_TRACE
    sidebar.value.evaluation = DEMO_EVALUATION
  }

  // AUTO 模式的意图路由:仅凭目标文本让后端 AI 判定出具体模式。apiRequest 已解包信封,
  // response.json() 直接就是 { mode, reason }。失败由调用方兜底,这里只负责发起请求。
  const routeMode = async goal => {
    const response = await apiRequest('/analysis/route', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ goal })
    })
    if (!response.ok) throw new Error(await response.text())
    return response.json()
  }

  const submitAgent = async () => {
    const goal = sidebar.value.goal.trim()
    if (!goal || sidebar.value.loading) return
    sidebar.value.restoringReport = false
    historyRequestVersion += 1
    workspaceVersion += 1
    clearReport()
    const isCurrent = captureWorkspace()
    const mediaId = sidebar.value.mediaId
    // 后端、SSE scope 与异步回调必须使用同一份归一化目标，否则前后空格会让当前任务判定失配。
    sidebar.value.goal = goal
    if (!demoMode) saveGoalDraft(mediaId, goal)
    if (demoMode) {
      sidebar.value.mode = 'result'
      sidebar.value.loading = true
      sidebar.value.plan = DEMO_PLAN
      sidebar.value.trace = DEMO_TRACE
      setTimeout(() => { if (isCurrent()) showDemoResult() }, 450)
      return
    }
    let mode = sidebar.value.analysisMode || 'GENERAL'
    if (mode === 'AUTO') {
      // 先把 AUTO 落定成具体模式,再提交。落定结果写回 sidebar.analysisMode,
      // 之后的状态查询 / 重跑 / 元信息刷新都用它,确保与提交端 key 完全一致。
      sidebar.value.mode = 'result'
      sidebar.value.loading = true
      sidebar.value.statusMessage = '正在识别分析意图…'
      let decision = null
      try {
        decision = await routeMode(goal)
      } catch (error) {
        console.warn('intent routing failed', error)
      }
      // 路由是异步的,用户可能已切到别的视频或改了目标;仅当仍停留在同一任务时才落定并继续。
      if (!isCurrent() || sidebar.value.mediaId !== mediaId || sidebar.value.goal.trim() !== goal) return
      if (decision && decision.mode) {
        mode = decision.mode
        showMessage(`AI 已识别为「${modeTitle(mode)}」模式：${decision.reason || ''}`.trim())
      } else {
        mode = 'GENERAL'
        showMessage('意图识别暂不可用，已按通用模式分析', true)
      }
      sidebar.value.analysisMode = mode
    }
    // 记住这次实际使用的具体模式,重开面板时据此恢复,保证能查回本次分析结果。
    saveModeDraft(mediaId, mode)
    await analyze(mediaId, goal, mode)
  }

  const startNewAnalysis = () => {
    historyRequestVersion += 1
    workspaceVersion += 1
    clearReport()
    sidebar.value.mode = 'compose'
  }

  const startPlanEdit = () => {
    sidebar.value.planDraft = [...(sidebar.value.plan?.tasks || [])]
    sidebar.value.editingPlan = true
  }

  const cancelPlanEdit = () => {
    sidebar.value.editingPlan = false
    sidebar.value.planDraft = []
  }

  const addPlanTask = () => {
    if (sidebar.value.planDraft.length < 5) sidebar.value.planDraft.push('')
  }

  const removePlanTask = index => {
    if (sidebar.value.planDraft.length > 1) sidebar.value.planDraft.splice(index, 1)
  }

  const rerunWithPlan = async () => {
    if (sidebar.value.rerunLoading) return
    const tasks = sidebar.value.planDraft.map(task => task.trim()).filter(Boolean)
    if (!tasks.length || tasks.length > 5) {
      showMessage('计划需保留 1 至 5 个有效任务', true)
      return
    }
    // A revised plan is a new generation even when media, goal and mode are unchanged.
    workspaceVersion += 1
    historyRequestVersion += 1
    metadataRequestVersion += 1
    const isCurrent = captureWorkspace()
    const isCurrentSession = captureAuthSession()
    abortFollowUp()
    sidebar.value.followUpLoading = false
    sidebar.value.followUpStreaming = false
    sidebar.value.feedbackLoading = false
    sidebar.value.stage = ''
    if (demoMode) {
      clearReport()
      sidebar.value.plan = { ...DEMO_PLAN, tasks }
      sidebar.value.loading = true
      setTimeout(() => { if (isCurrent()) showDemoResult() }, 450)
      return
    }

    const mediaId = sidebar.value.mediaId
    const goal = sidebar.value.goal
    const analysisMode = sidebar.value.analysisMode || 'GENERAL'
    sidebar.value.rerunLoading = true
    try {
      const reviseParams = new URLSearchParams({ mode: analysisMode })
      const response = await apiRequest(`/analysis/agent-revise?${reviseParams}`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          mediaId,
          goal,
          correctedTasks: tasks,
          comment: '用户调整 Planner 任务后重新执行'
        })
      })
      const message = await response.text()
      if (!response.ok) throw new Error(message || '重新提交失败')
      if (!isCurrentSession()) return
      if (isCurrent() && isCurrentWorkspace(mediaId, 'ai', goal, analysisMode)) {
        const plan = { ...sidebar.value.plan, tasks }
        clearReport()
        sidebar.value.plan = plan
        sidebar.value.loading = true
        sidebar.value.statusMessage = '已按新计划重新提交，正在重新执行'
      }
      startTaskStream(mediaId, 'ai', goal, analysisMode)
    } catch (error) {
      if (isCurrent() && isCurrentWorkspace(mediaId, 'ai', goal, analysisMode)) {
        showMessage(error.message || '重新提交失败', true)
      }
    } finally {
      if (isCurrent() && isCurrentWorkspace(mediaId, 'ai', goal, analysisMode)) sidebar.value.rerunLoading = false
    }
  }

  /**
   * 流式追问：答案逐字追加到 content 末尾。首个字到达前不改动 content，
   * 失败时整段回滚；切换视频、换目标或重跑计划会中止请求并丢弃后到的内容。
   */
  const submitFollowUp = async () => {
    const isCurrent = captureWorkspace()
    const question = sidebar.value.followUp.trim()
    if (!question || sidebar.value.restoringTurns || sidebar.value.followUpLoading || sidebar.value.loading || sidebar.value.rerunLoading) return

    const mediaId = sidebar.value.mediaId
    const goal = sidebar.value.goal
    const analysisMode = sidebar.value.analysisMode || 'GENERAL'
    const isMine = () => isCurrent() && isCurrentWorkspace(mediaId, 'ai', goal, analysisMode)
    const base = sidebar.value.content
    const prefix = `${FOLLOW_UP_MARKER}${question}\n\n`
    const turnIndex = sidebar.value.turns.length
    if (!turnIndex) sidebar.value.reportText = base
    let answer = ''
    let meta = null

    abortFollowUp()
    const controller = new AbortController()
    followUpController = controller
    sidebar.value.followUpLoading = true

    const appendToken = text => {
      if (!isMine()) {
        controller.abort()
        return
      }
      if (!answer) {
        sidebar.value.followUp = ''
        sidebar.value.followUpStreaming = true
        sidebar.value.turns.push({ question, answer: '' })
        sidebar.value.content = base + prefix
        onAnswerAppended()
      }
      answer += text
      sidebar.value.turns[turnIndex].answer = answer
      sidebar.value.content = base + prefix + answer
    }

    try {
      if (demoMode) {
        meta = await streamDemoAnswer(demoLesson(mediaId).answer, appendToken, controller.signal)
      } else {
        const params = new URLSearchParams({ id: String(mediaId), question, goal, mode: analysisMode })
        await streamRequest(`/analysis/follow-up/stream?${params}`, { signal: controller.signal }, {
          token: data => appendToken(data?.text || ''),
          done: data => { meta = data },
          error: data => { throw new Error(data?.message || '追问失败，请稍后重试') }
        })
      }
      if (controller.signal.aborted || !isMine()) return
      if (!answer) throw new Error('模型没有返回内容，请换个问法再试')
      const followUpMeta = [...sidebar.value.followUpMeta]
      followUpMeta[turnIndex] = {
        citations: meta?.citations?.length || 0,
        supportRate: Number(meta?.supportRate) || 0
      }
      sidebar.value.followUpMeta = followUpMeta
    } catch (error) {
      if (controller.signal.aborted || error?.name === 'AbortError' || !isMine()) return
      sidebar.value.content = base
      sidebar.value.turns.splice(turnIndex)
      if (!sidebar.value.followUp) sidebar.value.followUp = question
      showMessage(error.message || '追问失败，请稍后重试', true)
    } finally {
      if (followUpController === controller) followUpController = null
      if (isMine()) {
        sidebar.value.followUpLoading = false
        sidebar.value.followUpStreaming = false
      }
    }
  }

  const searchEvidence = async () => {
    const query = sidebar.value.evidenceQuery.trim()
    if (!query || sidebar.value.evidenceLoading) return
    const requestVersion = ++evidenceRequestVersion
    const mediaId = sidebar.value.mediaId
    sidebar.value.evidenceLoading = true
    sidebar.value.evidenceError = ''
    sidebar.value.evidenceResults = []
    try {
      if (demoMode) {
        const demoResults = demoLesson(mediaId).evidence
          .filter(hit => (hit.claim + hit.content).includes(query))
          .map(hit => ({ startMs: hit.timestampMs, endMs: hit.timestampMs + 1000,
            source: hit.source, snippet: hit.content }))
        if (!demoResults.length) sidebar.value.evidenceError = '没有找到匹配的视频证据'
        if (requestVersion === evidenceRequestVersion) {
          sidebar.value.evidenceResults = demoResults
        }
        return
      }
      const params = new URLSearchParams({
        id: String(mediaId),
        query
      })
      const response = await apiRequest(`/analysis/evidence-search?${params}`)
      if (!response.ok) {
        const detail = await response.text()
        throw new Error(detail || '视频证据检索失败')
      }
      const results = await response.json()
      if (requestVersion !== evidenceRequestVersion || sidebar.value.mediaId !== mediaId) return
      sidebar.value.evidenceResults = Array.isArray(results) ? results : []
      if (!sidebar.value.evidenceResults.length) {
        sidebar.value.evidenceError = '没有找到匹配的视频证据'
      }
    } catch (error) {
      if (requestVersion !== evidenceRequestVersion || sidebar.value.mediaId !== mediaId) return
      sidebar.value.evidenceResults = []
      sidebar.value.evidenceError = error.message || '视频证据检索失败'
    } finally {
      if (requestVersion === evidenceRequestVersion && sidebar.value.mediaId === mediaId) {
        sidebar.value.evidenceLoading = false
      }
    }
  }

  const sendFeedback = async rating => {
    const isCurrent = captureWorkspace()
    if (sidebar.value.feedbackLoading || sidebar.value.feedback === rating) return
    if (demoMode) {
      sidebar.value.feedback = rating
      showMessage('演示反馈已记录')
      return
    }
    const mediaId = sidebar.value.mediaId
    const goal = sidebar.value.goal
    const analysisMode = sidebar.value.analysisMode || 'GENERAL'
    sidebar.value.feedbackLoading = true
    try {
      const response = await apiRequest('/analysis/agent-feedback', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ mediaId, goal, mode: analysisMode, rating })
      })
      if (!response.ok) throw new Error(await response.text())
      if (isCurrent() && isCurrentWorkspace(mediaId, 'ai', goal, analysisMode)) {
        sidebar.value.feedback = rating
        showMessage('反馈已记录')
      }
    } catch (error) {
      if (isCurrent() && isCurrentWorkspace(mediaId, 'ai', goal, analysisMode)) {
        showMessage(`❌ ${error.message}`, true)
      }
    } finally {
      if (isCurrent() && isCurrentWorkspace(mediaId, 'ai', goal, analysisMode)) sidebar.value.feedbackLoading = false
    }
  }

  const retryPlayback = () => {
    if (sidebar.value.mediaId && !sidebar.value.playbackLoading) {
      loadPlayback(sidebar.value.mediaId)
    }
  }

  const handlePlaybackError = () => {
    if (!sidebar.value.playbackUrl) return
    sidebar.value.playbackUrl = ''
    sidebar.value.playbackError = '视频无法播放：可能是播放地址不可用，或视频编码不受当前浏览器支持。请重新加载；链接导入的视频可重新导入后再试。'
  }

  const resetWorkspace = () => {
    savedAnalysis = null
    abortFollowUp()
    workspaceVersion += 1
    historyRequestVersion += 1
    evidenceRequestVersion += 1
    sidebar.value = createSidebarState()
  }

  const discardMediaWorkspace = mediaId => {
    taskStreams.stopMedia(mediaId)
    if (demoMode) {
      if (sidebar.value.mediaId === mediaId) resetWorkspace()
      return
    }
    try {
      localStorage.removeItem(goalDraftKey(mediaId))
      localStorage.removeItem(modeDraftKey(mediaId))
      localStorage.removeItem(legacyGoalDraftKey(mediaId))
      localStorage.removeItem(legacyModeDraftKey(mediaId))
    } catch {
      // Storage being unavailable should not block media deletion.
    }
    if (sidebar.value.mediaId === mediaId) resetWorkspace()
  }

  return {
    sidebar,
    playbackReport,
    goalPresets: GOAL_PRESETS,
    analysisModes: ANALYSIS_MODES,
    traceStages,
    renderedMarkdown,
    transcribe,
    loadTranscript,
    returnToAnalysis,
    closeSidebar,
    openAgent,
    submitAgent,
    startNewAnalysis,
    showDemoResult,
    startPlanEdit,
    cancelPlanEdit,
    addPlanTask,
    removePlanTask,
    rerunWithPlan,
    submitFollowUp,
    searchEvidence,
    sendFeedback,
    retryPlayback,
    handlePlaybackError,
    resetWorkspace,
    discardMediaWorkspace,
    formatPercent: value => `${Math.round((Number(value) || 0) * 100)}%`
  }
}

async function streamDemoAnswer(answer, onToken, signal) {
  const chunks = answer.match(/.{1,6}/gs) || []
  for (const chunk of chunks) {
    if (signal.aborted) return null
    await new Promise(resolve => setTimeout(resolve, 40))
    onToken(chunk)
  }
  return { citations: [{ label: '[08:42]', supported: true }, { label: '[02:08]', supported: true }], supportRate: 1 }
}

async function readSettledJson(result) {
  if (result.status !== 'fulfilled' || !result.value.ok) return null
  try {
    return await result.value.json()
  } catch (error) {
    console.warn('Agent metadata response is invalid', error)
    return null
  }
}

function modeTitle(value) {
  return ANALYSIS_MODES.find(m => m.value === value)?.title || value
}

function analysisScope(goal, mode) {
  return `${mode || 'GENERAL'}:${goal}`
}

function formatDuration(value) {
  const milliseconds = Number(value) || 0
  if (milliseconds < 1000) return `${Math.round(milliseconds)} 毫秒`
  return `${(milliseconds / 1000).toFixed(milliseconds < 10_000 ? 1 : 0)} 秒`
}

function goalDraftKey(mediaId) {
  return `folio:goal:${mediaId}`
}

function legacyGoalDraftKey(mediaId) {
  return `dovideo:goal:${mediaId}`
}

function readMigratedDraft(key, legacyKey, fallback) {
  try {
    const current = localStorage.getItem(key)
    if (current) return current
    const legacy = localStorage.getItem(legacyKey)
    if (!legacy) return fallback
    try {
      localStorage.setItem(key, legacy)
      localStorage.removeItem(legacyKey)
    } catch {
      // Quota or private mode failure keeps the legacy draft intact for a later retry.
    }
    return legacy
  } catch {
    return fallback
  }
}

function writeDraft(key, legacyKey, value) {
  try {
    localStorage.setItem(key, value)
    try {
      localStorage.removeItem(legacyKey)
    } catch {
      // The new key is already persisted; legacy cleanup is best-effort.
    }
  } catch {
    // Private browsing can disable storage; the current session still works.
  }
}

function loadGoalDraft(mediaId) {
  if (!mediaId) return DEFAULT_GOAL
  return readMigratedDraft(goalDraftKey(mediaId), legacyGoalDraftKey(mediaId), DEFAULT_GOAL)
}

function saveGoalDraft(mediaId, goal) {
  const trimmed = goal?.trim()
  if (!mediaId || !trimmed) return
  writeDraft(goalDraftKey(mediaId), legacyGoalDraftKey(mediaId), trimmed)
}

function modeDraftKey(mediaId) {
  return `folio:mode:${mediaId}`
}

function legacyModeDraftKey(mediaId) {
  return `dovideo:mode:${mediaId}`
}

function loadModeDraft(mediaId) {
  if (!mediaId) return 'GENERAL'
  return readMigratedDraft(modeDraftKey(mediaId), legacyModeDraftKey(mediaId), 'GENERAL')
}

// 只持久化“具体模式”。AUTO 是临时选择,落定后才是真实模式;绝不把 AUTO 写进草稿,
// 否则重开时会用 AUTO 去查状态(后端按 GENERAL 解析),反而查不回真正的结果。
function saveModeDraft(mediaId, mode) {
  if (!mediaId || !mode || mode === 'AUTO') return
  writeDraft(modeDraftKey(mediaId), legacyModeDraftKey(mediaId), mode)
}
