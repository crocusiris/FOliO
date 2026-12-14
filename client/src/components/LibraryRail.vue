<template>
  <nav class="rail" :class="{ 'is-open': open }" aria-label="视频库">
    <div class="rail-head">
      <a class="brand" href="./" @click.prevent="emit('new')">
        <BrandMark :size="20" />
        <span class="brand-name" translate="no">FOliO</span>
      </a>
      <button
        class="btn btn-quiet rail-toggle desktop-only"
        type="button"
        aria-label="收起侧边栏"
        title="收起侧边栏"
        @click="emit('collapse')"
      >
        <svg width="17" height="17" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><rect x="3" y="4" width="18" height="16" rx="3"/><path d="M9 4v16"/></svg>
      </button>
      <button
        class="btn btn-quiet rail-toggle mobile-only"
        type="button"
        aria-label="关闭侧边栏"
        @click="emit('close')"
      >
        <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round"><path d="M6 6l12 12M18 6L6 18"/></svg>
      </button>
    </div>

    <button class="rail-new" type="button" @click="emit('new')">
      <span class="new-badge" aria-hidden="true">
        <svg width="13" height="13" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.4" stroke-linecap="round"><path d="M12 5v14M5 12h14"/></svg>
      </span>
      <span>导入新视频</span>
    </button>

    <div v-if="uploading" class="rail-upload" role="status">
      <div class="rail-upload-row">
        <span>正在上传</span>
        <span class="num">{{ uploadPercent === null ? '…' : `${uploadPercent}%` }}</span>
      </div>
      <div class="rail-upload-bar">
        <i :style="{ transform: `scaleX(${(uploadPercent || 0) / 100})` }"></i>
      </div>
    </div>

    <label v-if="user && totalCount > 0" class="rail-search">
      <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" aria-hidden="true"><circle cx="11" cy="11" r="7"/><path d="M20 20l-3.5-3.5"/></svg>
      <span class="sr-only">搜索视频名称</span>
      <input
        :value="search"
        type="search"
        placeholder="搜索视频…"
        @input="emit('update:search', $event.target.value)"
      />
    </label>

    <div class="rail-list">
      <p v-if="!user" class="rail-hint">登录后，你上传和导入的视频会沉淀在这里，随时点开续读与追问。</p>
      <template v-else>
        <p v-if="listLoading && !items.length" class="rail-hint">正在整理视频库…</p>
        <div v-else-if="listError" class="rail-hint">
          <span>{{ listError }}</span>
          <button class="btn btn-ghost rail-retry" type="button" @click="emit('reload')">重新加载</button>
        </div>
        <p v-else-if="!totalCount" class="rail-hint">视频库还是空的。拖入一节课或粘贴链接，即可开启第一次溯源分析。</p>
        <div v-else-if="!items.length" class="rail-hint">
          <span>没有找到「{{ search }}」</span>
          <button class="btn btn-quiet rail-retry" type="button" @click="emit('update:search', '')">清除搜索</button>
        </div>

        <span v-if="items.length" class="rail-label">最近</span>
        <ul v-if="items.length" class="rail-items">
          <li v-for="item in items" :key="item.id">
            <div
              v-if="confirmingId === item.id"
              class="rail-confirm"
              role="group"
              :aria-label="`确认删除 ${item.filename}`"
            >
              <span>删除后不可恢复</span>
              <button class="btn btn-quiet" type="button" @click="confirmingId = null">取消</button>
              <button class="btn btn-danger" type="button" :disabled="deletingId === item.id" @click="confirmDelete(item)">
                {{ deletingId === item.id ? '删除中…' : '删除' }}
              </button>
            </div>
            <div v-else class="rail-item" :class="{ 'is-active': item.id === activeId }">
              <button
                class="rail-item-main"
                type="button"
                :aria-current="item.id === activeId ? 'page' : null"
                @click="emit('select', item)"
              >
                <span class="item-icon" :class="`tone-${statusOf(item).tone}`" aria-hidden="true">
                  <svg width="11" height="11" viewBox="0 0 24 24" fill="currentColor"><path d="M8 5.5v13l10.5-6.5z"/></svg>
                </span>
                <span class="item-text">
                  <span class="item-name" :title="item.filename">{{ item.filename }}</span>
                  <span class="item-meta">
                    <span class="num">{{ formatTime(item.uploadTime) }}</span>
                    <span class="meta-sep" aria-hidden="true">·</span>
                    <span class="item-status" :class="`tone-${statusOf(item).tone}`">{{ statusOf(item).label }}</span>
                  </span>
                </span>
              </button>
              <button
                class="rail-delete btn btn-quiet"
                type="button"
                :aria-label="`删除 ${item.filename}`"
                title="删除视频"
                @click="confirmingId = item.id"
              >
                <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="M4 7h16M10 11v6M14 11v6M6 7l1 12h10l1-12M9 7V4h6v3"/></svg>
              </button>
            </div>
          </li>
        </ul>
      </template>
    </div>

    <div class="rail-foot">
      <template v-if="user">
        <span class="avatar" aria-hidden="true">{{ initial }}</span>
        <span class="foot-meta">
          <span class="foot-name">{{ user.nickname }}</span>
        </span>
        <button class="btn btn-quiet foot-btn" type="button" @click="emit('logout')">退出</button>
      </template>
      <template v-else>
        <button class="btn btn-sand foot-login" type="button" @click="emit('login')">
          登录 / 注册账号
        </button>
      </template>
    </div>
  </nav>
</template>

<script setup>
import { computed, ref, watch } from 'vue'
import BrandMark from './BrandMark.vue'

const props = defineProps({
  open: { type: Boolean, default: false },
  user: { type: Object, default: null },
  items: { type: Array, default: () => [] },
  totalCount: { type: Number, default: 0 },
  search: { type: String, default: '' },
  activeId: { type: [Number, String], default: null },
  activeTasks: { type: Array, default: () => [] },
  deletingId: { type: [Number, String], default: null },
  listLoading: { type: Boolean, default: false },
  listError: { type: String, default: '' },
  uploading: { type: Boolean, default: false },
  uploadPercent: { type: Number, default: null }
})

const emit = defineEmits(['new', 'select', 'delete', 'login', 'logout', 'reload', 'collapse', 'close', 'update:search'])

const confirmingId = ref(null)
const initial = computed(() => (props.user?.nickname || '访').trim().slice(0, 1).toUpperCase())

watch(() => props.deletingId, (id, previous) => {
  if (!id && previous === confirmingId.value) confirmingId.value = null
})

const confirmDelete = item => emit('delete', item)

const statusOf = item => {
  const task = props.activeTasks.find(entry => String(entry.id) === String(item.id))
  if (task) return { label: task.type === 'ai' ? '分析中' : '转写中', tone: 'info' }
  return ({
    COMPLETED: { label: '可分析', tone: 'ok' },
    PROCESSING: { label: '处理中', tone: 'info' },
    FAILED: { label: '处理失败', tone: 'danger' }
  })[item.status] || { label: '等待处理', tone: 'muted' }
}

const formatTime = value => {
  if (!value) return '--'
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) return '--'
  return `${date.getMonth() + 1}/${date.getDate()} ${String(date.getHours()).padStart(2, '0')}:${String(date.getMinutes()).padStart(2, '0')}`
}
</script>

<style scoped>
.rail {
  display: flex;
  flex-direction: column;
  gap: 10px;
  height: 100%;
  padding: 14px 12px 12px;
}

.rail-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 2px 4px;
}

.brand {
  display: inline-flex;
  align-items: center;
  gap: 9px;
  color: var(--ink);
  text-decoration: none;
}
.brand-name {
  font-family: var(--font-serif);
  font-size: 20px;
  font-weight: 500;
  letter-spacing: -0.01em;
  line-height: 1;
}

.rail-toggle {
  width: 32px;
  min-height: 32px;
  padding: 0;
  border-radius: 8px;
}
.mobile-only { display: none; }

/* Claude 标志性的 "+ New chat" 轻巧动作项 */
.rail-new {
  display: flex;
  align-items: center;
  gap: 10px;
  width: 100%;
  min-height: 38px;
  padding: 6px 8px;
  margin-top: 2px;
  border: 0;
  border-radius: 10px;
  background: transparent;
  color: var(--ink);
  font-size: 13.5px;
  font-weight: 500;
  text-align: left;
  transition: background-color 140ms var(--ease-out), transform 140ms var(--ease-out);
}
.rail-new:active { transform: scale(0.985); }
.new-badge {
  width: 24px;
  height: 24px;
  flex: none;
  display: grid;
  place-items: center;
  border-radius: 999px;
  background: var(--brand);
  color: var(--surface);
  transition: background-color 140ms var(--ease-out);
}
@media (hover: hover) and (pointer: fine) {
  .rail-new:hover { background: rgb(20 20 19 / 5%); }
  .rail-new:hover .new-badge { background: var(--brand-hover); }
}

.rail-upload {
  display: grid;
  gap: 6px;
  padding: 9px 10px;
  border-radius: var(--radius-s);
  background: var(--surface);
  box-shadow: var(--ring);
  font-size: 12px;
  color: var(--ink-2);
}
.rail-upload-row { display: flex; justify-content: space-between; align-items: center; }
.rail-upload-bar { height: 4px; border-radius: 4px; background: var(--sand); overflow: hidden; }
.rail-upload-bar i {
  display: block;
  height: 100%;
  background: var(--brand);
  transform-origin: left;
  transition: transform 220ms var(--ease-out);
}

.rail-search {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 0 10px;
  min-height: 34px;
  border-radius: 9px;
  background: rgb(255 255 255 / 55%);
  box-shadow: 0 0 0 1px rgb(20 20 19 / 7%);
  color: var(--ink-4);
  transition: background-color 140ms var(--ease-out), box-shadow 140ms var(--ease-out);
}
.rail-search input {
  flex: 1;
  min-width: 0;
  border: 0;
  outline: 0;
  background: transparent;
  font-size: 13px;
  color: var(--ink);
}
.rail-search input::placeholder { color: var(--ink-4); }
.rail-search:focus-within {
  background: var(--surface-elevated);
  box-shadow: 0 0 0 1px var(--brand);
}

.rail-list {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  margin: 0 -4px;
  padding: 4px 4px 0;
}
.rail-hint {
  display: grid;
  gap: 8px;
  justify-items: start;
  padding: 10px 8px;
  color: var(--ink-3);
  font-size: 12.5px;
  line-height: 1.65;
}
.rail-retry { min-height: 30px; font-size: 12px; }
.rail-label {
  display: block;
  margin: 4px 8px 6px;
  color: var(--ink-4);
  font-size: 11.5px;
  font-weight: 500;
  letter-spacing: 0.04em;
}
.rail-items {
  list-style: none;
  margin: 0;
  padding: 0;
  display: grid;
  gap: 2px;
}

/* 严格无左侧竖线装饰（P-38），使用整块暖沙底色区分选中态 */
.rail-item {
  position: relative;
  display: flex;
  align-items: center;
  border-radius: 9px;
  transition: background-color 140ms var(--ease-out);
}
.rail-item.is-active {
  background: var(--sand);
}
.rail-item-main {
  flex: 1;
  min-width: 0;
  display: grid;
  grid-template-columns: 24px minmax(0, 1fr);
  gap: 9px;
  align-items: center;
  padding: 8px;
  border: 0;
  border-radius: 9px;
  background: transparent;
  text-align: left;
}
.item-icon {
  width: 24px;
  height: 24px;
  border-radius: 7px;
  display: grid;
  place-items: center;
  background: rgb(20 20 19 / 7%);
  color: var(--ink-3);
}
.rail-item.is-active .item-icon {
  background: var(--brand-soft);
  color: var(--brand-ink);
}
.item-icon.tone-info { background: var(--info-soft); color: var(--info); }
.item-icon.tone-danger { background: var(--danger-soft); color: var(--danger); }

.item-text { min-width: 0; display: grid; gap: 2px; }
.item-name {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 13px;
  font-weight: 400;
  color: var(--ink-2);
}
.rail-item.is-active .item-name {
  color: var(--ink);
  font-weight: 500;
}
.item-meta {
  display: flex;
  align-items: center;
  gap: 5px;
  font-size: 11.5px;
  color: var(--ink-4);
}
.meta-sep { opacity: 0.6; }
.item-status.tone-ok { color: var(--ink-3); }
.item-status.tone-info { color: var(--info); }
.item-status.tone-danger { color: var(--danger); }

.rail-delete {
  position: absolute;
  right: 4px;
  width: 28px;
  min-height: 28px;
  padding: 0;
  border-radius: 7px;
  opacity: 0;
  transition: opacity 140ms var(--ease-out), background-color 140ms var(--ease-out), color 140ms var(--ease-out);
}
.rail-item:focus-within .rail-delete { opacity: 1; }

.rail-confirm {
  display: flex;
  align-items: center;
  gap: 5px;
  padding: 7px 8px;
  border-radius: 9px;
  background: var(--danger-soft);
  font-size: 12px;
  color: var(--danger);
}
.rail-confirm span { flex: 1; }
.rail-confirm .btn { min-height: 26px; padding: 0 9px; font-size: 12px; }

@media (hover: hover) and (pointer: fine) {
  .rail-item:not(.is-active):hover { background: rgb(20 20 19 / 4.5%); }
  .rail-item:hover .rail-delete { opacity: 1; }
  .rail-item:hover .rail-item-main { padding-right: 34px; }
  .rail-delete:hover { color: var(--danger) !important; background: rgb(181 51 51 / 9%) !important; }
}

.rail-foot {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 10px 4px 2px;
  border-top: 1px solid var(--line);
}
.avatar {
  width: 30px;
  height: 30px;
  flex: none;
  border-radius: 999px;
  display: grid;
  place-items: center;
  background: var(--charcoal);
  color: var(--surface);
  font-size: 12.5px;
  font-weight: 500;
}
.foot-meta { flex: 1; min-width: 0; display: grid; }
.foot-name {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 13px;
  font-weight: 500;
  color: var(--ink);
}
.foot-btn { min-height: 30px; padding: 0 10px; font-size: 12.5px; }
.foot-login { width: 100%; min-height: 36px; font-size: 13px; }

@media (max-width: 1279px) {
  .desktop-only { display: none; }
  .mobile-only { display: inline-flex; }
}
@media (max-width: 860px) {
  .rail-delete { opacity: 1; }
}
</style>
