<template>
  <section
    class="inspector"
    :aria-label="item?.filename ? `${item.filename} · 分析面板` : '分析面板'"
    @keydown.esc="isAi && tool && closeTool()"
  >
    <header class="panel-head">
      <template v-if="s.type === 'text'">
        <button class="icon-button" type="button" aria-label="返回分析" title="返回分析" @click="emit('back')">
          <svg viewBox="0 0 24 24" aria-hidden="true"><path d="M20 12H4m7-7-7 7 7 7"/></svg>
        </button>
        <h2>文字稿</h2>
        <button v-if="s.content && !s.loading" class="btn btn-quiet push" type="button" @click="emit('copy')">复制全文</button>
      </template>
      <template v-else-if="s.loading || composing">
        <h2>{{ s.loading ? '分析进度' : '分析设置' }}</h2>
        <span v-if="s.loading" class="clock push">{{ elapsedLabel }}</span>
      </template>
      <template v-else-if="tool">
        <button ref="backButton" class="icon-button" type="button" aria-label="返回" title="返回" @click="closeTool">
          <svg viewBox="0 0 24 24" aria-hidden="true"><path d="M20 12H4m7-7-7 7 7 7"/></svg>
        </button>
        <h2>{{ tool === 'search' ? '检索原片' : '核验与计划' }}</h2>
      </template>
      <template v-else>
        <div class="tabs" role="tablist" aria-label="视频分析" @keydown="changeTabByKey">
          <button
            v-for="entry in tabs"
            :id="`tab-${entry.key}`"
            :key="entry.key"
            type="button"
            role="tab"
            aria-controls="analysis-view"
            :tabindex="tab === entry.key ? 0 : -1"
            :aria-selected="tab === entry.key"
            @click="selectedTab = entry.key"
          >{{ entry.text }}</button>
        </div>
        <button ref="detailsButton" class="icon-button push" type="button" title="核验与计划" aria-label="核验与计划" @click="openDetails">
          <svg viewBox="0 0 24 24" aria-hidden="true"><path d="m12 3 8 3v5c0 5-4 8-8 10-4-2-8-5-8-10V6zM8.5 12l2.5 2.5 4.5-5"/></svg>
        </button>
        <button ref="searchButton" class="icon-button" type="button" title="检索原片" aria-label="检索原片" @click="tool = 'search'">
          <svg viewBox="0 0 24 24" aria-hidden="true"><circle cx="10" cy="10" r="7"/><path d="m15 15 6 6"/></svg>
        </button>
      </template>
    </header>

    <label v-if="isAi && !s.loading && !tool && s.reports.length" class="history">
      <span>历史报告</span>
      <select :value="reportIndex" :disabled="busy" @change="selectReport">
        <option value="-1" disabled>选择报告</option>
        <option v-for="(report, i) in s.reports" :key="i" :value="i">
          {{ reportLabel(report) }}
        </option>
      </select>
    </label>
    <div v-if="ready && s.timeline?.incompleteBranches?.length" class="recovery">
      <span>{{ missingLabels }}识别不完整</span>
      <button class="btn btn-ghost" type="button" :disabled="busy" @click="ws.submitAgent()">补充解析</button>
    </div>

    <TranscriptReader
      v-if="!isAi && !s.loading" :content="s.content" :track="s.transcript" :error="s.error"
      :segments="segments" :active="activeSpeech"
      @seek="emit('seek', $event)" @reload="ws.loadTranscript()"
      @retry="ws.transcribe(s.mediaId)" @rerun="ws.transcribe(s.mediaId, true)"
    />
    <div v-else
      id="analysis-view"
      ref="scrollArea"
      class="scroll-area"
      :class="{ 'clips-view': hasTabs && tab === 'clips' }"
      :role="hasTabs ? 'tabpanel' : undefined"
      :aria-labelledby="hasTabs ? `tab-${tab}` : undefined"
      tabindex="0"
      @click="handleTimestamp"
    >
      <p v-if="s.error" class="error" role="alert">{{ s.error }}</p>

      <template v-if="s.loading">
        <div class="running">
          <BrandMark :size="23" spinning />
          <div>
            <strong role="status">{{ s.statusMessage || (isAi ? '正在分析原片' : '正在识别视频语音') }}</strong>
            <p v-if="s.streamOffline" class="warning">连接中断，正在第 {{ s.streamRetry }} 次重连。</p>
            <p class="muted">可以先查看其他视频，任务会在后台继续。</p>
          </div>
        </div>
        <AgentPanel v-if="isAi" :ws="ws" view="progress" />
      </template>
      <form v-else-if="composing" id="analysis-form" class="compose" @submit.prevent="ws.submitAgent()">
        <div class="form-row">
          <label for="agent-goal">分析目标</label>
          <span class="muted num">{{ s.goal.length }} / 500</span>
        </div>
        <textarea
          id="agent-goal" v-model="s.goal" class="field" rows="4" maxlength="500"
          placeholder="写下想从这段视频中了解的内容"
          @keydown="submitShortcut($event, ws.submitAgent)"
        ></textarea>
        <div class="presets" role="group" aria-label="常用目标">
          <button
            v-for="preset in ws.goalPresets" :key="preset.title" class="btn btn-ghost" type="button"
            :title="preset.description" :aria-pressed="s.goal === preset.prompt" @click="s.goal = preset.prompt"
          >{{ preset.title }}</button>
        </div>
        <div class="mode-title" id="mode-title">分析模式</div>
        <div class="modes" role="group" aria-labelledby="mode-title">
          <button
            v-for="mode in ws.analysisModes" :key="mode.value" type="button"
            :aria-pressed="s.analysisMode === mode.value" :title="mode.description"
            @click="s.analysisMode = mode.value"
          >{{ mode.title }}</button>
        </div>
        <p class="muted" aria-live="polite">{{ currentMode?.description }}</p>
      </form>

      <AgentPanel v-else-if="tool" :key="tool" :ws="ws" :view="tool" @seek="emit('seek', $event)" />

      <template v-else-if="tab === 'clips'">
        <button
          v-for="(clip, index) in clips"
          :key="index"
          type="button"
          class="clip"
          :aria-current="index === currentClipIndex ? 'true' : undefined"
          @click="selectClip(index)"
        >
          <span class="clock">{{ clock(clip.seconds) }}</span>
          <span class="clip-body">
            <span class="clip-heading">
              <strong>{{ clip.title }}</strong>
              <span v-if="clip.source" class="source">
                <svg v-if="clip.source === '语音'" viewBox="0 0 24 24" aria-hidden="true">
                  <path d="M3 10v4M7.5 6v12M12 3v18M16.5 7v10M21 10v4"/>
                </svg>
                <svg v-else viewBox="0 0 24 24" aria-hidden="true">
                  <path d="M3 9V4h6M15 4h6v5M21 15v5h-6M9 20H3v-5M4 18l6-7 5 5 2-3 4 5M16 8h.5"/>
                </svg>
                {{ clip.source }}
              </span>
            </span>
            <span v-if="clip.text" class="excerpt">{{ clip.text }}</span>
          </span>
        </button>
        <div v-if="!clips.length" class="empty">
          <p>这份结果没有可定位的引用片段。</p>
          <button class="btn btn-ghost" type="button" @click="selectedTab = 'notes'">查看{{ noteLabel }}</button>
          <button class="btn btn-quiet" type="button" @click="tool = 'search'">检索原片</button>
        </div>
      </template>

      <template v-else-if="tab === 'notes'">
        <div class="note-head">
          <span class="muted">{{ currentMode?.title }}模式</span>
          <button class="btn btn-quiet" type="button" @click="openDetails">核验与计划</button>
          <button class="btn btn-quiet" type="button" :disabled="!s.content" @click="emit('copy')">复制全文</button>
        </div>
        <p v-if="s.evaluation?.criticPassed === false" class="warning">核验未完全通过，请结合原片确认内容。</p>
        <div v-if="mainHtml" class="md" v-html="mainHtml"></div>
        <p v-else class="muted">本次分析没有生成可展示的内容。</p>
        <div class="answer-tools">
          <button class="btn btn-ghost" type="button" :disabled="s.rerunLoading || s.followUpLoading" @click="ws.startNewAnalysis()">
            换个目标
          </button>
          <span class="muted push">有帮助吗</span>
          <button
            v-for="vote in votes" :key="vote.value" class="icon-button" type="button"
            :title="vote.label" :aria-label="vote.label" :aria-pressed="s.feedback === vote.value"
            :disabled="s.feedbackLoading || s.rerunLoading" @click="ws.sendFeedback(vote.value)"
          >
            <svg :class="{ inverted: vote.value < 0 }" viewBox="0 0 24 24" aria-hidden="true">
              <path d="M7 11v9H3v-9zM7 11l4-7a2 2 0 0 1 3 2l-1 4h5.5a2 2 0 0 1 2 2.4l-1.3 6A2 2 0 0 1 17.2 20H7"/>
            </svg>
          </button>
        </div>
      </template>

      <div v-else class="follow-ups">
        <p v-if="s.restoringTurns" class="muted">正在载入历史追问…</p>
        <p v-else-if="!followUps.length && !s.followUpLoading" class="muted">在下方输入问题，回答会附上可回看的原片时间戳。</p>
        <article v-for="(turn, index) in followUps" :key="index" class="reply">
          <h3>{{ turn.question }}</h3>
          <div
            class="md"
            :aria-busy="s.followUpStreaming && index === followUps.length - 1"
            v-html="turn.html"
          ></div>
          <p v-if="turn.meta" class="muted">
            <template v-if="turn.meta.citations">引用 {{ turn.meta.citations }} 处原片 · 引用核验通过率 {{ ws.formatPercent(turn.meta.supportRate) }}
              <span v-if="turn.meta.supportRate < 1" class="warning"> · 请结合原片核对未通过的引用</span></template>
            <template v-else>这条回答没有引用时间戳，请结合原片确认。</template>
          </p>
        </article>
        <div v-if="s.followUpLoading && !s.followUpStreaming" class="running" role="status">
          <BrandMark :size="18" spinning />正在检索与问题相关的片段…
        </div>
      </div>
    </div>

    <footer v-if="composing" class="compose-foot">
      <button form="analysis-form" class="btn btn-primary" type="submit" :disabled="!s.goal.trim()">
        <svg viewBox="0 0 24 24" aria-hidden="true"><path d="m6 4 13 8-13 8z" fill="currentColor"/></svg>
        {{ s.error ? '重新分析' : '开始分析' }}
      </button>
    </footer>
    <form v-else-if="hasTabs" class="ask" @submit.prevent="ask">
      <label for="agent-follow-up" class="sr-only">围绕这段视频继续追问</label>
      <textarea
        id="agent-follow-up" v-model="s.followUp" rows="1" maxlength="500" :disabled="busy"
        :placeholder="s.followUpLoading ? '正在回答…' : '围绕这段视频继续追问'"
        @keydown="submitShortcut($event, ask, true)"
      ></textarea>
      <button class="btn btn-primary send" type="submit" aria-label="发送追问" title="发送追问" :disabled="busy || !s.followUp.trim()">
        <svg viewBox="0 0 24 24" aria-hidden="true"><path d="M12 20V4M5 11l7-7 7 7"/></svg>
      </button>
    </form>
  </section>
</template>

<script setup>
import { computed, nextTick, ref, watch } from 'vue'
import { clock } from '../timeline.js'
import { renderMarkdown } from '../markdown.js'
import AgentPanel from './AgentPanel.vue'
import TranscriptReader from './TranscriptReader.vue'
import BrandMark from './BrandMark.vue'

const props = defineProps({
  ws: { type: Object, required: true },
  item: { type: Object, default: null },
  clips: { type: Array, default: () => [] },
  segments: { type: Array, default: () => [] },
  activeSpeech: { type: Number, default: -1 },
  activeSeconds: { type: Number, default: null }
})
const emit = defineEmits(['copy', 'back', 'seek'])
const votes = [{ value: 1, label: '有帮助' }, { value: -1, label: '需要改进' }]
const s = computed(() => props.ws.sidebar)
const isAi = computed(() => s.value.type === 'ai')
const composing = computed(() => isAi.value && !s.value.loading && s.value.mode === 'compose')
const ready = computed(() => isAi.value && !s.value.loading && !composing.value)
const busy = computed(() => s.value.restoringTurns || s.value.followUpLoading || s.value.rerunLoading)
const currentMode = computed(() => props.ws.analysisModes.find(mode => mode.value === s.value.analysisMode))
const noteLabel = computed(() => ({
  REVIEW: '审查报告', CREATION: '创作方案', GENERAL: '分析报告'
})[s.value.analysisMode] || '学习笔记')
const tabs = computed(() => [
  { key: 'clips', text: '引用片段' },
  { key: 'notes', text: noteLabel.value },
  { key: 'questions', text: '追问' }
])
// Metadata can arrive after the report. Only change the default while no tab has been chosen.
const selectedTab = ref('')
const tab = computed(() => selectedTab.value || (props.clips.length ? 'clips' : 'notes'))
const selectedClip = ref(-1)
const currentClipIndex = computed(() => {
  if (props.clips[selectedClip.value]?.seconds === props.activeSeconds) return selectedClip.value
  return props.clips.findIndex(clip => clip.seconds === props.activeSeconds)
})
const tool = ref('')
const hasTabs = computed(() => ready.value && !tool.value)
const scrollArea = ref(null)
const backButton = ref(null)
const searchButton = ref(null)
const detailsButton = ref(null)
const elapsedSeconds = ref(0)
const elapsedLabel = computed(() => clock(elapsedSeconds.value))

const reportIndex = computed(() => !ready.value ? -1 : s.value.reports.findIndex(
  report => report.mode === s.value.analysisMode && report.goal === s.value.goal))
const missingLabels = computed(() => (s.value.timeline?.incompleteBranches || [])
  .map(name => name === 'ASR' ? '语音' : '画面').join('和'))
function reportLabel(report) {
  const mode = props.ws.analysisModes.find(option => option.value === report.mode)?.title
  return `${report.updatedAt?.slice(0, 10) || ''} · ${mode} · ${report.goal}`
}
function selectReport(event) {
  const report = s.value.reports[Number(event.target.value)]
  if (report) props.ws.openAgent(props.item, report)
}
const mainHtml = computed(() => renderMarkdown(s.value.reportText || s.value.content))
const followUps = computed(() => s.value.turns.map(({ question, answer }, index) => ({
  question, html: renderMarkdown(answer), meta: s.value.followUpMeta[index]
})))

watch([s, () => s.value.mediaId, () => s.value.type, () => s.value.mode, () => s.value.loading], ([panel], [previous, , type]) => {
  if (panel === previous && (panel.type === 'text' || type === 'text')) return
  selectedTab.value = ''
  selectedClip.value = -1
  tool.value = ''
  if (scrollArea.value) scrollArea.value.scrollTop = 0
})

watch([() => s.value.loading, () => s.value.mediaId, () => s.value.type], ([loading], _, onCleanup) => {
  elapsedSeconds.value = 0
  if (!loading) return
  const start = Date.now()
  const timer = setInterval(() => { elapsedSeconds.value = Math.floor((Date.now() - start) / 1000) }, 1000)
  onCleanup(() => clearInterval(timer))
}, { immediate: true })

watch([tab, tool], () => {
  if (scrollArea.value) scrollArea.value.scrollTop = 0
}, { flush: 'post' })

// Keep the selected cue visible without moving the player or the surrounding page.
watch([scrollArea, currentClipIndex, () => props.clips.length, hasTabs, tab], () => {
  if (!hasTabs.value || tab.value !== 'clips') return
  const area = scrollArea.value
  const active = area?.querySelector('.clip[aria-current]')
  if (!active) return
  if (active.offsetTop < area.scrollTop || active.offsetHeight > area.clientHeight) area.scrollTop = active.offsetTop
  else if (active.offsetTop + active.offsetHeight > area.scrollTop + area.clientHeight) {
    area.scrollTop = active.offsetTop + active.offsetHeight - area.clientHeight
  }
}, { flush: 'post' })

watch([scrollArea, () => props.activeSeconds, () => s.value.content, hasTabs, tab], () => {
  if (!scrollArea.value || !hasTabs.value || tab.value === 'clips') return
  const current = props.activeSeconds == null ? null : `#video-t=${Math.floor(props.activeSeconds)}`
  for (const link of scrollArea.value.querySelectorAll('.md a[href^="#video-t="]')) {
    if (link.getAttribute('href') === current) link.setAttribute('aria-current', 'time')
    else link.removeAttribute('aria-current')
  }
}, { flush: 'post' })

function selectClip(index) {
  selectedClip.value = index
  emit('seek', props.clips[index].seconds)
}

function changeTabByKey(event) {
  const keys = tabs.value.map(entry => entry.key)
  const index = keys.indexOf(tab.value)
  const positions = {
    ArrowLeft: (index + keys.length - 1) % keys.length,
    ArrowRight: (index + 1) % keys.length,
    Home: 0,
    End: keys.length - 1
  }
  const position = positions[event.key]
  if (!Number.isInteger(position)) return
  event.preventDefault()
  selectedTab.value = keys[position]
  event.currentTarget.children[position].focus()
}

function handleTimestamp(event) {
  const link = event.target.closest('a[href^="#video-t="]')
  if (!link) return
  event.preventDefault()
  const seconds = Number(link.getAttribute('href').slice('#video-t='.length))
  if (!Number.isFinite(seconds) || seconds < 0) return
  // Report timestamps are printed to the second, while the timeline retains milliseconds.
  const clip = props.clips.find(entry => Math.floor(entry.seconds) === seconds)
  emit('seek', clip?.seconds ?? seconds)
}

function submitShortcut(event, handler, plainEnter = false) {
  if (event.key !== 'Enter' || event.isComposing || event.shiftKey) return
  if (!plainEnter && !event.ctrlKey && !event.metaKey) return
  event.preventDefault()
  handler()
}

function ask() {
  if (busy.value || !s.value.followUp.trim()) return
  selectedTab.value = 'questions'
  props.ws.submitFollowUp()
  scrollToLatest()
}

async function openDetails() {
  if (!ready.value) return
  tool.value = 'details'
  await nextTick()
  backButton.value?.focus({ preventScroll: true })
}

async function closeTool() {
  const opener = tool.value === 'search' ? searchButton : detailsButton
  tool.value = ''
  await nextTick()
  opener.value?.focus({ preventScroll: true })
}

async function scrollToLatest() {
  await nextTick()
  if (!hasTabs.value || tab.value !== 'questions') return
  const area = scrollArea.value
  const entry = area?.querySelector('.follow-ups > :last-child')
  if (entry) area.scrollTop = entry.offsetTop
}

defineExpose({ scrollToLatest, openDetails })
</script>

<style scoped>
.inspector {
  --gutter: 18px;
  container: inspector / size;
  min-height: 0;
  min-width: 0;
  display: flex;
  flex-direction: column;
  background: #1e2023;
  border-left: 1px solid var(--line);
  color: var(--ink);
}
.panel-head, .tabs, .form-row, .answer-tools, .running, .clip, .clip-heading, .source, .ask, .note-head {
  display: flex;
  align-items: center;
}
.panel-head {
  flex: none;
  height: 53px;
  margin: 0 calc(var(--gutter) + 4px);
  gap: 6px;
  border-bottom: 1px solid #393c41;
}
.history, .recovery {
  display: flex;
  align-items: center;
  flex: none;
  gap: 10px;
  color: var(--ink-3);
  padding: 6px var(--gutter);
  font-size: 13px;
  border-bottom: 1px solid #393c41;
}
.history select {
  flex: 1;
  min-width: 0;
  max-width: 100%;
  border: 1px solid var(--line);
  background: var(--surface);
  color: var(--ink);
  border-radius: 5px;
  height: 32px;
  text-overflow: ellipsis;
}
.recovery { color: var(--warn); justify-content: space-between; }
.recovery .btn { min-height: 30px; font-size: 13px; }
.panel-head h2 { font-size: 16px; font-weight: 600; }
.push { margin-left: auto; }
.tabs { align-self: stretch; gap: 26px; }
.tabs button { height: 100%; position: relative; color: var(--ink-3); font-size: 15px; white-space: nowrap; }
.tabs [aria-selected="true"] { color: var(--brand); font-weight: 600; }
.tabs [aria-selected="true"]::after { content: ""; position: absolute; inset: auto 0 -1px; height: 2px; background: currentColor; }
.icon-button {
  flex: none;
  width: 32px;
  height: 32px;
  display: grid;
  place-items: center;
  color: var(--ink-3);
  border-radius: 5px;
}
.panel-head .icon-button:last-child { margin-right: -7px; }
.panel-head .icon-button:first-child { margin-left: -7px; }
.inspector svg:not(.brand-mark) {
  width: 18px;
  height: 18px;
  stroke: currentColor;
  fill: none;
  stroke-width: 1.8;
  stroke-linecap: round;
  stroke-linejoin: round;
}
.inspector [aria-pressed="true"] { color: var(--brand); background: var(--brand-soft); box-shadow: inset 0 0 0 1px #667a4b; }
.scroll-area {
  flex: 1;
  min-height: 0;
  min-width: 0;
  position: relative;
  overflow: auto;
  overscroll-behavior: contain;
  outline-offset: -2px;
  padding: 16px calc(var(--gutter) + 4px);
  overflow-wrap: anywhere;
}
.clips-view { padding: 13px var(--gutter) 0; }
.clip {
  width: 100%;
  min-height: 89px;
  text-align: left;
  padding: 13px 14px;
  gap: 14px;
  border-radius: 6px;
  line-height: 1.45;
  overflow-wrap: anywhere;
}
.clip[aria-current] { background: var(--brand-soft); box-shadow: inset 0 0 0 1px #586348; }
.clock { font: 600 16px/1.2 var(--font-mono); min-width: 53px; color: var(--brand); flex: none; }
.clip-body { flex: 1; min-width: 0; }
.clip-heading { gap: 8px; }
.clip-heading strong { font-size: 16px; font-weight: 600; }
.source { gap: 4px; flex: none; color: #cdd1d7; margin-left: auto; font-size: 12px; }
.inspector .source svg { width: 15px; height: 15px; }
.excerpt { display: block; margin-top: 6px; color: #c2c7ca; font-size: 14px; }
.empty { padding: 20px 8px; color: var(--ink-3); text-align: center; }
.empty p { margin-bottom: 15px; }

.ask {
  flex: none;
  gap: 10px;
  padding: 8px 9px 8px 13px;
  min-height: 47px;
  margin: 12px var(--gutter) 16px;
  border: 1px solid #43474b;
  border-radius: 6px;
  background: #151719;
}
.ask:focus-within { border-color: var(--brand); }
.ask textarea {
  flex: 1;
  min-width: 0;
  max-height: 80px;
  border: 0;
  padding: 0;
  line-height: 1.5;
  outline: none;
  resize: none;
  background: transparent;
  field-sizing: content;
}
.ask textarea::placeholder { color: var(--ink-3); }
.send { width: 29px; min-height: 29px; height: 29px; padding: 0; flex: none; }
.running { gap: 12px; padding-bottom: 16px; border-bottom: 1px solid var(--line); }
.running .muted { margin-top: 5px; }
.muted { color: var(--ink-3); font-size: 13px; line-height: 1.65; }
.warning, .error { margin-bottom: 12px; color: var(--warn); font-size: 13px; }
.error { color: var(--danger); }
.compose { display: grid; gap: 10px; }
.form-row, .mode-title { font-weight: 600; }
.form-row { justify-content: space-between; }
.form-row .muted { font-size: 12px; font-weight: 400; }
.compose textarea { resize: vertical; min-height: 90px; line-height: 1.6; }
.presets, .modes { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 6px; }
.presets .btn, .modes button { min-height: 34px; padding: 0 3px; font-size: 13px; }
.mode-title { margin-top: 10px; }
.modes { grid-template-columns: repeat(5, minmax(0, 1fr)); }
.modes button { color: var(--ink-3); border-radius: 5px; box-shadow: inset 0 0 0 1px var(--line-strong); }
.compose-foot { padding: 10px calc(var(--gutter) + 4px) 16px; }
.compose-foot .btn { width: 100%; min-height: 40px; }

.note-head { gap: 4px; margin: -4px 0 12px; padding-bottom: 8px; border-bottom: 1px solid var(--line); }
.note-head .muted { margin-right: auto; }
.note-head .btn, .answer-tools .btn, .panel-head .btn { min-height: 32px; padding: 0 8px; font-size: 13px; }
.note-head .btn:first-of-type { color: var(--brand); }
.answer-tools { gap: 5px; padding: 14px 0 5px; border-top: 1px solid var(--line); }
.inverted { transform: rotate(180deg); }
.reply + .reply, .follow-ups .running { border-top: 1px solid var(--line); padding-top: 16px; margin-top: 16px; }
.reply h3 { color: var(--ink); font-size: 16px; line-height: 1.6; margin: 0 0 12px; white-space: pre-wrap; }
.md { color: var(--ink-2); line-height: 1.8; font-size: 14px; }
.md :deep(h1), .md :deep(h2), .md :deep(h3) {
  margin: 19px 0 7px;
  color: var(--ink);
  font-size: 16px;
  line-height: 1.5;
}
.md :deep(h1), .md > :deep(h2:first-child) { font-size: 19px; }
.md > :deep(:first-child) { margin-top: 0; }
.md :deep(p), .md :deep(ul), .md :deep(ol) { margin: 0 0 12px; }
.md :deep(ul), .md :deep(ol) { padding-left: 20px; }
.md :deep(li) { margin: 6px 0; }
.md :deep(li::marker) { color: var(--ink-4); }
.md :deep(strong) { color: var(--ink); }
.md :deep(pre), .md :deep(blockquote) {
  margin: 0 0 12px;
  padding: 10px 13px;
  border-radius: 6px;
  background: var(--surface);
  overflow-x: auto;
}
.md :deep(blockquote p:last-child) { margin: 0; }
.md :deep(code) { background: var(--surface); padding: 2px 4px; border-radius: 3px; font: 13px var(--font-mono); }
.md :deep(pre code) { padding: 0; }
.md :deep(table) { display: block; overflow-x: auto; margin: 0 0 14px; border-collapse: collapse; font-size: 13px; }
.md :deep(th), .md :deep(td) { min-width: 6em; padding: 7px; border: 1px solid var(--line); text-align: left; }
.md :deep(th) { color: var(--ink); background: var(--surface); }
.md :deep(a[href^="#video-t="]) {
  display: inline-flex;
  align-items: center;
  margin: 0 2px;
  padding: 3px 6px;
  gap: 5px;
  border-radius: 4px;
  font: 600 13px/1.2 var(--font-mono);
  color: var(--brand);
  background: var(--brand-soft);
  text-decoration: none;
}
.md :deep(a[href^="#video-t="])::before { content: ""; border-left: 5px solid; border-block: 4px solid transparent; }
.md :deep(a[aria-current="time"]) { background: var(--brand); color: var(--bg); }
.md[aria-busy="true"] > :deep(:last-child)::after {
  content: "";
  display: inline-block;
  width: 6px;
  height: 1em;
  vertical-align: -2px;
  margin-left: 4px;
  background: var(--brand);
  animation: caret 1s steps(2, start) infinite;
}
@keyframes caret { to { visibility: hidden; } }
@media (prefers-reduced-motion: reduce) {
  .md[aria-busy="true"] > :deep(:last-child)::after { animation: none; }
}
@media (hover: hover) {
  .tabs button:hover { color: var(--ink); }
  .clip:not([aria-current]):hover, .icon-button:not([aria-pressed="true"]):hover, .modes button[aria-pressed="false"]:hover {
    background: var(--line);
    color: var(--ink);
  }
  .md :deep(a[href^="#video-t="]:hover) { background: var(--brand); color: var(--bg); }
}
@media (max-width: 780px) {
  .inspector { --gutter: 12px; border-left: 0; }
  .panel-head { height: 48px; }
  .clips-view { padding: 11px 9px 0; }
  .ask { margin: 8px 12px max(10px, env(safe-area-inset-bottom)); padding-block: 6px; min-height: 43px; }
  .ask textarea, .compose textarea { font-size: 16px; }
  .ask textarea::placeholder { font-size: 14px; }
}
@container inspector (max-width: 399px) {
  .tabs { gap: 18px; }
  .clip { gap: 9px; padding: 9px 10px; min-height: 67px; }
  .clip-heading strong, .clock { font-size: 15px; }
  .excerpt { margin-top: 4px; font-size: 13px; }
}
@container inspector (max-width: 354px) {
  .tabs { gap: 13px; }
  .tabs button { font-size: 14px; }
  .clip { padding-inline: 8px; }
  .clock { min-width: 45px; }
}
@container inspector (max-height: 365px) {
  .clip { min-height: 65px; padding-block: 8px; }
  .excerpt { margin-top: 3px; }
  .compose-foot { padding-block: 6px 10px; }
}
</style>
