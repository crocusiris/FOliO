<template>
  <section class="library" aria-labelledby="library-title">
    <header class="library-head">
      <h2 id="library-title">最近视频</h2>
      <label v-if="user && totalCount > 0" class="search">
        <span class="sr-only">搜索视频名称</span>
        <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" aria-hidden="true">
          <circle cx="10" cy="10" r="7" /><path d="m15 15 6 6" />
        </svg>
        <input :value="search" type="search" placeholder="搜索视频" @input="emit('update:search', $event.target.value)" />
      </label>
    </header>

    <div v-if="!user" class="placeholder">
      <svg width="40" height="40" viewBox="0 0 40 40" fill="none" stroke="currentColor" stroke-width="2" stroke-linejoin="round" stroke-linecap="round" aria-hidden="true">
        <path d="M12 5h16M8 10h24" />
        <rect x="4" y="15" width="32" height="21" rx="3" />
        <path d="m17 21 8 4.5-8 4.5Z" />
      </svg>
      <p><button type="button" class="login" @click="emit('login')">登录</button>后，可在这里查看导入的视频和分析笔记。</p>
    </div>
    <p v-else-if="listLoading && !totalCount" class="placeholder" role="status">正在载入视频库…</p>
    <div v-else-if="listError" class="placeholder" role="alert">
      <span>{{ listError }}</span>
      <button class="btn btn-ghost" type="button" :disabled="listLoading" @click="emit('reload')">
        {{ listLoading ? '加载中…' : '重新加载' }}
      </button>
    </div>
    <p v-else-if="!totalCount" class="placeholder">这里还没有视频。选择本地文件或粘贴链接即可开始。</p>
    <div v-else-if="!items.length" class="placeholder" role="status">
      <span>没有找到「{{ search }}」</span>
      <button class="btn btn-ghost" type="button" @click="emit('update:search', '')">清除搜索</button>
    </div>

    <div v-else class="files" :class="{ 'has-duration': showDuration }">
      <div class="file-head">
        <span>视频名称</span>
        <span v-if="showDuration">时长</span>
        <span>状态</span>
        <button
          type="button"
          class="sort"
          :aria-label="ascending ? '导入时间从早到晚，切换为从晚到早' : '导入时间从晚到早，切换为从早到晚'"
          @click="ascending = !ascending"
        >
          导入时间
          <svg :class="{ ascending }" width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
            <path d="M12 4v16m-6-6 6 6 6-6" />
          </svg>
        </button>
      </div>
      <ul class="file-list">
        <li v-for="{ item, status, duration } in rows" :key="item.id" class="file">
          <div v-if="confirmingId === item.id" class="confirm" role="group" :aria-label="`确认删除 ${item.filename}`" @keydown.esc="cancelDelete">
            <div>
              <strong :title="item.filename">{{ item.filename }}</strong>
              <span>删除后不可恢复</span>
            </div>
            <button ref="cancelButtons" class="btn btn-quiet" type="button" :disabled="deletingId !== null" @click="cancelDelete">取消</button>
            <button class="btn btn-danger" type="button" :disabled="deletingId !== null" @click="emit('delete', item)">
              {{ deletingId === item.id ? '删除中…' : '删除' }}
            </button>
          </div>
          <template v-else>
            <button type="button" class="open-video" :title="item.filename" @click="emit('select', item)">
              <span class="cover" :class="`cover-${status.tone}`" aria-hidden="true">
                <svg v-if="status.tone === 'busy'" width="30" height="30" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round">
                  <path d="M3 10v4M7.5 6v12M12 3v18M16.5 7v10M21 10v4" />
                </svg>
                <svg v-else width="26" height="26" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.5" stroke-linejoin="round">
                  <rect x="2" y="5" width="20" height="14" rx="2" /><path d="m10 9 5 3-5 3z" />
                </svg>
                <img v-if="item.coverUrl" :key="item.coverUrl" :src="item.coverUrl" alt="" loading="lazy" referrerpolicy="no-referrer" @error="$event.target.hidden = true" />
                <span v-if="duration" class="mobile-duration num">{{ duration }}</span>
              </span>
              <span class="filename">{{ item.filename }}</span>
            </button>
            <span v-if="showDuration" class="duration num">{{ duration || '—' }}</span>
            <span class="status" :class="`tone-${status.tone}`">
              <svg width="17" height="17" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
                <path v-if="status.tone === 'ok'" d="m4 12 5 5L20 6" />
                <path v-else-if="status.tone === 'busy'" d="M21 10a9 9 0 1 0-1 7M21 4v6h-6" />
                <path v-else-if="status.tone === 'danger'" d="M12 3a9 9 0 1 0 0 18 9 9 0 1 0 0-18M12 7v6m0 3v.5" />
                <path v-else d="M12 3a9 9 0 1 0 0 18 9 9 0 1 0 0-18M12 7v5l3 2" />
              </svg>
              {{ status.label }}
            </span>
            <span class="import-time num" :title="item.uploadTime">{{ formatTime(item.uploadTime) }}</span>
            <button
              type="button"
              class="btn btn-quiet remove"
              :aria-label="`删除 ${item.filename}`"
              title="删除视频"
              :disabled="deletingId !== null"
              @click="requestDelete(item.id)"
            >
              <svg width="17" height="17" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
                <path d="M3 6h18M9 6V3h6v3M5 6l1 15h12l1-15M10 10v7m4-7v7" />
              </svg>
            </button>
          </template>
        </li>
      </ul>
    </div>
  </section>
</template>

<script setup>
import { computed, nextTick, ref, watch } from 'vue'

const props = defineProps({
  user: { type: Object, default: null },
  items: { type: Array, default: () => [] },
  totalCount: { type: Number, default: 0 },
  search: { type: String, default: '' },
  activeTasks: { type: Array, default: () => [] },
  deletingId: { type: [Number, String], default: null },
  listLoading: { type: Boolean, default: false },
  listError: { type: String, default: '' }
})
const emit = defineEmits(['select', 'delete', 'login', 'reload', 'update:search'])

const ascending = ref(false)
const confirmingId = ref(null)
const cancelButtons = ref([])

watch(() => props.deletingId, (id, previous) => {
  if (id == null && previous === confirmingId.value) confirmingId.value = null
})
watch([() => props.user, () => props.search], () => { confirmingId.value = null })

const requestDelete = async id => {
  confirmingId.value = id
  await nextTick()
  cancelButtons.value[0]?.focus()
}

const cancelDelete = async event => {
  if (props.deletingId !== null) return
  const row = event.currentTarget.closest('li')
  confirmingId.value = null
  await nextTick()
  row?.querySelector('.remove')?.focus()
}

const mediaStatus = {
  COMPLETED: { label: '可分析', tone: 'ok' },
  PROCESSING: { label: '处理中', tone: 'busy' },
  FAILED: { label: '处理失败', tone: 'danger' }
}

const rows = computed(() => {
  const tasks = new Map(props.activeTasks.map(task => [String(task.id), task.type]))
  return props.items.map(item => {
    const task = tasks.get(String(item.id))
    const status = task
      ? { label: task === 'ai' ? '分析中' : '转写中', tone: 'busy' }
      : mediaStatus[item.status] || { label: '等待处理', tone: 'muted' }
    return { item, status, duration: formatDuration(item.durationSeconds), time: Date.parse(item.uploadTime) || 0 }
  }).sort((a, b) => ascending.value ? a.time - b.time : b.time - a.time)
})

const showDuration = computed(() => rows.value.some(row => row.duration))

const pad = n => String(n).padStart(2, '0')
function formatDuration(value) {
  if (!Number.isFinite(value) || value <= 0) return ''
  const seconds = Math.floor(value)
  const hours = Math.floor(seconds / 3600)
  return `${hours ? pad(hours) + ':' : ''}${pad(Math.floor(seconds / 60) % 60)}:${pad(seconds % 60)}`
}

function formatTime(value) {
  if (!value) return '—'
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) return '—'
  const day = `${pad(date.getMonth() + 1)}/${pad(date.getDate())}`
  const clock = `${pad(date.getHours())}:${pad(date.getMinutes())}`
  return date.getFullYear() === new Date().getFullYear() ? `${day} ${clock}` : `${date.getFullYear()}/${day}`
}
</script>

<style scoped>
.library { min-width: 0; }
.library-head, .search, .placeholder, .open-video, .sort, .status, .confirm {
  display: flex;
  align-items: center;
}
.library-head { justify-content: space-between; gap: 8px; margin-bottom: 14px; }
.library-head h2 { margin: 0; flex: none; font-size: 24px; font-weight: 600; line-height: 1.4; }
.search {
  border: 1px solid var(--line-strong);
  border-radius: 6px;
  width: 214px;
  min-width: 0;
  padding: 0 10px;
  gap: 9px;
  color: var(--ink-3);
  background: #151719;
}
.search svg { flex: none; }
.search input {
  min-width: 0;
  width: 100%;
  border: 0;
  outline: none;
  background: transparent;
  color: var(--ink);
  min-height: 35px;
  padding: 0;
  font-size: 14px;
}
.search input::placeholder { color: var(--ink-3); }
.search:focus-within { border-color: var(--brand); }
.placeholder {
  min-height: 165px;
  flex-direction: column;
  justify-content: center;
  gap: 14px;
  padding: 22px;
  margin: 0;
  background: var(--surface);
  border: 1px solid var(--line);
  border-radius: 9px;
  color: var(--ink-3);
  text-align: center;
  overflow-wrap: anywhere;
}
.placeholder p { margin: 0; }
.placeholder svg { color: var(--ink-4); }
.login, .sort, .open-video { border: 0; background: transparent; padding: 0; color: inherit; text-align: left; }
.login { color: var(--brand); font-weight: 600; margin-right: 3px; }
.files { --columns: minmax(0, 1fr) 16% 16% 36px; }
.files.has-duration { --columns: minmax(0, 1fr) 12% 15% 16% 36px; }
.file-head, .file {
  display: grid;
  grid-template-columns: var(--columns);
  align-items: center;
  padding: 0 10px;
}
.file-head { border-radius: 5px 5px 0 0; font-size: 13px; color: var(--ink-3); background: var(--surface-elevated); }
.sort { gap: 5px; min-height: 38px; justify-self: start; }
.sort .ascending { transform: rotate(180deg); }
.file-list { list-style: none; padding: 0; margin: 0; }
.file {
  position: relative;
  min-height: 65px;
  border-bottom: 1px solid var(--line);
}
.open-video { gap: 16px; padding: 10px 14px 10px 0; min-width: 0; font-size: 15px; }
.open-video::after { content: ''; position: absolute; inset: 0; }
.cover {
  position: relative;
  overflow: hidden;
  flex: none;
  width: 74px;
  aspect-ratio: 16 / 9;
  border-radius: 4px;
  display: grid;
  place-items: center;
  background: #253e46;
  color: #a3d7e2;
}
.cover-busy { background: #4a4058; color: #ead9ff; }
.cover-danger { background: #493233; color: #ffc6c8; }
.cover img { position: absolute; inset: 0; width: 100%; height: 100%; object-fit: cover; }
.mobile-duration { display: none; }
.filename, .confirm strong { white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.duration { font: 14px/1.3 var(--font-mono); color: var(--ink-2); }
.import-time { color: var(--ink-3); font-size: 14px; }
.status { gap: 7px; font-size: 14px; }
.tone-ok { color: var(--brand); }
.tone-busy { color: var(--ink-2); }
.tone-danger { color: var(--danger); }
.tone-muted { color: var(--ink-3); }
.remove { position: relative; width: 36px; color: var(--ink-3); padding: 0; }
.confirm { grid-column: 1 / -1; gap: 8px; padding: 8px 0; }
.confirm div { display: grid; flex: 1; min-width: 0; }
.confirm strong { font-weight: 500; }
.confirm span { color: var(--danger); font-size: 12px; }
@media (hover: hover) and (pointer: fine) {
  .file:hover { background: var(--surface); }
  .sort:hover, .open-video:hover { color: var(--brand); }
  .remove:hover { color: var(--danger); }
  .login:hover { text-decoration: underline; }
}
@media (max-width: 790px) {
  .library-head h2 { font-size: 21px; }
  .search { width: min(180px, 57%); }
  .search input { min-height: 39px; font-size: 16px; }
  .file-head { display: none; }
  .file-list { border-top: 1px solid var(--line); }
  .file {
    grid-template-columns: minmax(0, 1fr) auto auto 40px;
    padding: 12px 0 12px 84px;
    gap: 5px 10px;
  }
  .open-video { grid-area: 1 / 1 / 2 / 4; padding: 0; }
  .cover { position: absolute; left: 0; top: 50%; transform: translateY(-50%); }
  .status { grid-area: 2 / 1 / 3 / 2; gap: 4px; }
  .duration { grid-area: 2 / 2 / 3 / 3; }
  .import-time { grid-area: 2 / 3 / 3 / 4; }
  .duration, .status, .import-time { font-size: 12px; white-space: nowrap; }
  .remove { grid-area: 1 / 4 / 3 / 5; min-height: 40px; width: 40px; }
  .confirm { margin-left: -84px; padding: 0; }
}
@media (max-width: 500px) {
  .duration, .status svg { display: none; }
  .mobile-duration {
    display: block;
    position: absolute;
    bottom: 2px;
    right: 2px;
    padding: 0 3px;
    border-radius: 2px;
    font-size: 10px;
    line-height: 1.4;
    color: var(--ink);
    background: rgb(0 0 0 / 75%);
  }
  .file { column-gap: 4px; }
}
@media (max-width: 365px) {
  .cover { width: 54px; }
  .file { padding-left: 62px; }
  .confirm { margin-left: -62px; }
}
</style>
