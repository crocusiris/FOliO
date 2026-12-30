<template>
  <div v-if="!content" class="empty">
    <p v-if="error" class="warning" role="alert">{{ error }}</p>
    <p v-else>没有识别到可展示的语音。</p>
    <button v-if="error" class="btn btn-ghost" type="button" @click="emit('retry')">重试</button>
  </div>
  <template v-else>
    <div class="toolbar">
      <div class="search">
        <svg viewBox="0 0 24 24" aria-hidden="true"><circle cx="10" cy="10" r="7"/><path d="m15 15 6 6"/></svg>
        <input v-model="query" type="search" class="field" aria-label="搜索文字稿" placeholder="搜索文字稿"
          maxlength="200" @keydown.esc="query = ''" />
      </div>
      <div class="summary">
        <span role="status">{{ summary }}</span>
        <button v-if="segments.length && !searching" type="button" class="follow"
          :aria-pressed="following" @click="following = !following">
          <svg viewBox="0 0 24 24" aria-hidden="true"><circle cx="12" cy="12" r="7"/><path d="M12 2v5m0 10v5M2 12h5m10 0h5"/><circle cx="12" cy="12" r="1"/></svg>
          跟随播放
        </button>
      </div>
    </div>

    <div ref="list" class="lines" tabindex="0" aria-label="文字稿内容" @wheel="stopFollowing"
      @touchmove="stopFollowing" @keydown="onListKey">
      <p v-if="error" class="warning" role="alert">{{ error }}</p>
      <p v-if="track.loading" class="notice" role="status">正在加载时间码…</p>
      <p v-else-if="track.error" class="notice" role="status">
        {{ track.error }}
        <button type="button" @click="emit('reload')">重试</button>
      </p>
      <div v-else-if="track.incomplete || !segments.length" class="notice">
        <span v-if="track.incomplete" class="warning">部分语音未识别，文字稿和字幕可能有缺漏。</span>
        <span v-else>这份文字稿没有可用的时间码，可搜索和导出文本。</span>
        <template v-if="track.supported">
          <button v-if="!confirming" type="button" @click="confirming = true">重新转写</button>
          <div v-else>
            重新识别整段语音可能产生费用，成功后会更新文字稿。
            <button type="button" @click="emit('rerun')">确认转写</button>
            <button type="button" @click="confirming = false">取消</button>
          </div>
        </template>
      </div>
      <div v-if="!rows.length" class="empty">
        <p>没有找到匹配的文字。</p>
        <button type="button" class="btn btn-ghost small" @click="query = ''">清空搜索</button>
      </div>
      <pre v-else-if="!segments.length && !searching">{{ content }}</pre>
      <template v-else>
        <component :is="segments.length ? 'button' : 'p'" v-for="row in pageRows" :key="row.index"
          :type="segments.length ? 'button' : undefined" class="line"
          :aria-current="row.index === active ? 'time' : undefined"
          @click="segments.length && emit('seek', row.startMs / 1000)">
          <span v-if="segments.length" class="stamp num">{{ clock(row.startMs / 1000) }}</span>
          <span class="text"><template v-for="(part, i) in row.parts" :key="i"><mark v-if="i % 2">{{ part }}</mark><template v-else>{{ part }}</template></template></span>
        </component>
      </template>
    </div>
    <nav v-if="pages > 1 && (segments.length || searching)" aria-label="文字稿分页">
      <button class="btn btn-quiet small" type="button" :disabled="page === 0" @click="changePage(-1)">上一页</button>
      <span class="num">{{ page + 1 }} / {{ pages }}</span>
      <button class="btn btn-quiet small" type="button" :disabled="page + 1 >= pages" @click="changePage(1)">下一页</button>
    </nav>
  </template>
</template>

<script setup>
import { computed, ref, watch } from 'vue'
import { clock } from '../timeline.js'
import { transcriptRows } from '../transcript.js'

const props = defineProps({
  track: { type: Object, required: true },
  content: { type: String, required: true },
  segments: { type: Array, required: true },
  active: { type: Number, required: true },
  error: { type: String, default: '' }
})
const emit = defineEmits(['seek', 'reload', 'retry', 'rerun'])
const query = ref('')
const list = ref(null)
const following = ref(true)
const confirming = ref(false)
const page = ref(0)
const pageSize = 100
const searching = computed(() => Boolean(query.value.trim()))
const rows = computed(() => transcriptRows(props.segments, props.content, query.value))
const pages = computed(() => Math.ceil(rows.value.length / pageSize))
const pageRows = computed(() => rows.value.slice(page.value * pageSize, (page.value + 1) * pageSize))
const summary = computed(() => {
  if (searching.value) return '匹配 ' + rows.value.length.toLocaleString('zh-CN') + ' 段'
  const length = props.content.length.toLocaleString('zh-CN') + ' 字'
  return props.segments.length ? props.segments.length.toLocaleString('zh-CN') + ' 段 · ' + length : length
})

function stopFollowing() {
  if (!searching.value && list.value.scrollHeight > list.value.clientHeight) following.value = false
}

function onListKey(event) {
  if (['ArrowUp', 'ArrowDown', 'PageUp', 'PageDown', 'Home', 'End', 'Tab'].includes(event.key)) stopFollowing()
}

function changePage(step) {
  if (!searching.value) following.value = false
  page.value += step
  list.value.scrollTop = 0
}

// Search and manual reading must not be disturbed by playback. Only scroll the
// inner list. Keep long videos bounded to one page of DOM nodes.
const target = computed(() => !searching.value && following.value ? props.active : -1)
watch([rows, target], ([items, index], [previous]) => {
  if (index >= 0) page.value = Math.floor(index / pageSize)
  else if (previous !== items) {
    page.value = 0
    if (list.value) list.value.scrollTop = 0
  }
}, { immediate: true })

watch([list, pageRows, target], () => {
  const area = list.value
  if (!area || target.value < 0) return
  const line = area.querySelector('[aria-current="time"]')
  if (!line) return
  if (line.offsetTop < area.scrollTop || line.offsetTop + line.offsetHeight > area.scrollTop + area.clientHeight) {
    area.scrollTop = line.offsetTop - Math.max(0, (area.clientHeight - line.offsetHeight) / 2)
  }
}, { flush: 'post' })
</script>

<style scoped>
.toolbar { padding: 14px calc(var(--gutter) + 4px) 0; }
.search { position: relative; }
svg { width: 16px; height: 16px; stroke: currentColor; stroke-width: 1.7; fill: none; stroke-linecap: round; }
.search svg { position: absolute; top: 11px; left: 12px; color: var(--ink-3); pointer-events: none; }
.search input { padding: 0 12px 0 36px; height: 38px; background: #151719; }
.summary, nav, .follow { display: flex; align-items: center; justify-content: space-between; color: var(--ink-3); font-size: 13px; }
.summary { min-height: 40px; }
.follow { gap: 5px; padding: 7px 0; }
.follow[aria-pressed="true"] { color: var(--brand); }
.lines { flex: 1; min-height: 0; overflow: auto; overscroll-behavior: contain; position: relative; padding: 0 var(--gutter) 14px; outline-offset: -2px; }
.line, pre { font: 15px/1.75 var(--font-sans); white-space: pre-wrap; overflow-wrap: anywhere; color: var(--ink-2); }
.line { display: flex; width: 100%; gap: 12px; text-align: left; border-radius: 6px; padding: 11px 12px; }
.line[aria-current] { background: var(--brand-soft); color: var(--ink); box-shadow: inset 0 0 0 1px #586348; }
.stamp { flex: none; color: var(--ink-3); font-size: 14px; line-height: 26px; }
.line[aria-current] .stamp, button.line:hover .stamp { color: var(--brand); }
button.line:not([aria-current]):hover { background: var(--line); }
mark { color: #161e08; background: var(--brand); border-radius: 2px; }
pre { margin: 0 4px; }
.notice, .warning { font-size: 13px; color: var(--ink-3); line-height: 1.8; margin: 0 4px 10px; }
.warning { color: var(--warn); }
.notice button { color: var(--brand); padding: 4px; }
.empty { text-align: center; padding: 24px 12px; color: var(--ink-3); }
.empty p { margin-bottom: 10px; }
nav { padding: 6px var(--gutter); border-top: 1px solid var(--line); }
@media (max-width: 780px) {
  .toolbar { padding-top: 10px; }
  .search input { font-size: 16px; }
  .line { padding: 9px 8px; gap: 9px; }
}
</style>
