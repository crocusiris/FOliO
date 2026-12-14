<template>
  <section class="thread-wrap" aria-label="FOliO 对话区">
    <!-- 融入主画布的轻量粘性顶栏（P-15） -->
    <header class="thread-head">
      <div class="head-left">
        <button
          v-if="railCollapsed"
          class="btn btn-quiet head-icon"
          type="button"
          aria-label="展开侧边栏"
          title="展开侧边栏"
          @click="emit('expand-rail')"
        >
          <svg width="17" height="17" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><rect x="3" y="4" width="18" height="16" rx="3"/><path d="M9 4v16"/></svg>
        </button>
        <h1 :title="filename">{{ filename }}</h1>
        <span v-if="isAi" class="mode-chip">{{ modeLabel }}</span>
        <span v-else class="mode-chip neutral">文字稿</span>
      </div>

      <div class="head-actions">
        <template v-if="isAi">
          <button class="btn btn-quiet" type="button" :disabled="!ready" :title="ready ? null : '视频处理完成后可用'" @click="emit('transcribe')">文字稿</button>
          <button class="btn btn-quiet" type="button" :disabled="!ready" :title="ready ? null : '视频处理完成后可用'" @click="emit('download-audio')">下载音频</button>
          <button v-if="hasResult" class="btn btn-ghost" type="button" @click="emit('export')">导出 Markdown</button>
        </template>
        <template v-else>
          <button class="btn btn-quiet" type="button" @click="emit('back')">返回分析</button>
          <button class="btn btn-ghost" type="button" :disabled="!s.content" @click="emit('copy')">复制全文</button>
          <button class="btn btn-ghost" type="button" :disabled="!s.content" @click="emit('export')">导出文本</button>
        </template>

        <button
          class="btn btn-quiet head-icon panel-toggle"
          :class="{ 'is-on': panelOpen }"
          type="button"
          :aria-pressed="panelOpen"
          :aria-label="panelOpen ? '收起原片与证据面板' : '打开原片与证据面板'"
          :title="panelOpen ? '收起原片与证据面板' : '打开原片与证据面板'"
          @click="emit('toggle-panel')"
        >
          <svg width="17" height="17" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><rect x="3" y="4" width="18" height="16" rx="3"/><path d="M15 4v16"/></svg>
        </button>
      </div>
    </header>

    <div ref="threadEl" class="thread" @click="handleThreadClick">
      <div class="thread-col">
        <!-- 文字稿模式 -->
        <template v-if="!isAi">
          <div v-if="s.loading" class="turn agent">
            <BrandMark :size="22" spinning />
            <div class="running" role="status" aria-live="polite">
              <strong>{{ loadingHeadline }}</strong>
              <p v-if="s.streamOffline" class="warn">连接中断，正在自动重连（第 {{ s.streamRetry }} 次），任务仍在服务端继续</p>
              <p class="muted">可以先查看别的视频，转写完成后会提示你。</p>
            </div>
          </div>
          <p v-else-if="s.error" class="inline-error" role="alert">{{ s.error }}</p>
          <template v-else-if="s.content">
            <p class="transcript-meta num">全文共 {{ s.content.length.toLocaleString('zh-CN') }} 字</p>
            <pre class="transcript">{{ s.content }}</pre>
          </template>
          <p v-else class="muted">这个视频还没有可展示的文字稿。</p>
        </template>

        <!-- Agent 模式 -->
        <template v-else>
          <!-- 设定分析目标 -->
          <div v-if="composing" class="compose-intro">
            <BrandMark :size="28" />
            <div class="compose-copy">
              <h2 class="serif-lead">想从这段视频里得到什么？</h2>
              <p class="muted">选一个常用产物，或在下方写下你的目标。每条结论都会附上原视频时间戳。</p>
            </div>
            <div class="presets">
              <button
                v-for="preset in ws.goalPresets"
                :key="preset.title"
                type="button"
                class="preset"
                :class="{ active: s.goal === preset.prompt }"
                :aria-pressed="s.goal === preset.prompt"
                @click="s.goal = preset.prompt"
              >
                <strong>{{ preset.title }}</strong>
                <span>{{ preset.description }}</span>
              </button>
            </div>
          </div>

          <p v-if="s.error" class="inline-error" role="alert">{{ s.error }}</p>

          <!-- 对话结果流 -->
          <template v-if="!composing">
            <div class="turn user">
              <p class="bubble-user">{{ s.goal }}</p>
            </div>

            <div class="turn agent">
              <BrandMark :size="22" :spinning="s.loading" class="turn-mark" />
              <div class="agent-body">
                <div v-if="s.loading" class="running" role="status" aria-live="polite">
                  <strong>{{ loadingHeadline }}</strong>
                  <p v-if="s.streamOffline" class="warn">连接中断，正在自动重连（第 {{ s.streamRetry }} 次），任务仍在服务端继续</p>
                  <p class="muted">可以先看别的视频，任务会在后台继续执行，完成后会提醒你。</p>
                </div>

                <div v-else-if="mainHtml" class="md" v-html="mainHtml"></div>

                <div v-if="!s.loading && hasResult" class="answer-tools">
                  <button class="btn btn-quiet tool-btn" type="button" @click="emit('copy')">
                    <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><rect x="9" y="9" width="11" height="11" rx="2"/><path d="M5 15H4a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2h9a2 2 0 0 1 2 2v1"/></svg>
                    <span>复制</span>
                  </button>
                  <button class="btn btn-quiet tool-btn" type="button" @click="ws.startNewAnalysis()">
                    <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M3 12a9 9 0 1 0 3-6.7L3 8"/><path d="M3 3v5h5"/></svg>
                    <span>换个目标</span>
                  </button>
                  <span class="tools-gap"></span>
                  <span class="tools-label">有帮助吗</span>
                  <button
                    class="btn btn-quiet vote"
                    type="button"
                    :class="{ on: s.feedback === 1 }"
                    :aria-pressed="s.feedback === 1"
                    :disabled="s.feedbackLoading"
                    aria-label="有帮助"
                    @click="ws.sendFeedback(1)"
                  >
                    <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="M7 11v9H4v-9zM7 11l4-7a2 2 0 0 1 3 2l-1 4h5.5a2 2 0 0 1 2 2.4l-1.3 6A2 2 0 0 1 17.2 20H7"/></svg>
                  </button>
                  <button
                    class="btn btn-quiet vote"
                    type="button"
                    :class="{ on: s.feedback === -1 }"
                    :aria-pressed="s.feedback === -1"
                    :disabled="s.feedbackLoading"
                    aria-label="需要改进"
                    @click="ws.sendFeedback(-1)"
                  >
                    <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" style="transform: rotate(180deg)"><path d="M7 11v9H4v-9zM7 11l4-7a2 2 0 0 1 3 2l-1 4h5.5a2 2 0 0 1 2 2.4l-1.3 6A2 2 0 0 1 17.2 20H7"/></svg>
                  </button>
                </div>
              </div>
            </div>

            <!-- 追问轮次 -->
            <template v-for="(turn, index) in followUps" :key="index">
              <div class="turn user">
                <p class="bubble-user">{{ turn.question }}</p>
              </div>
              <div class="turn agent">
                <BrandMark
                  :size="22"
                  :spinning="s.followUpStreaming && index === followUps.length - 1"
                  class="turn-mark"
                />
                <div class="agent-body">
                  <div
                    class="md"
                    :class="{ streaming: s.followUpStreaming && index === followUps.length - 1 }"
                    :aria-busy="s.followUpStreaming && index === followUps.length - 1"
                    v-html="turn.html"
                  ></div>
                  <p v-if="s.followUpMeta[index]" class="cite-meta num">
                    <template v-if="s.followUpMeta[index].citations">
                      引用 {{ s.followUpMeta[index].citations }} 处原视频片段 · 检索证据支持率 {{ formatRate(s.followUpMeta[index].supportRate) }}
                    </template>
                    <template v-else>这条回答没有引用原视频时间戳，请结合原片参考</template>
                  </p>
                </div>
              </div>
            </template>

            <div v-if="s.followUpLoading && !s.followUpStreaming" class="turn agent">
              <BrandMark :size="22" spinning class="turn-mark" />
              <div class="running" role="status">
                <strong>正在检索相关的视频片段…</strong>
              </div>
            </div>
          </template>
        </template>
      </div>
    </div>

    <!-- Claude 风格双层底部 Composer -->
    <footer v-if="isAi" class="composer-shell">
      <div class="composer-col">
        <div v-if="composing" class="composer-box">
          <label for="agent-goal" class="sr-only">分析目标</label>
          <textarea
            id="agent-goal"
            v-model="s.goal"
            rows="2"
            maxlength="500"
            placeholder="例如：梳理核心观点，给出带时间戳的证据和可执行建议…"
            @keydown.ctrl.enter.prevent="ws.submitAgent()"
            @keydown.meta.enter.prevent="ws.submitAgent()"
          ></textarea>
          <div class="box-bar">
            <div class="modes" role="radiogroup" aria-label="分析模式">
              <button
                v-for="mode in ws.analysisModes"
                :key="mode.value"
                type="button"
                role="radio"
                class="mode"
                :class="{ on: s.analysisMode === mode.value }"
                :aria-checked="s.analysisMode === mode.value"
                :title="mode.description"
                @click="s.analysisMode = mode.value"
              >{{ mode.title }}</button>
            </div>
            <div class="box-right">
              <span v-if="s.goal.length > 400" class="char-count num">{{ s.goal.length }} / 500</span>
              <button class="btn btn-primary submit-btn" type="button" :disabled="!s.goal.trim()" @click="ws.submitAgent()">
                {{ s.error ? '重新分析' : '开始分析' }}
              </button>
            </div>
          </div>
        </div>

        <div v-else class="composer-box">
          <label for="agent-follow-up" class="sr-only">基于视频继续追问</label>
          <textarea
            id="agent-follow-up"
            v-model="s.followUp"
            rows="1"
            maxlength="500"
            :disabled="s.loading"
            :placeholder="s.loading ? '分析完成后可以继续追问…' : '继续追问，例如「这段结论有什么前提？」'"
            @keydown.ctrl.enter.prevent="ws.submitFollowUp()"
            @keydown.meta.enter.prevent="ws.submitFollowUp()"
          ></textarea>
          <div class="box-bar">
            <span class="bar-hint">基于当前视频证据回答 · ⌘ / Ctrl + Enter 发送</span>
            <button
              class="send-arrow"
              type="button"
              aria-label="发送追问"
              :disabled="s.loading || s.followUpLoading || !s.followUp.trim()"
              @click="ws.submitFollowUp()"
            >
              <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round"><path d="M12 19V5M6 11l6-6 6 6"/></svg>
            </button>
          </div>
        </div>

        <p v-if="composing" class="composer-foot">
          <span>{{ currentMode?.description }}</span>
          <span class="num">Ctrl / ⌘ + Enter 提交</span>
        </p>
      </div>
    </footer>
  </section>
</template>

<script setup>
import { computed, nextTick, onUnmounted, ref, watch } from 'vue'
import { renderMarkdown } from '../markdown.js'
import BrandMark from './BrandMark.vue'

const props = defineProps({
  ws: { type: Object, required: true },
  item: { type: Object, default: null },
  railCollapsed: { type: Boolean, default: false },
  panelOpen: { type: Boolean, default: true }
})
const emit = defineEmits(['expand-rail', 'toggle-panel', 'transcribe', 'download-audio', 'copy', 'export', 'back', 'seek'])

const FOLLOW_UP_MARKER = '\n\n## 追问\n'

const threadEl = ref(null)
const elapsedSeconds = ref(0)
let elapsedTimer = null

const s = computed(() => props.ws.sidebar)
const isAi = computed(() => s.value.type === 'ai')
const composing = computed(() => s.value.mode === 'compose' && !s.value.loading)
const hasResult = computed(() => isAi.value && !s.value.loading && Boolean(s.value.content))
const ready = computed(() => !props.item || props.item.status === 'COMPLETED')
const filename = computed(() => props.item?.filename || s.value.title.replace(/^[^·]*·\s*/, '') || '视频')
const currentMode = computed(() => props.ws.analysisModes.find(mode => mode.value === s.value.analysisMode))
const modeLabel = computed(() => `${currentMode.value?.title || '通用'}模式`)

const parts = computed(() => (s.value.content || '').split(FOLLOW_UP_MARKER))
const mainHtml = computed(() => renderMarkdown(parts.value[0]))
const followUps = computed(() => parts.value.slice(1).map(part => {
  const split = part.indexOf('\n\n')
  const question = split < 0 ? part : part.slice(0, split)
  const answer = split < 0 ? '' : part.slice(split + 2)
  return { question: question.trim(), html: renderMarkdown(answer) }
}))

const elapsedLabel = computed(() => {
  const total = elapsedSeconds.value
  if (total < 1) return ''
  return `${String(Math.floor(total / 60)).padStart(2, '0')}:${String(total % 60).padStart(2, '0')}`
})
const loadingHeadline = computed(() => {
  const fallback = isAi.value ? 'FOliO 正在解析视频证据' : '正在识别视频语音'
  const headline = s.value.statusMessage || fallback
  return elapsedLabel.value ? `${headline} · 已等待 ${elapsedLabel.value}` : headline
})

watch(() => s.value.loading, loading => {
  clearInterval(elapsedTimer)
  elapsedTimer = null
  elapsedSeconds.value = 0
  if (!loading) return
  const startedAt = Date.now()
  elapsedTimer = setInterval(() => {
    elapsedSeconds.value = Math.floor((Date.now() - startedAt) / 1000)
  }, 1000)
}, { immediate: true })

onUnmounted(() => clearInterval(elapsedTimer))

const formatRate = value => `${Math.round((Number(value) || 0) * 100)}%`

const handleThreadClick = event => {
  const link = event.target.closest('a[href^="#video-t="]')
  if (!link) return
  event.preventDefault()
  emit('seek', Number(link.getAttribute('href').split('=')[1]))
}

const scrollToLatest = async () => {
  await nextTick()
  const messages = threadEl.value?.querySelectorAll('.turn.user')
  messages?.[messages.length - 1]?.scrollIntoView({ behavior: 'smooth', block: 'start' })
}

defineExpose({ scrollToLatest })
</script>

<style scoped>
/* 无外盒框，直接流淌在羊皮纸主画布上 */
.thread-wrap {
  position: relative;
  min-height: 100dvh;
  display: flex;
  flex-direction: column;
}

.thread-head {
  position: sticky;
  top: 0;
  z-index: 4;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  min-height: 54px;
  padding: 8px 18px;
  background: rgb(245 244 237 / 88%);
  border-bottom: 1px solid var(--line);
  backdrop-filter: blur(12px);
}
.head-left {
  flex: 1;
  min-width: 0;
  display: flex;
  align-items: center;
  gap: 10px;
}
.head-left h1 {
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 14.5px;
  font-weight: 500;
  color: var(--ink);
}
.mode-chip {
  flex: none;
  padding: 2px 9px;
  border-radius: 999px;
  background: var(--brand-soft);
  color: var(--brand-ink);
  font-size: 12px;
  font-weight: 500;
}
.mode-chip.neutral {
  background: var(--sand);
  color: var(--ink-2);
}

.head-actions {
  display: flex;
  align-items: center;
  gap: 4px;
}
.head-actions .btn {
  min-height: 32px;
  padding: 0 11px;
  font-size: 12.5px;
}
.head-icon {
  width: 32px;
  padding: 0 !important;
  border-radius: 8px;
}
.panel-toggle.is-on {
  background: var(--sand);
  color: var(--ink);
}

.thread {
  flex: 1;
  padding: 28px clamp(18px, 4.5vw, 48px) 32px;
}
.thread-col {
  width: min(720px, 100%);
  margin: 0 auto;
  display: flex;
  flex-direction: column;
  gap: 24px;
}

/* 设定目标欢迎态 */
.compose-intro {
  display: grid;
  gap: 16px;
  padding-top: 12px;
}
.compose-copy { display: grid; gap: 6px; }
.serif-lead {
  font-family: var(--font-serif);
  font-size: clamp(22px, 2.5vw, 28px);
  font-weight: 500;
  line-height: 1.3;
  color: var(--ink);
}

.presets {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(190px, 1fr));
  gap: 10px;
}
.preset {
  display: grid;
  gap: 4px;
  padding: 14px 16px;
  border: 0;
  border-radius: var(--radius-m);
  background: var(--surface);
  box-shadow: var(--ring-strong);
  text-align: left;
  transition: background-color 140ms var(--ease-out), box-shadow 140ms var(--ease-out), transform 140ms var(--ease-out);
}
.preset:active { transform: scale(0.985); }
.preset strong { font-size: 14px; font-weight: 500; color: var(--ink); }
.preset span { color: var(--ink-3); font-size: 12.5px; line-height: 1.55; }
.preset.active {
  background: var(--brand-soft);
  box-shadow: 0 0 0 1px var(--brand);
}
@media (hover: hover) and (pointer: fine) {
  .preset:not(.active):hover {
    background: var(--surface-elevated);
    box-shadow: 0 0 0 1px var(--ring-warm);
  }
}

/* 对话轮次（Claude 风格：用户暖沙气泡 + Agent 陶土星芒无框书卷阅读） */
.turn {
  display: flex;
  align-items: flex-start;
  gap: 14px;
  scroll-margin-top: 72px;
}
.turn.user { justify-content: flex-end; }
.bubble-user {
  max-width: min(82%, 560px);
  padding: 11px 16px;
  border-radius: 18px;
  background: var(--sand);
  box-shadow: 0 0 0 1px rgb(20 20 19 / 5%);
  color: var(--ink);
  font-size: 14.5px;
  line-height: 1.65;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}

.turn-mark { margin-top: 6px; }
.agent-body {
  flex: 1;
  min-width: 0;
  display: grid;
  gap: 12px;
}
.muted { color: var(--ink-3); font-size: 13.5px; line-height: 1.65; }
.warn { color: var(--warn); font-size: 13px; }

.running {
  display: grid;
  gap: 4px;
  padding: 14px 16px;
  border-radius: var(--radius-m);
  background: var(--surface);
  box-shadow: var(--ring-strong);
}
.running strong { font-size: 14px; font-weight: 500; color: var(--ink); }

.inline-error {
  padding: 12px 15px;
  border-radius: var(--radius-m);
  background: var(--danger-soft);
  box-shadow: 0 0 0 1px rgb(181 51 51 / 16%);
  color: var(--danger);
  font-size: 13.5px;
  line-height: 1.6;
}

.answer-tools {
  display: flex;
  align-items: center;
  gap: 4px;
  padding-top: 10px;
  border-top: 1px solid var(--line);
}
.tool-btn { min-height: 30px; padding: 0 10px; font-size: 12.5px; }
.tools-gap { flex: 1; }
.tools-label { margin-right: 4px; color: var(--ink-4); font-size: 12px; }
.vote { width: 30px; min-height: 30px; padding: 0 !important; border-radius: 8px; }
.vote.on { background: var(--brand-soft); color: var(--brand-ink); }

.transcript-meta { color: var(--ink-3); font-size: 12.5px; }
.transcript {
  margin: 0;
  padding: 20px 22px;
  border-radius: var(--radius-l);
  background: var(--surface);
  box-shadow: var(--ring-strong);
  white-space: pre-wrap;
  overflow-wrap: anywhere;
  font: 400 14.5px/1.85 var(--font-sans);
  color: var(--ink-2);
}

/* 底部双层悬浮 Composer（Claude.ai 灵魂组件） */
.composer-shell {
  position: sticky;
  bottom: 0;
  z-index: 3;
  padding: 16px clamp(18px, 4.5vw, 48px) 18px;
  background: linear-gradient(rgb(245 244 237 / 0%), var(--bg) 28%);
}
.composer-col {
  width: min(720px, 100%);
  margin: 0 auto;
  display: grid;
  gap: 8px;
}
.composer-box {
  display: grid;
  gap: 8px;
  padding: 12px 12px 10px 16px;
  border-radius: var(--radius-xl);
  background: var(--surface-elevated);
  box-shadow: var(--shadow-composer);
  transition: box-shadow 150ms var(--ease-out);
}
.composer-box:focus-within {
  box-shadow: 0 0 0 1px var(--brand), 0 0 0 4px rgb(201 100 66 / 11%), 0 10px 28px rgb(20 20 19 / 5%);
}
.composer-box textarea {
  width: 100%;
  min-width: 0;
  min-height: 36px;
  max-height: 180px;
  padding: 4px 4px 2px 0;
  border: 0;
  outline: 0;
  resize: none;
  overflow-y: auto;
  background: transparent;
  font-size: 14.5px;
  line-height: 1.6;
  color: var(--ink);
}
.composer-box textarea::placeholder { color: var(--ink-4); }

.box-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
}
.box-right { display: flex; align-items: center; gap: 10px; margin-left: auto; }
.bar-hint { color: var(--ink-4); font-size: 12px; }
.char-count { color: var(--ink-4); font-size: 12px; }

.modes { display: flex; flex-wrap: wrap; gap: 5px; }
.mode {
  min-height: 28px;
  padding: 0 11px;
  border: 0;
  border-radius: 999px;
  background: var(--surface);
  box-shadow: var(--ring-strong);
  color: var(--ink-3);
  font-size: 12.5px;
  font-weight: 500;
  transition: background-color 140ms var(--ease-out), color 140ms var(--ease-out), box-shadow 140ms var(--ease-out);
}
.mode.on {
  background: var(--brand-soft);
  box-shadow: 0 0 0 1px rgb(201 100 66 / 45%);
  color: var(--brand-ink);
}
@media (hover: hover) and (pointer: fine) {
  .mode:not(.on):hover { background: var(--sand); color: var(--ink); }
}

.submit-btn { min-height: 34px; padding: 0 16px; border-radius: 10px; font-size: 13px; }
.send-arrow {
  width: 34px;
  height: 34px;
  margin-left: auto;
  flex: none;
  display: grid;
  place-items: center;
  border: 0;
  border-radius: 10px;
  background: var(--brand);
  color: var(--surface);
  transition: background-color 140ms var(--ease-out), transform 140ms var(--ease-out);
}
.send-arrow:active:not(:disabled) { transform: scale(0.95); }
.send-arrow:disabled { background: var(--sand); color: var(--ink-4); }
@media (hover: hover) and (pointer: fine) {
  .send-arrow:hover:not(:disabled) { background: var(--brand-hover); }
}

.composer-foot {
  display: flex;
  justify-content: space-between;
  gap: 12px;
  padding: 0 6px;
  color: var(--ink-4);
  font-size: 12px;
}

/* Claude 书卷式 Markdown 正文排版（衬线标题 500 字重 + 宽裕行高 + 陶土时间戳胶囊） */
.md {
  max-width: 68ch;
  font-size: 15.5px;
  line-height: 1.78;
  color: var(--ink-2);
  overflow-wrap: anywhere;
}
.md :deep(h1),
.md :deep(h2),
.md :deep(h3) {
  margin: 24px 0 8px;
  color: var(--ink);
  font-weight: 600;
  line-height: 1.38;
}
.md :deep(h1) { font-family: var(--font-serif); font-size: 24px; font-weight: 500; }
.md :deep(h2) { font-family: var(--font-sans); font-size: 16.5px; font-weight: 600; }
.md :deep(h3) { font-family: var(--font-sans); font-size: 15px; font-weight: 600; }
.md > :deep(:first-child) { margin-top: 0; }
.md > :deep(h1:first-child),
.md > :deep(h2:first-child) {
  margin-bottom: 12px;
  font-family: var(--font-serif);
  font-size: 25px;
  font-weight: 500;
  line-height: 1.3;
}
.md :deep(p) { margin: 0 0 12px; }
.md :deep(ul),
.md :deep(ol) { margin: 0 0 12px; padding-left: 20px; }
.md :deep(li) { margin: 5px 0; }
.md :deep(li::marker) { color: var(--ink-4); }
.md :deep(strong) { color: var(--ink); font-weight: 600; }
.md :deep(em) { font-style: normal; color: var(--ink); font-weight: 500; }
.md :deep(code) {
  padding: 1.5px 6px;
  border-radius: 6px;
  background: var(--sand);
  color: var(--ink);
  font: 13px/1.5 var(--font-mono);
}
.md :deep(pre) {
  padding: 14px 16px;
  border-radius: var(--radius-m);
  background: var(--surface);
  box-shadow: var(--ring-strong);
  overflow-x: auto;
}
.md :deep(pre code) { padding: 0; background: none; }
/* 引用块：暖象牙底 + 轻描边，严禁左侧竖线（P-38） */
.md :deep(blockquote) {
  margin: 0 0 14px;
  padding: 10px 14px;
  border-radius: var(--radius-m);
  background: var(--surface);
  box-shadow: var(--ring-strong);
  color: var(--ink-3);
  font-size: 13.5px;
}
.md :deep(blockquote p:last-child) { margin-bottom: 0; }
.md :deep(table) { width: 100%; margin: 0 0 14px; border-collapse: collapse; font-size: 13.5px; }
.md :deep(th),
.md :deep(td) { padding: 8px 10px; border-bottom: 1px solid var(--line); text-align: left; vertical-align: top; }
.md :deep(th) { color: var(--ink); font-weight: 500; }
.md :deep(a) { color: var(--brand); text-underline-offset: 3px; }

/* 标志性记忆点：陶土暖橙时间戳胶囊 */
.md :deep(a[href^="#video-t="]) {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  margin: 0 3px;
  padding: 1px 8px 1px 7px;
  border-radius: 999px;
  background: var(--brand-soft);
  box-shadow: 0 0 0 1px rgb(201 100 66 / 22%);
  color: var(--brand-ink);
  font-family: var(--font-mono);
  font-size: 12px;
  font-weight: 500;
  font-variant-numeric: tabular-nums;
  text-decoration: none;
  vertical-align: 1px;
  transition: background-color 140ms var(--ease-out), color 140ms var(--ease-out), box-shadow 140ms var(--ease-out);
}
.md :deep(a[href^="#video-t="])::before {
  content: "";
  border-left: 5.5px solid currentColor;
  border-top: 3.5px solid transparent;
  border-bottom: 3.5px solid transparent;
}
@media (hover: hover) and (pointer: fine) {
  .md :deep(a[href^="#video-t="]:hover) {
    background: var(--brand);
    box-shadow: 0 0 0 1px var(--brand);
    color: var(--surface);
  }
}

.md.streaming > :deep(:last-child)::after {
  content: "";
  display: inline-block;
  width: 7px;
  height: 1.05em;
  margin-left: 3px;
  border-radius: 2px;
  background: var(--brand);
  vertical-align: -2px;
  animation: caret 1s steps(2, start) infinite;
}
.cite-meta {
  color: var(--ink-3);
  font-size: 12.5px;
}

@keyframes caret { to { visibility: hidden; } }

@media (max-width: 1279px) {
  .thread-wrap { min-height: calc(100dvh - 54px); }
  .thread-head { top: 54px; }
  .panel-toggle { display: none; }
}
@media (max-width: 860px) {
  .thread-wrap { min-height: auto; }
  .thread-head { flex-wrap: wrap; padding: 10px 14px; }
  .head-actions { width: 100%; overflow-x: auto; }
  .turn { gap: 10px; }
  .bubble-user { max-width: 90%; }
  .bar-hint { display: none; }
  .composer-foot span:first-child { display: none; }
}
</style>
