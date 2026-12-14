<template>
  <div
    class="shell"
    :class="{
      'is-home': !workspaceOpen,
      'rail-open': railOpen,
      'rail-collapsed': railCollapsed && !isNarrow,
      'side-collapsed': workspaceOpen && !panelOpen && !isNarrow
    }"
  >
    <aside class="shell-rail" :inert="(isNarrow && !railOpen) || (!isNarrow && railCollapsed)">
      <LibraryRail
        v-model:search="searchQuery"
        :open="railOpen"
        :user="currentUser"
        :items="visibleList"
        :total-count="list.length"
        :active-id="workspaceOpen ? sidebar.mediaId : null"
        :active-tasks="activeTasks"
        :deleting-id="deletingId"
        :list-loading="listLoading"
        :list-error="listError"
        :uploading="upload.uploading"
        :upload-percent="upload.progress.percent"
        @new="goHome"
        @select="selectItem"
        @delete="deleteItem"
        @login="openAuth()"
        @logout="logout"
        @reload="fetchList({ notify: true })"
        @collapse="railCollapsed = true"
        @close="railOpen = false"
      />
    </aside>
    <div v-if="railOpen" class="rail-backdrop" @click="railOpen = false"></div>

    <!-- 桌面端侧栏折叠时的左上角展开按钮（与 Claude.ai 一致） -->
    <button
      v-if="railCollapsed && !isNarrow && !workspaceOpen"
      class="btn btn-quiet rail-expand-float"
      type="button"
      aria-label="展开侧边栏"
      title="展开侧边栏"
      @click="railCollapsed = false"
    >
      <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><rect x="3" y="4" width="18" height="16" rx="3"/><path d="M9 4v16"/></svg>
    </button>

    <header class="mobile-bar">
      <button class="btn btn-quiet icon-btn" type="button" aria-label="打开视频库" @click="railOpen = true">
        <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round"><path d="M4 7h16M4 12h16M4 17h11"/></svg>
      </button>
      <a class="mobile-brand" href="./" @click.prevent="goHome">
        <BrandMark :size="20" />
        <span translate="no">FOliO</span>
      </a>
      <span v-if="systemStatus" class="mobile-status num" role="status">{{ systemStatus }}</span>
    </header>

    <main class="shell-main">
      <UploadPanel v-if="!workspaceOpen" :upload="upload" :user="currentUser" @login="openAuth()" />
      <AgentThread
        v-else
        ref="threadRef"
        :ws="ws"
        :item="activeItem"
        :rail-collapsed="railCollapsed && !isNarrow"
        :panel-open="panelOpen"
        @expand-rail="railCollapsed = false"
        @toggle-panel="panelOpen = !panelOpen"
        @transcribe="activeItem && ws.transcribe(activeItem.id)"
        @download-audio="activeItem && downloadAudio(activeItem)"
        @copy="copyResult"
        @export="downloadResult"
        @back="activeItem && openWorkspace(activeItem)"
        @seek="handleSeek"
      />
    </main>

    <aside
      v-if="workspaceOpen"
      class="shell-side"
      :inert="!isNarrow && !panelOpen"
      aria-label="原视频与证据溯源面板"
    >
      <AgentPanel
        ref="panelRef"
        :ws="ws"
        :demo-mode="DEMO_MODE"
        :notify="showMsg"
        @close="panelOpen = false"
      />
    </aside>

    <AuthDialog :open="showAuth" :hint="authHint" @close="closeAuth" @authenticated="handleAuthenticated" />

    <transition name="toast">
      <div
        v-if="message"
        class="toast"
        :class="{ error: messageIsError }"
        :role="messageIsError ? 'alert' : 'status'"
        :aria-live="messageIsError ? 'assertive' : 'polite'"
      >
        <span>{{ message }}</span>
        <button v-if="messageIsError" class="toast-close" type="button" aria-label="关闭提示" @click="dismissMessage">
          <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round"><path d="M6 6l12 12M18 6L6 18"/></svg>
        </button>
      </div>
    </transition>
  </div>
</template>

<script setup>
import { computed, nextTick, onMounted, onUnmounted, reactive, ref, watch } from 'vue'
import { apiRequest, captureAuthSession, clearAuthToken, hasAuthToken, setAuthToken } from './api'
import { DEMO_ITEM, DEMO_LIBRARY } from './demoData'
import { createTaskStreams } from './taskEvents'
import { useAnalysisWorkspace } from './useAnalysisWorkspace'
import { useMediaUpload } from './useMediaUpload'
import AgentPanel from './components/AgentPanel.vue'
import AgentThread from './components/AgentThread.vue'
import AuthDialog from './components/AuthDialog.vue'
import BrandMark from './components/BrandMark.vue'
import LibraryRail from './components/LibraryRail.vue'
import UploadPanel from './components/UploadPanel.vue'

const DEMO_MODE = new URLSearchParams(window.location.search).has('demo')
const MESSAGE_TIMEOUT_MS = 4000
const NARROW_QUERY = window.matchMedia('(max-width: 1279px)')

const message = ref('')
const messageIsError = ref(false)
const list = ref([])
const listLoading = ref(false)
const listError = ref('')
const searchQuery = ref('')
const deletingId = ref(null)
const isOffline = ref(typeof navigator !== 'undefined' && navigator.onLine === false)
const activeTasks = ref([])
const currentUser = ref(null)
const showAuth = ref(false)
const authHint = ref('')
const railOpen = ref(false)
const railCollapsed = ref(false)
const panelOpen = ref(true)
const isNarrow = ref(NARROW_QUERY.matches)
const threadRef = ref(null)
const panelRef = ref(null)
let listRequestVersion = 0
let messageTimer = null

const taskStreams = createTaskStreams({
  onActiveChange: tasks => { activeTasks.value = tasks }
})

const visibleList = computed(() => {
  const query = searchQuery.value.trim().toLocaleLowerCase()
  if (!query) return list.value
  return list.value.filter(item => item.filename?.toLocaleLowerCase().includes(query))
})

// --- 提示消息 ---

const showMsg = (text, isError = false) => {
  clearTimeout(messageTimer)
  messageTimer = null
  message.value = text
  messageIsError.value = isError
  if (isError) return
  messageTimer = setTimeout(() => {
    if (message.value !== text) return
    message.value = ''
  }, MESSAGE_TIMEOUT_MS)
}

const dismissMessage = () => {
  clearTimeout(messageTimer)
  messageTimer = null
  message.value = ''
  messageIsError.value = false
}

// --- 视频库 ---

const fetchList = async ({ notify = false } = {}) => {
  const requestVersion = ++listRequestVersion
  const isCurrentSession = captureAuthSession()
  const isCurrentRequest = () => requestVersion === listRequestVersion && isCurrentSession()
  if (DEMO_MODE) return list.value
  if (!currentUser.value) {
    list.value = []
    return list.value
  }
  listLoading.value = true
  listError.value = ''
  try {
    const res = await apiRequest(`/media/list?_t=${Date.now()}`)
    if (res.status === 401) return null
    if (!res.ok) throw new Error('加载视频列表失败')
    const media = await res.json()
    if (!isCurrentRequest()) return null
    list.value = media
  } catch (error) {
    if (!isCurrentRequest()) return null
    console.error(error)
    listError.value = '视频库加载失败，请稍后重试'
    if (notify) showMsg('视频库加载失败，请稍后刷新', true)
    return null
  } finally {
    if (isCurrentRequest()) listLoading.value = false
  }
  return list.value
}

// --- 工作区 ---

const workspace = useAnalysisWorkspace({
  demoMode: DEMO_MODE,
  taskStreams,
  showMessage: showMsg,
  refreshMediaList: fetchList,
  findMediaItem: id => list.value.find(item => item.id === id),
  onAnswerAppended: () => threadRef.value?.scrollToLatest()
})
const ws = reactive(workspace)
const { sidebar } = workspace

const workspaceOpen = computed(() => sidebar.value.visible)
const activeItem = computed(() => list.value.find(item => item.id === sidebar.value.mediaId) || null)

const syncUrl = mediaId => {
  const url = new URL(window.location.href)
  if (mediaId) url.searchParams.set('v', String(mediaId))
  else url.searchParams.delete('v')
  window.history.replaceState(null, '', url)
}

const openWorkspace = item => {
  panelOpen.value = true
  workspace.openAgent(item)
  syncUrl(item.id)
}

const handleSeek = async seconds => {
  if (!panelOpen.value) {
    panelOpen.value = true
    await nextTick()
  }
  panelRef.value?.seek(seconds)
}

const selectItem = item => {
  railOpen.value = false
  if (item.status !== 'COMPLETED') {
    showMsg(item.status === 'FAILED'
      ? '这个视频处理失败了，可以删除后重新上传'
      : '这个视频还在处理，完成后就能开始分析')
    return
  }
  if (workspaceOpen.value && sidebar.value.mediaId === item.id && sidebar.value.type === 'ai') return
  openWorkspace(item)
}

const goHome = () => {
  railOpen.value = false
  if (workspaceOpen.value) workspace.closeSidebar()
  syncUrl(null)
}

// --- 上传 ---

const openAuth = (hint = '') => {
  authHint.value = hint
  showAuth.value = true
}

const upload = reactive(useMediaUpload({
  demoMode: DEMO_MODE,
  currentUser,
  showMessage: showMsg,
  requireLogin: openAuth,
  refreshMediaList: fetchList,
  onUploaded: media => openWorkspace(media)
}))

// --- 结果导出 ---

const copyToClipboard = async text => {
  try {
    await navigator.clipboard.writeText(text)
    return true
  } catch {
    // 降级复制
  }
  try {
    const scratch = document.createElement('textarea')
    scratch.value = text
    scratch.setAttribute('readonly', '')
    scratch.style.position = 'fixed'
    scratch.style.top = '0'
    scratch.style.opacity = '0'
    document.body.appendChild(scratch)
    scratch.select()
    const copied = document.execCommand('copy')
    document.body.removeChild(scratch)
    return copied
  } catch {
    return false
  }
}

const copyResult = async () => {
  const content = sidebar.value.content
  if (!content) {
    showMsg('还没有可复制的内容', true)
    return
  }
  const label = sidebar.value.type === 'ai' ? '分析结果' : '文字稿'
  if (await copyToClipboard(content)) showMsg(`${label}已复制`)
  else showMsg('复制失败，请手动选中内容后复制', true)
}

const resultFileBaseName = () => {
  const raw = activeItem.value?.filename || ''
  const cleaned = raw.replace(/\.[^/.]+$/, '').replace(/[\\/:*?"<>|]/g, '_').trim()
  return cleaned || (sidebar.value.type === 'ai' ? 'analysis' : 'transcript')
}

const saveBlob = (blob, filename) => {
  const url = URL.createObjectURL(blob)
  const link = document.createElement('a')
  link.href = url
  link.download = filename
  document.body.appendChild(link)
  link.click()
  document.body.removeChild(link)
  setTimeout(() => URL.revokeObjectURL(url), 0)
}

const downloadResult = () => {
  const content = sidebar.value.content
  if (!content) {
    showMsg('还没有可导出的内容', true)
    return
  }
  const isMarkdown = sidebar.value.type === 'ai'
  const filename = `${resultFileBaseName()}.${isMarkdown ? 'md' : 'txt'}`
  saveBlob(new Blob([content], {
    type: isMarkdown ? 'text/markdown;charset=utf-8' : 'text/plain;charset=utf-8'
  }), filename)
  showMsg(`已导出 ${filename}`)
}

const downloadAudio = async item => {
  if (DEMO_MODE) {
    showMsg(`演示模式：${item.filename} 的音频已准备`)
    return
  }
  const fileName = `${(item.filename || 'audio').replace(/\.[^/.]+$/, '')}.mp3`
  try {
    showMsg('正在转码音频，完成后自动下载…')
    const res = await apiRequest(`/analysis/download?id=${item.id}`)
    if (!res.ok) throw new Error((await res.text()) || '请稍后重试')
    saveBlob(await res.blob(), fileName)
    showMsg('音频已下载')
  } catch (error) {
    showMsg(`音频下载失败：${error?.message || '请稍后重试'}`, true)
  }
}

const deleteItem = async item => {
  if (DEMO_MODE) {
    list.value = list.value.filter(entry => entry.id !== item.id)
    workspace.discardMediaWorkspace(item.id)
    if (!workspaceOpen.value) syncUrl(null)
    showMsg('演示视频已移除')
    return
  }
  if (deletingId.value) return
  deletingId.value = item.id
  const isCurrentSession = captureAuthSession()
  try {
    const res = await apiRequest(`/media/delete?id=${item.id}`, { method: 'DELETE' })
    const text = await res.text()
    if (!isCurrentSession()) return
    if (!res.ok) {
      showMsg(text || '删除失败，请稍后重试', true)
      return
    }
    listRequestVersion += 1
    listLoading.value = false
    list.value = list.value.filter(entry => entry.id !== item.id)
    workspace.discardMediaWorkspace(item.id)
    if (!workspaceOpen.value) syncUrl(null)
    showMsg(`已删除 ${item.filename}`)
  } catch {
    if (isCurrentSession()) showMsg('删除请求失败，请检查网络后重试', true)
  } finally {
    if (isCurrentSession()) deletingId.value = null
  }
}

// --- 会话 ---

const closeAuth = () => {
  showAuth.value = false
  authHint.value = ''
}

const handleAuthenticated = data => {
  setAuthToken(data.token)
  currentUser.value = data.userInfo
  localStorage.setItem('user', JSON.stringify(data.userInfo))
  closeAuth()
  showMsg(`欢迎回来，${data.userInfo.nickname}`)
  fetchList({ notify: true })
}

const resetSessionState = () => {
  listRequestVersion += 1
  deletingId.value = null
  listLoading.value = false
  listError.value = ''
  upload.reset()
  taskStreams.stopAll()
  workspace.resetWorkspace()
  currentUser.value = null
  list.value = []
  searchQuery.value = ''
  syncUrl(null)
  localStorage.removeItem('user')
}

const logout = () => {
  if (hasAuthToken()) apiRequest('/user/logout', { method: 'POST' }).catch(() => {})
  resetSessionState()
  clearAuthToken()
  showMsg('已退出登录')
}

const handleAuthExpired = () => {
  resetSessionState()
  showMsg('登录状态已失效，请重新登录', true)
  openAuth()
}

// --- 全局状态 ---

const systemStatus = computed(() => {
  if (isOffline.value) return '网络已断开'
  if (upload.uploading) return upload.progress.percent === null ? '上传中…' : `上传 ${upload.progress.percent}%`
  if (activeTasks.value.length) return `后台任务 ${activeTasks.value.length}`
  return ''
})

const handleKeydown = event => {
  if (event.key !== 'Escape') return
  if (showAuth.value) closeAuth()
  else if (railOpen.value) railOpen.value = false
}

const handleOnline = () => {
  isOffline.value = false
  showMsg('网络已恢复，正在同步最新状态')
  if (currentUser.value) fetchList()
}

const handleOffline = () => {
  isOffline.value = true
  showMsg('网络已断开：上传会自动重试，后台任务会在恢复后继续', true)
}

const handleBeforeUnload = event => {
  if (!upload.uploading) return
  event.preventDefault()
  event.returnValue = ''
}

const handleNarrowChange = event => {
  isNarrow.value = event.matches
  if (!event.matches) railOpen.value = false
}

watch(railOpen, open => document.body.classList.toggle('overlay-open', open))

onMounted(async () => {
  window.addEventListener('auth-expired', handleAuthExpired)
  window.addEventListener('keydown', handleKeydown)
  window.addEventListener('online', handleOnline)
  window.addEventListener('offline', handleOffline)
  window.addEventListener('beforeunload', handleBeforeUnload)
  NARROW_QUERY.addEventListener('change', handleNarrowChange)
  if (DEMO_MODE) {
    currentUser.value = { id: 1, nickname: '林疏影' }
    list.value = [...DEMO_LIBRARY]
    workspace.openAgent(DEMO_ITEM)
    workspace.showDemoResult()
    return
  }
  const savedUser = localStorage.getItem('user')
  if (savedUser && hasAuthToken()) {
    try {
      currentUser.value = JSON.parse(savedUser)
    } catch {
      // 损坏的本地缓存按未登录处理
    }
  }
  const media = await fetchList({ notify: Boolean(currentUser.value) })
  const deepLinkId = new URLSearchParams(window.location.search).get('v')
  const target = deepLinkId && media?.find(item => String(item.id) === deepLinkId)
  if (target?.status === 'COMPLETED') openWorkspace(target)
  else if (deepLinkId) syncUrl(null)
})

onUnmounted(() => {
  listRequestVersion += 1
  upload.reset()
  workspace.resetWorkspace()
  window.removeEventListener('auth-expired', handleAuthExpired)
  window.removeEventListener('keydown', handleKeydown)
  window.removeEventListener('online', handleOnline)
  window.removeEventListener('offline', handleOffline)
  window.removeEventListener('beforeunload', handleBeforeUnload)
  NARROW_QUERY.removeEventListener('change', handleNarrowChange)
  clearTimeout(messageTimer)
  document.body.classList.remove('overlay-open')
  taskStreams.stopAll()
})
</script>

<style scoped>
.shell {
  display: grid;
  grid-template-columns: 264px minmax(0, 1fr) 396px;
  grid-template-areas: "rail main side";
  min-height: 100dvh;
}
.shell.is-home {
  grid-template-columns: 264px minmax(0, 1fr);
  grid-template-areas: "rail main";
}
.shell.rail-collapsed {
  grid-template-columns: 0 minmax(0, 1fr) 396px;
}
.shell.is-home.rail-collapsed {
  grid-template-columns: 0 minmax(0, 1fr);
}
.shell.side-collapsed {
  grid-template-columns: 264px minmax(0, 1fr) 0;
}
.shell.rail-collapsed.side-collapsed {
  grid-template-columns: 0 minmax(0, 1fr) 0;
}

.shell-rail {
  grid-area: rail;
  position: sticky;
  top: 0;
  height: 100dvh;
  overflow: hidden;
  background: var(--rail-bg);
  border-right: 1px solid var(--line);
}
.shell.rail-collapsed .shell-rail {
  border-right: 0;
}

.shell-main {
  grid-area: main;
  min-width: 0;
}

.shell-side {
  grid-area: side;
  position: sticky;
  top: 0;
  height: 100dvh;
  overflow-y: auto;
  overflow-x: hidden;
  background: var(--surface);
  border-left: 1px solid var(--line);
}
.shell.side-collapsed .shell-side {
  border-left: 0;
}

.rail-expand-float {
  position: fixed;
  top: 14px;
  left: 14px;
  z-index: 20;
  width: 36px;
  min-height: 36px;
  padding: 0;
  border-radius: 10px;
}

.mobile-bar { display: none; }
.rail-backdrop { display: none; }

.toast {
  position: fixed;
  left: 50%;
  bottom: 24px;
  z-index: 60;
  display: flex;
  align-items: center;
  gap: 10px;
  max-width: min(540px, calc(100vw - 32px));
  padding: 10px 14px 10px 16px;
  border-radius: var(--radius-m);
  background: var(--charcoal);
  color: var(--surface);
  font-size: 13.5px;
  line-height: 1.5;
  box-shadow: var(--shadow-pop);
  transform: translateX(-50%);
}
.toast.error { background: var(--danger); }
.toast-close {
  width: 26px;
  height: 26px;
  flex: none;
  display: grid;
  place-items: center;
  border: 0;
  border-radius: 8px;
  background: rgb(255 255 255 / 16%);
  color: var(--surface);
}
.toast-enter-active { transition: transform 200ms var(--ease-out), opacity 200ms var(--ease-out); }
.toast-leave-active { transition: transform 140ms var(--ease-out), opacity 140ms var(--ease-out); }
.toast-enter-from, .toast-leave-to { opacity: 0; transform: translate(-50%, 8px); }

/* 1280px 以下：视频库收进抽屉，对话与 Artifacts 侧板并排 */
@media (max-width: 1279px) {
  .shell,
  .shell.rail-collapsed,
  .shell.side-collapsed,
  .shell.rail-collapsed.side-collapsed {
    grid-template-columns: minmax(0, 1fr) 348px;
    grid-template-rows: auto 1fr;
    grid-template-areas: "bar bar" "main side";
  }
  .shell.is-home,
  .shell.is-home.rail-collapsed {
    grid-template-columns: minmax(0, 1fr);
    grid-template-rows: auto 1fr;
    grid-template-areas: "bar" "main";
  }
  .shell-side {
    top: 54px;
    height: calc(100dvh - 54px);
    border-left: 1px solid var(--line);
  }
  .shell-rail {
    position: fixed;
    inset: 0 auto 0 0;
    z-index: 40;
    width: min(300px, 86vw);
    height: 100dvh;
    background: var(--rail-bg);
    box-shadow: var(--shadow-pop);
    transform: translateX(-104%);
    transition: transform 240ms var(--ease-drawer);
    overscroll-behavior: contain;
  }
  .shell.rail-open .shell-rail { transform: translateX(0); }
  .rail-backdrop {
    display: block;
    position: fixed;
    inset: 0;
    z-index: 30;
    background: rgb(20 20 19 / 28%);
  }
  .mobile-bar {
    grid-area: bar;
    position: sticky;
    top: 0;
    z-index: 20;
    display: flex;
    align-items: center;
    gap: 10px;
    height: 54px;
    padding: 0 14px;
    background: rgb(245 244 237 / 92%);
    border-bottom: 1px solid var(--line);
    backdrop-filter: blur(10px);
  }
  .mobile-bar .icon-btn { width: 40px; min-height: 40px; padding: 0; }
  .mobile-brand {
    display: inline-flex;
    align-items: center;
    gap: 8px;
    color: var(--ink);
    font-family: var(--font-serif);
    font-size: 18px;
    font-weight: 500;
    text-decoration: none;
  }
  .mobile-status { margin-left: auto; color: var(--ink-3); font-size: 12px; }
}

/* 860px 以下：单列，原视频置顶，对话居中，其余面板排在下方 */
@media (max-width: 860px) {
  .shell,
  .shell.is-home,
  .shell.rail-collapsed,
  .shell.side-collapsed {
    display: flex;
    flex-direction: column;
  }
  .mobile-bar { order: 0; }
  .shell-side {
    display: contents;
    border-left: 0;
  }
  .shell-main,
  .shell.is-home .shell-main {
    order: 2;
  }
}
</style>

<style>
@media (max-width: 1279px) {
  body.overlay-open { overflow: hidden; }
}
</style>
