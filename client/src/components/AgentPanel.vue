<template>
  <div v-if="view === 'search'" class="search-panel">
    <form class="locate" role="search" @submit.prevent="ws.searchEvidence()">
      <label for="evidence-query" class="sr-only">视频证据检索</label>
      <input
        id="evidence-query"
        ref="queryField"
        v-model="s.evidenceQuery"
        type="search"
        class="field"
        maxlength="500"
        placeholder="搜索讲解、字幕或画面文字"
      />
      <button class="btn btn-primary" type="submit" :disabled="s.evidenceLoading || !s.evidenceQuery.trim()">
        {{ s.evidenceLoading ? '检索中' : '搜索' }}
      </button>
    </form>
    <p v-if="s.evidenceError" class="error" role="alert">{{ s.evidenceError }}</p>
    <p v-else class="hint" role="status">
      <template v-if="s.evidenceLoading">正在检索原片…</template>
      <template v-else-if="s.evidenceResults.length">找到 {{ s.evidenceResults.length }} 个片段，点击回看原片。</template>
      <template v-else>输入关键词或问题，在语音和画面中查找相关片段。</template>
    </p>
    <ul v-if="s.evidenceResults.length" class="hits">
      <li v-for="(hit, index) in s.evidenceResults" :key="index">
        <button type="button" class="hit" @click="emit('seek', hit.startMs / 1000)">
          <span class="hit-time">{{ clock(hit.startMs / 1000) }}</span>
          <span class="hit-source">{{ sourceLabel(hit.source) }}</span>
          <span class="hit-text">{{ hit.snippet || '该时间段暂无可展示文本' }}</span>
        </button>
      </li>
    </ul>
  </div>

  <div v-else class="details">
    <section v-if="!s.loading && s.evaluation?.evidenceSupportRate != null" aria-labelledby="quality-title">
      <div class="section-head">
        <h3 id="quality-title">证据支持率</h3>
        <strong class="metric">{{ ws.formatPercent(s.evaluation.evidenceSupportRate) }}</strong>
      </div>
      <p class="hint">可在原片语音或画面文字中核实的证据占比。</p>
      <dl class="checks">
        <template v-if="s.evaluation.timestampCoverageRate != null">
          <dt>时间戳覆盖率</dt><dd>{{ ws.formatPercent(s.evaluation.timestampCoverageRate) }}</dd>
        </template>
        <template v-if="s.evaluation.claimEvidenceSupportRate != null">
          <dt>结论支持率</dt><dd>{{ ws.formatPercent(s.evaluation.claimEvidenceSupportRate) }}</dd>
        </template>
        <template v-if="s.evaluation.structuredValid != null">
          <dt>结构完整性</dt>
          <dd :class="{ warning: !s.evaluation.structuredValid }">{{ s.evaluation.structuredValid ? '通过' : '待完善' }}</dd>
        </template>
        <template v-if="s.evaluation.criticPassed != null">
          <dt>Critic 核验</dt>
          <dd :class="{ warning: !s.evaluation.criticPassed }">{{ s.evaluation.criticPassed ? '通过' : '需复核' }}</dd>
        </template>
      </dl>
    </section>

    <section v-if="!s.loading || s.plan?.tasks?.length" aria-labelledby="plan-title">
      <div class="section-head">
        <h3 id="plan-title">分析计划</h3>
        <button
          v-if="s.plan?.tasks?.length && !s.editingPlan && !s.loading"
          class="btn btn-ghost" type="button" @click="ws.startPlanEdit()"
        >调整计划</button>
      </div>
      <p class="hint">{{ s.goal }}</p>
      <form v-if="s.editingPlan && !s.loading" class="editor" @submit.prevent="ws.rerunWithPlan()">
        <div v-for="(_, index) in s.planDraft" :key="index" class="plan-row">
          <textarea
            v-model="s.planDraft[index]" rows="2" class="field" maxlength="500"
            :aria-label="`任务 ${index + 1}`" :disabled="s.rerunLoading"
          ></textarea>
          <button
            type="button" class="btn btn-quiet remove"
            :aria-label="`删除任务 ${index + 1}`"
            :disabled="s.rerunLoading || s.planDraft.length <= 1"
            @click="ws.removePlanTask(index)"
          >
            <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" aria-hidden="true">
              <path d="M6 6l12 12M18 6 6 18"/>
            </svg>
          </button>
        </div>
        <button
          v-if="s.planDraft.length < 5" class="btn btn-quiet add" type="button"
          :disabled="s.rerunLoading" @click="ws.addPlanTask()"
        >＋ 添加任务</button>
        <div class="actions">
          <button class="btn btn-quiet" type="button" :disabled="s.rerunLoading" @click="ws.cancelPlanEdit()">取消</button>
          <button class="btn btn-primary" type="submit" :disabled="s.rerunLoading || !s.planDraft.some(task => task.trim())">
            {{ s.rerunLoading ? '提交中…' : '按新计划重跑' }}
          </button>
        </div>
      </form>
      <ol v-else-if="s.plan?.tasks?.length" class="task-list">
        <li v-for="(task, index) in s.plan.tasks" :key="index">{{ task }}</li>
      </ol>
      <p v-else class="hint">暂无可调整的任务。</p>
    </section>

    <section aria-labelledby="steps-title">
      <h3 id="steps-title">执行过程</h3>
      <ol class="steps">
        <li v-for="step in steps" :key="step.key" :class="step.state">
          <span class="dot" aria-hidden="true"></span>
          <span>{{ step.label }} <small v-if="step.role">{{ step.role }}</small></span>
          <span class="duration num">{{ step.time }}</span>
        </li>
      </ol>
    </section>
  </div>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import { clock, sourceLabel } from '../timeline.js'

const props = defineProps({
  ws: { type: Object, required: true },
  view: { type: String, required: true }
})
const emit = defineEmits(['seek'])
const s = computed(() => props.ws.sidebar)
const queryField = ref(null)
onMounted(() => queryField.value?.focus({ preventScroll: true }))

const STAGES = [
  { key: 'VIDEO_CONTEXT', label: '解析语音与画面', events: ['VIDEO_CONTEXT', 'ASR'] },
  { key: 'RETRIEVAL', label: '检索相关片段', events: ['RETRIEVAL', 'CONTEXT_COMPLETED', 'CHUNKS_COMPLETED', 'CRITIC_RETRY_REQUIRED'] },
  { key: 'PLANNER', label: '拆解分析任务', role: 'Planner', events: ['AGENT_LOOP', 'PLANNER'] },
  { key: 'EXECUTOR', label: '生成结构化结论', role: 'Executor', events: ['PLAN_COMPLETED', 'EXECUTOR_STARTED', 'EVIDENCE_REFRESHED'] },
  { key: 'CRITIC', label: '核验结论与证据', role: 'Critic', events: ['EXECUTOR_COMPLETED', 'CRITIC_STARTED'] }
]

const steps = computed(() => {
  const durations = s.value.trace?.stageDurationMs || {}
  return STAGES.map(step => {
    const ms = durations[step.key]
    if (s.value.loading && step.events.includes(s.value.stage)) {
      return { ...step, state: 'active', time: '进行中' }
    }
    if (ms != null) return { ...step, state: 'done', time: formatDuration(ms) }
    return { ...step, state: 'muted', time: s.value.loading ? '' : '未单独计时' }
  })
})

function formatDuration(ms) {
  return ms < 1000 ? `${ms} ms` : `${(ms / 1000).toFixed(1)} s`
}
</script>

<style scoped>
.search-panel, .details { color:var(--ink-2); font-size:14px; line-height:1.6; overflow-wrap:anywhere; }
.locate, .plan-row, .actions, .section-head { display:flex; align-items:center; gap:8px; }
.field { flex:1; min-width:0; font-size:14px; }
.btn { flex:none; min-height:33px; padding:0 12px; font-size:13px; }
.locate .btn { align-self:stretch; }
.hint, .error { margin:8px 0 0; color:var(--ink-3); font-size:13px; }
.error { color:var(--danger); }
.hits, .steps { margin:12px 0 0; padding:0; list-style:none; }
.hits li + li, .details section + section { border-top:1px solid var(--line); }
.hit {
  width:100%; display:flex; align-items:center; flex-wrap:wrap; gap:5px 10px;
  padding:12px 6px; border:0; border-radius:5px; color:inherit; text-align:left;
  background:none; font:inherit; overflow-wrap:anywhere;
}
.hit:hover { background:var(--surface-elevated); }
.hit-time { color:var(--brand); font:600 14px var(--font-mono); }
.hit-source { color:var(--ink-3); font-size:12px; }
.hit-text { width:100%; }
.details section { padding:16px 0; }
.details section:first-child { padding-top:0; }
.section-head { justify-content:space-between; }
h3 { font-size:15px; font-weight:600; color:var(--ink); margin:0; }
.metric { color:var(--brand); font:600 22px var(--font-mono); }
.checks { display:grid; grid-template-columns:1fr auto; gap:6px; margin:12px 0 0; font-size:13px; }
.checks dd { margin:0; text-align:right; color:var(--ok); }
.checks .warning { color:var(--warn); }
.task-list { padding-left:24px; margin:12px 0 0; }
.task-list li + li { margin-top:8px; }
.task-list li::marker { font-family:var(--font-mono); color:var(--brand); }
.editor { display:grid; gap:10px; margin-top:14px; }
.plan-row textarea { resize:vertical; padding:8px 10px; line-height:1.6; min-height:52px; }
.remove { width:32px; padding:0; }
.add { justify-self:start; color:var(--brand); }
.actions { justify-content:flex-end; }
.steps li { display:grid; grid-template-columns:14px 1fr auto; align-items:center; gap:10px; padding:5px 0; }
.dot { width:9px; height:9px; border-radius:50%; border:1px solid var(--line-strong); }
.done .dot { background:var(--ok); border-color:transparent; }
.active .dot { background:var(--brand); border-color:transparent; box-shadow:0 0 0 4px var(--brand-soft); }
.steps small, .duration { color:var(--ink-3); font-size:12px; }
.steps small { margin-left:3px; }
.steps li.active .duration { color:var(--brand); }
.muted { color:var(--ink-4); }
@media (max-width:780px) {
  .field, .plan-row textarea { font-size:16px; }
}
</style>
