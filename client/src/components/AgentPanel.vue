<template>
  <div class="artifact">
    <header class="artifact-head">
      <div class="artifact-title">
        <span>原片与溯源</span>
        <span v-if="isAi && hasEvaluation" class="support-pill num">支持率 {{ supportPercent }}</span>
      </div>
      <button
        class="btn btn-quiet close-btn"
        type="button"
        aria-label="收起原片与证据面板"
        title="收起面板"
        @click="emit('close')"
      >
        <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round"><path d="M6 6l12 12M18 6L6 18"/></svg>
      </button>
    </header>

    <!-- 视频播放器：Artifact 顶部主舞台 -->
    <div class="player-section">
      <div ref="playerBox" class="player" :class="{ flash }">
        <video
          v-if="s.playbackUrl"
          ref="videoEl"
          :src="s.playbackUrl"
          controls
          playsinline
          preload="metadata"
          @error="ws.handlePlaybackError()"
        ></video>
        <div v-else-if="s.playbackLoading" class="player-state">正在载入原视频…</div>
        <div v-else-if="s.playbackError" class="player-state error" role="alert">
          <span>{{ s.playbackError }}</span>
          <button class="btn btn-ghost small" type="button" @click="ws.retryPlayback()">重新加载</button>
        </div>
        <div v-else-if="demoMode" class="demo-frame" aria-label="演示视频画面">
          <div class="demo-slide">
            <div class="demo-slide-copy">
              <strong>前序遍历</strong>
              <span>根节点 → 左子树 → 右子树</span>
            </div>
            <svg viewBox="0 0 120 80" aria-hidden="true">
              <g stroke="#B9B4A6" stroke-width="2">
                <line x1="60" y1="16" x2="32" y2="42"/>
                <line x1="60" y1="16" x2="88" y2="42"/>
                <line x1="32" y1="42" x2="18" y2="66"/>
                <line x1="32" y1="42" x2="46" y2="66"/>
              </g>
              <g stroke="#30302E" stroke-width="2" fill="#FAF9F5">
                <circle cx="60" cy="16" r="9" fill="#F7EAE3" stroke="#C96442"/>
                <circle cx="32" cy="42" r="9"/>
                <circle cx="88" cy="42" r="9"/>
                <circle cx="18" cy="66" r="8"/>
                <circle cx="46" cy="66" r="8"/>
              </g>
            </svg>
          </div>
          <div class="demo-bar num">
            <span>{{ formatClock(demoTime) }}</span>
            <i><b :style="{ transform: `scaleX(${demoTime / DEMO_DURATION})` }"></b></i>
            <span>{{ formatClock(DEMO_DURATION) }}</span>
          </div>
        </div>
        <div v-else class="player-state">暂时没有可播放的原视频</div>
      </div>
      <p class="player-hint">点击结论里的时间戳，原视频会直接跳到对应画面。</p>
    </div>

    <!-- Artifact 编辑式分段 Tab：避免堆叠多张破碎白卡 -->
    <template v-if="isAi">
      <div class="tab-bar" role="tablist" aria-label="溯源面板视图">
        <button
          id="tab-trace"
          type="button"
          role="tab"
          class="tab-btn"
          :class="{ active: activeTab === 'trace' }"
          :aria-selected="activeTab === 'trace'"
          aria-controls="panel-trace"
          @click="activeTab = 'trace'"
        >
          执行与核验
        </button>
        <button
          id="tab-locate"
          type="button"
          role="tab"
          class="tab-btn"
          :class="{ active: activeTab === 'locate' }"
          :aria-selected="activeTab === 'locate'"
          aria-controls="panel-locate"
          @click="activeTab = 'locate'"
        >
          定位与计划
          <span v-if="s.evidenceResults.length" class="tab-count num">{{ s.evidenceResults.length }}</span>
        </button>
      </div>

      <!-- Tab 1：执行过程 + 证据支持率 -->
      <div v-show="activeTab === 'trace'" id="panel-trace" class="artifact-body" role="tabpanel" aria-labelledby="tab-trace">
        <section class="section" aria-labelledby="steps-title">
          <h2 id="steps-title">执行过程</h2>
          <ol class="steps">
            <li v-for="step in steps" :key="step.key" :class="`is-${step.state}`">
              <span class="dot" aria-hidden="true"></span>
              <span class="step-name">
                {{ step.label }}
                <small v-if="step.role">{{ step.role }}</small>
              </span>
              <span class="step-time num">{{ step.time }}</span>
            </li>
          </ol>
          <p v-if="!hasTrace && !s.loading" class="section-note">开始分析后，这里会实时记录每一步的进度与耗时。</p>
        </section>

        <section v-if="hasEvaluation" class="section" aria-labelledby="quality-title">
          <h2 id="quality-title">证据支持率</h2>
          <p class="metric-row">
            <span class="metric-big num">{{ supportPercent }}</span>
            <span class="metric-desc">结论可在语音或画面文字中回溯</span>
          </p>
          <div class="meter" role="img" :aria-label="`证据支持率 ${supportPercent}`">
            <i :style="{ transform: `scaleX(${supportRatio})` }"></i>
          </div>
          <ul class="checks">
            <li :class="{ ok: s.evaluation.structuredValid }">
              <span class="check-dot" aria-hidden="true"></span>
              <span>结构完整 · {{ s.evaluation.structuredValid ? '通过' : '待完善' }}</span>
            </li>
            <li :class="{ ok: s.evaluation.criticPassed }">
              <span class="check-dot" aria-hidden="true"></span>
              <span>Critic 校验 · {{ s.evaluation.criticPassed ? '通过' : '达到轮次上限' }}</span>
            </li>
          </ul>
        </section>
      </div>

      <!-- Tab 2：视频语义定位 + Planner 任务编辑 -->
      <div v-show="activeTab === 'locate'" id="panel-locate" class="artifact-body" role="tabpanel" aria-labelledby="tab-locate">
        <section v-if="hasResult" class="section" aria-labelledby="locate-title">
          <h2 id="locate-title">在视频里定位</h2>
          <form class="locate" @submit.prevent="ws.searchEvidence()">
            <label for="evidence-query" class="sr-only">视频证据检索</label>
            <input
              id="evidence-query"
              v-model="s.evidenceQuery"
              class="field"
              maxlength="500"
              placeholder="找 PPT、字幕、代码或某段讲解…"
            />
            <button class="btn btn-sand small" type="submit" :disabled="s.evidenceLoading || !s.evidenceQuery.trim()">
              {{ s.evidenceLoading ? '检索中…' : '定位' }}
            </button>
          </form>
          <p v-if="s.evidenceError" class="section-note error" aria-live="polite">{{ s.evidenceError }}</p>
          <ul v-if="s.evidenceResults.length" class="hits" aria-live="polite">
            <li v-for="hit in s.evidenceResults" :key="`${hit.startMs}-${hit.endMs}`">
              <button type="button" class="hit" @click="seek(Number(hit.startMs) / 1000)">
                <span class="hit-time num">{{ formatEvidenceTime(hit.startMs) }}</span>
                <span class="hit-source">{{ sourceLabel(hit.source) }}</span>
                <span class="hit-text">{{ hit.snippet || '该时间段暂无可展示文本' }}</span>
              </button>
            </li>
          </ul>
          <p v-else-if="!s.evidenceError" class="section-note">输入关键词，检索原视频语音和画面中的相关片段。</p>
        </section>

        <section v-if="s.plan?.tasks?.length" class="section" aria-labelledby="plan-title">
          <div class="section-head">
            <h2 id="plan-title">分析计划</h2>
            <button v-if="!s.editingPlan && !s.loading" class="btn btn-quiet small" type="button" @click="ws.startPlanEdit()">调整计划</button>
          </div>
          <div v-if="s.editingPlan" class="plan-editor">
            <div v-for="(_, index) in s.planDraft" :key="index" class="plan-row">
              <input v-model="s.planDraft[index]" class="field" maxlength="500" :aria-label="`任务 ${index + 1}`" />
              <button
                class="btn btn-quiet small icon"
                type="button"
                :aria-label="`删除任务 ${index + 1}`"
                :disabled="s.planDraft.length <= 1"
                @click="ws.removePlanTask(index)"
              >
                <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round"><path d="M6 6l12 12M18 6L6 18"/></svg>
              </button>
            </div>
            <button v-if="s.planDraft.length < 5" class="btn btn-quiet small add" type="button" @click="ws.addPlanTask()">+ 添加任务</button>
            <div class="plan-actions">
              <button class="btn btn-quiet small" type="button" @click="ws.cancelPlanEdit()">取消</button>
              <button class="btn btn-primary small" type="button" :disabled="s.rerunLoading" @click="ws.rerunWithPlan()">
                {{ s.rerunLoading ? '提交中…' : '按新计划重跑' }}
              </button>
            </div>
          </div>
          <ol v-else class="plan-list">
            <li v-for="task in s.plan.tasks" :key="task">{{ task }}</li>
          </ol>
        </section>

        <p v-if="!hasResult && !s.plan?.tasks?.length" class="section-note empty-tab">
          分析完成后，可在这里按关键词定位视频片段或微调任务计划。
        </p>
      </div>
    </template>
  </div>
</template>

<script setup>
import { computed, onUnmounted, ref, watch } from 'vue'

const props = defineProps({
  ws: { type: Object, required: true },
  demoMode: { type: Boolean, default: false },
  notify: { type: Function, required: true }
})
const emit = defineEmits(['close'])

const STAGES = [
  { key: 'VIDEO_CONTEXT', label: '解析语音与画面', role: '' },
  { key: 'RETRIEVAL', label: '检索相关片段', role: '' },
  { key: 'PLANNER', label: '拆解分析任务', role: 'Planner' },
  { key: 'EXECUTOR', label: '生成结构化结论', role: 'Executor' },
  { key: 'CRITIC', label: '核验结论与证据', role: 'Critic' }
]

const DEMO_DURATION = 1104

const videoEl = ref(null)
const playerBox = ref(null)
const flash = ref(false)
const demoTime = ref(125)
const activeTab = ref('trace')
let flashTimer = null

const s = computed(() => props.ws.sidebar)
const isAi = computed(() => s.value.type === 'ai')
const hasResult = computed(() => s.value.mode === 'result' && !s.value.loading && Boolean(s.value.content))
const durations = computed(() => s.value.trace?.stageDurationMs || {})
const hasTrace = computed(() => Object.keys(durations.value).length > 0)
const hasEvaluation = computed(() => Boolean(s.value.evaluation && Object.keys(s.value.evaluation).length))
const supportRatio = computed(() => Math.min(1, Math.max(0, Number(s.value.evaluation?.evidenceSupportRate) || 0)))
const supportPercent = computed(() => `${Math.round(supportRatio.value * 100)}%`)

watch(() => s.value.loading, loading => {
  if (loading) activeTab.value = 'trace'
})

const steps = computed(() => {
  let activeAssigned = false
  return STAGES.map(stage => {
    const duration = durations.value[stage.key]
    if (duration !== undefined) return { ...stage, state: 'done', time: formatDuration(duration) }
    if (s.value.loading && !activeAssigned) {
      activeAssigned = true
      return { ...stage, state: 'active', time: '进行中' }
    }
    if (!s.value.loading && hasTrace.value) return { ...stage, state: 'untimed', time: '未单独计时' }
    return { ...stage, state: 'pending', time: '' }
  })
})

const seek = seconds => {
  if (!Number.isFinite(seconds)) return
  playerBox.value?.scrollIntoView({ behavior: 'smooth', block: 'nearest' })
  clearTimeout(flashTimer)
  flash.value = true
  flashTimer = setTimeout(() => { flash.value = false }, 700)

  const player = videoEl.value
  if (!player) {
    if (props.demoMode) {
      demoTime.value = Math.min(Math.max(0, seconds), DEMO_DURATION)
      return
    }
    if (s.value.playbackError) props.notify('原视频加载失败，无法跳转，可以先点「重新加载」', true)
    else if (s.value.playbackLoading) props.notify('原视频还在载入，稍等一下再点这个时间戳')
    else props.notify('这个视频暂时没有可播放的原片，无法跳转', true)
    return
  }
  if (player.readyState === 0) {
    player.addEventListener('loadedmetadata', () => seek(seconds), { once: true })
    return
  }
  const duration = player.duration
  const maxTime = Number.isFinite(duration) ? Math.max(0, duration - 0.1) : Number.MAX_SAFE_INTEGER
  player.currentTime = Math.min(Math.max(0, seconds), maxTime)
  player.play().catch(() => {})
}

onUnmounted(() => clearTimeout(flashTimer))

defineExpose({ seek })

function formatDuration(value) {
  const ms = Number(value) || 0
  return `${(ms / 1000).toFixed(ms < 10_000 ? 1 : 0)} s`
}

function formatClock(totalSeconds) {
  const seconds = Math.max(0, Math.floor(totalSeconds))
  return `${String(Math.floor(seconds / 60)).padStart(2, '0')}:${String(seconds % 60).padStart(2, '0')}`
}

function formatEvidenceTime(timestampMs) {
  const seconds = Math.max(0, Math.floor(Number(timestampMs) / 1000))
  const hours = Math.floor(seconds / 3600)
  const minutes = Math.floor((seconds % 3600) / 60)
  const time = `${String(minutes).padStart(2, '0')}:${String(seconds % 60).padStart(2, '0')}`
  return hours ? `${String(hours).padStart(2, '0')}:${time}` : time
}

function sourceLabel(source) {
  const value = String(source || '').toUpperCase()
  if (value.includes('ASR') && value.includes('OCR')) return '语音 + 画面'
  if (value.includes('OCR')) return '画面文字'
  if (value.includes('ASR')) return '语音'
  return '视频证据'
}
</script>

<style scoped>
.artifact {
  display: flex;
  flex-direction: column;
  min-height: 100%;
}

.artifact-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  min-height: 54px;
  padding: 8px 14px 8px 18px;
  border-bottom: 1px solid var(--line);
}
.artifact-title {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 13.5px;
  font-weight: 500;
  color: var(--ink);
}
.support-pill {
  padding: 2px 8px;
  border-radius: 999px;
  background: var(--brand-soft);
  color: var(--brand-ink);
  font-family: var(--font-mono);
  font-size: 11.5px;
  font-weight: 500;
}
.close-btn {
  width: 30px;
  min-height: 30px;
  padding: 0;
  border-radius: 8px;
}

.player-section {
  padding: 16px 18px 14px;
}
.player {
  position: relative;
  overflow: hidden;
  border-radius: 14px;
  background: #1C1B19;
  aspect-ratio: 16 / 9;
  box-shadow: 0 0 0 1px rgb(20 20 19 / 10%);
}
/* 唯一签名交互：点击时间戳时原视频亮起陶土橙描边脉冲 */
.player::after {
  content: "";
  position: absolute;
  inset: 0;
  border-radius: inherit;
  box-shadow: inset 0 0 0 3px var(--brand-coral);
  opacity: 0;
  pointer-events: none;
  transition: opacity 260ms var(--ease-out);
}
.player.flash::after {
  opacity: 1;
  transition-duration: 60ms;
}
.player video {
  display: block;
  width: 100%;
  height: 100%;
  object-fit: contain;
  background: #141413;
}
.player-state {
  position: absolute;
  inset: 0;
  display: grid;
  place-content: center;
  gap: 10px;
  padding: 16px;
  color: #C7C5BC;
  font-size: 13px;
  text-align: center;
  line-height: 1.6;
}
.player-state.error { color: #F0C4BE; }
.player-hint {
  margin-top: 8px;
  color: var(--ink-3);
  font-size: 12px;
  line-height: 1.5;
}

/* 演示模式视频帧：改用暖羊皮纸与陶土橙高亮 */
.demo-frame {
  position: absolute;
  inset: 0;
  display: grid;
  grid-template-rows: 1fr auto;
  gap: 8px;
  padding: 12px 12px 10px;
}
.demo-slide {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 40%;
  align-items: center;
  gap: 8px;
  padding: 14px 16px;
  border-radius: 9px;
  background: var(--surface);
}
.demo-slide-copy { display: grid; gap: 4px; }
.demo-slide strong {
  font-family: var(--font-serif);
  font-size: 17px;
  font-weight: 500;
  color: var(--ink);
}
.demo-slide span { color: var(--ink-3); font-size: 12px; }
.demo-bar {
  display: flex;
  align-items: center;
  gap: 10px;
  color: #C7C5BC;
  font-family: var(--font-mono);
  font-size: 11px;
}
.demo-bar i { flex: 1; height: 3px; border-radius: 3px; background: #3D3C38; overflow: hidden; }
.demo-bar b {
  display: block;
  height: 100%;
  background: var(--brand-coral);
  transform-origin: left;
  transition: transform 240ms var(--ease-out);
}

/* 简洁分段标签 */
.tab-bar {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 4px;
  margin: 0 18px;
  padding: 3px;
  border-radius: 10px;
  background: var(--bg);
  box-shadow: inset 0 0 0 1px var(--line);
}
.tab-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  min-height: 32px;
  padding: 0 10px;
  border: 0;
  border-radius: 8px;
  background: transparent;
  color: var(--ink-3);
  font-size: 12.5px;
  font-weight: 500;
  transition: background-color 140ms var(--ease-out), color 140ms var(--ease-out), box-shadow 140ms var(--ease-out);
}
.tab-btn.active {
  background: var(--surface-elevated);
  color: var(--ink);
  box-shadow: 0 1px 2px rgb(20 20 19 / 6%), 0 0 0 1px rgb(20 20 19 / 6%);
}
.tab-count {
  padding: 0 6px;
  border-radius: 999px;
  background: var(--brand-soft);
  color: var(--brand-ink);
  font-size: 11px;
}

.artifact-body {
  padding: 6px 18px 24px;
  display: grid;
  gap: 4px;
}

/* 用 hairline 分隔区替代堆砌白卡片 */
.section {
  padding: 16px 0;
  border-bottom: 1px solid var(--line);
}
.section:last-child { border-bottom: 0; }
.section h2 {
  margin-bottom: 10px;
  font-size: 12.5px;
  font-weight: 600;
  color: var(--ink-3);
  letter-spacing: 0.03em;
}
.section-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 8px;
}
.section-head h2 { margin: 0; }
.section-note {
  margin-top: 8px;
  color: var(--ink-3);
  font-size: 12.5px;
  line-height: 1.6;
}
.section-note.error { color: var(--danger); }
.empty-tab { padding: 14px 0; }

.btn.small { min-height: 30px; padding: 0 11px; font-size: 12.5px; }
.btn.icon { width: 30px; padding: 0; }

/* 执行步骤列表 */
.steps { list-style: none; margin: 0; padding: 0; display: grid; gap: 3px; }
.steps li {
  display: grid;
  grid-template-columns: 18px minmax(0, 1fr) auto;
  align-items: center;
  gap: 10px;
  padding: 5px 0;
  font-size: 13px;
  color: var(--ink-2);
}
.dot {
  position: relative;
  width: 18px;
  height: 18px;
  border-radius: 50%;
  background: var(--sand);
}
.is-done .dot { background: var(--ok-soft); }
.is-done .dot::after {
  content: "";
  position: absolute;
  left: 6px;
  top: 3.5px;
  width: 4px;
  height: 8px;
  border: solid var(--ok);
  border-width: 0 1.8px 1.8px 0;
  transform: rotate(45deg);
}
.is-active .dot { background: var(--brand-soft); }
.is-active .dot::after {
  content: "";
  position: absolute;
  inset: 5px;
  border-radius: 50%;
  background: var(--brand);
  animation: breathe 1.4s var(--ease-out) infinite;
}
.is-pending { color: var(--ink-4) !important; }
.is-untimed .dot { background: var(--sand); }
.is-untimed .dot::after {
  content: "";
  position: absolute;
  left: 5px;
  top: 8px;
  width: 8px;
  height: 2px;
  border-radius: 2px;
  background: var(--ink-4);
}
.step-name small { margin-left: 6px; color: var(--ink-4); font-size: 11.5px; }
.step-time { color: var(--ink-3); font-family: var(--font-mono); font-size: 11.5px; }
.is-active .step-time { color: var(--brand-ink); }

/* 证据支持率 */
.metric-row { display: flex; align-items: baseline; flex-wrap: wrap; gap: 4px 10px; }
.metric-big {
  font-family: var(--font-serif);
  font-size: 32px;
  font-weight: 500;
  line-height: 1.05;
  color: var(--ink);
}
.metric-desc { color: var(--ink-3); font-size: 12.5px; }
.meter {
  height: 6px;
  margin-top: 12px;
  border-radius: 999px;
  background: var(--sand);
  overflow: hidden;
}
.meter i {
  display: block;
  height: 100%;
  border-radius: 999px;
  background: var(--brand);
  transform-origin: left;
  transition: transform 280ms var(--ease-out);
}
.checks {
  list-style: none;
  margin: 12px 0 0;
  padding: 0;
  display: grid;
  gap: 5px;
  font-size: 12.5px;
  color: var(--warn);
}
.checks li { display: flex; align-items: center; gap: 7px; }
.check-dot { width: 6px; height: 6px; border-radius: 50%; background: currentColor; flex: none; }
.checks li.ok { color: var(--ink-3); }
.checks li.ok .check-dot { background: var(--ok); }

/* 视频定位 */
.locate { display: grid; grid-template-columns: minmax(0, 1fr) auto; gap: 8px; }
.locate .field { padding: 8px 11px; font-size: 13px; border-radius: 10px; }
.locate .btn { min-height: 36px; }
.hits { list-style: none; margin: 10px 0 0; padding: 0; display: grid; gap: 6px; }
.hit {
  width: 100%;
  display: grid;
  grid-template-columns: auto auto minmax(0, 1fr);
  align-items: center;
  gap: 8px;
  padding: 9px 10px;
  border: 0;
  border-radius: 10px;
  background: var(--bg);
  box-shadow: var(--ring);
  text-align: left;
  font-size: 12.5px;
  transition: background-color 140ms var(--ease-out), box-shadow 140ms var(--ease-out);
}
.hit-time { color: var(--brand-ink); font-family: var(--font-mono); font-weight: 500; }
.hit-source { color: var(--ink-4); font-size: 11.5px; }
.hit-text { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; color: var(--ink-2); }
@media (hover: hover) and (pointer: fine) {
  .hit:hover { background: var(--brand-soft); box-shadow: 0 0 0 1px rgb(201 100 66 / 30%); }
}

/* 计划列表与编辑 */
.plan-list {
  margin: 0;
  padding-left: 18px;
  display: grid;
  gap: 7px;
  font-size: 13px;
  line-height: 1.6;
  color: var(--ink-2);
}
.plan-list li::marker { color: var(--ink-4); font-variant-numeric: tabular-nums; }
.plan-editor { display: grid; gap: 7px; }
.plan-row { display: grid; grid-template-columns: minmax(0, 1fr) 30px; gap: 6px; align-items: center; }
.plan-row .field { padding: 7px 10px; font-size: 12.5px; border-radius: 9px; }
.add { justify-self: start; }
.plan-actions { display: flex; justify-content: flex-end; gap: 6px; margin-top: 4px; }

@keyframes breathe { 0%, 100% { opacity: 0.35; } 50% { opacity: 1; } }

@media (max-width: 1279px) {
  .close-btn { display: none; }
}
@media (max-width: 860px) {
  .artifact { display: contents; }
  .artifact-head { display: none; }
  .player-section { order: 1; padding: 12px 14px; background: var(--bg); }
  .tab-bar { order: 3; margin: 12px 14px 0; }
  .artifact-body { order: 4; padding: 6px 14px 28px; }
}
</style>
