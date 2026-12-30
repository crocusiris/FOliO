<template>
  <div class="app" :class="{ editing: workspaceOpen }">
    <header class="bar" :inert="showAuth">
      <button class="brand" type="button" aria-label="FOliO 视频库" @click="goHome">
        <BrandMark :size="26" /><span translate="no">FOliO</span>
      </button>
      <span class="divider"></span>
      <button class="library-link" type="button" :disabled="!workspaceOpen" aria-label="返回视频库" @click="goHome">
        <svg class="library-icon" viewBox="0 0 24 24"><path d="M3 4v16m5-16v16m4-16 6 16"/></svg>
        <svg class="back-icon" viewBox="0 0 24 24"><path d="M15 5l-7 7 7 7"/></svg>
        <span>视频库</span>
      </button>
      <template v-if="workspaceOpen">
        <svg class="chevron" viewBox="0 0 24 24"><path d="m9 5 7 7-7 7"/></svg>
        <h1 :title="activeItem.filename">{{ title }}</h1>
      </template>
      <div class="actions">
        <span v-if="systemStatus" class="status" role="status">{{ systemStatus }}</span>
        <a v-if="!workspaceOpen && !DEMO_MODE" class="demo-link" href="?demo">
          <svg viewBox="0 0 24 24"><path d="M6 4l13 8-13 8z"/></svg>打开演示
        </a>
        <a v-if="!workspaceOpen && DEMO_MODE" class="demo-link" href="./">退出演示</a>
        <button v-if="workspaceOpen && support !== null" type="button" class="support" title="查看核验与计划" @click="threadRef?.openDetails()">
          <svg viewBox="0 0 24 24"><path d="m12 3 8 3v5c0 5-4 8-8 10-4-2-8-5-8-10V6zM8.5 12l2.5 2.5 4.5-5"/></svg>
          证据支持率 {{ support }}%
        </button>
        <button v-if="workspaceOpen && sidebar.type === 'ai'" type="button" class="transcript-link"
          :disabled="sidebar.followUpLoading || sidebar.rerunLoading" @click="transcribe">
          <svg viewBox="0 0 24 24" aria-hidden="true"><rect x="4" y="2.5" width="16" height="19" rx="2"/><path d="M8 8h8M8 12h8M8 16h4"/></svg>
          文字稿
        </button>
        <details v-if="workspaceOpen && canExport && segments.length" ref="exportMenu" class="menu"
          @keydown.esc="closeMenu(exportMenu, true)" @focusout="onMenuBlur">
          <summary class="btn btn-primary export" aria-label="导出文字稿" title="导出文字稿">
            <svg viewBox="0 0 24 24"><path d="M12 3v12m-5-5 5 5 5-5M4 15v5h16v-5"/></svg>
            <span>导出文字稿</span>
            <svg class="export-arrow" viewBox="0 0 24 24"><path d="m6 9 6 6 6-6"/></svg>
          </summary>
          <div class="options" @click="closeMenu(exportMenu, true)">
            <button type="button" @click="downloadResult()">TXT 文本</button>
            <button type="button" @click="downloadResult('srt')">SRT 字幕</button>
            <button type="button" @click="downloadResult('vtt')">WebVTT 字幕</button>
          </div>
        </details>
        <button v-else-if="workspaceOpen && canExport" type="button" class="btn btn-primary export" :aria-label="exportLabel" :title="exportLabel" @click="downloadResult()">
          <svg viewBox="0 0 24 24"><path d="M12 3v12m-5-5 5 5 5-5M4 15v5h16v-5"/></svg>
          <span>{{ exportLabel }}</span>
        </button>
        <button v-if="!currentUser" class="btn btn-primary" type="button" @click="openAuth()">登录</button>
        <details v-else ref="menu" class="menu" @keydown.esc="closeMenu(menu, true)" @focusout="onMenuBlur">
          <summary aria-label="更多操作" title="更多操作">
            <span class="avatar">{{ currentUser.nickname?.slice(0, 1) || '我' }}</span>
            <svg viewBox="0 0 24 24"><path d="m6 9 6 6 6-6"/></svg>
          </summary>
          <div class="options" @click="closeMenu(menu)">
            <p>{{ currentUser.nickname }}{{ DEMO_MODE ? ' · 演示模式' : '' }}</p>
            <template v-if="workspaceOpen">
              <button v-if="sidebar.type === 'text'" type="button" @click="returnToAnalysis">返回分析</button>
              <button v-if="!DEMO_MODE" type="button" @click="downloadAudio(activeItem)">下载音频</button>
              <button v-if="canExport" type="button" @click="copyResult">复制全文</button>
              <button type="button" @click="goHome">返回视频库</button>
            </template>
            <a v-if="DEMO_MODE" href="./">退出演示</a>
            <button v-else type="button" @click="logout">退出登录</button>
          </div>
        </details>
      </div>
    </header>

    <main v-if="!workspaceOpen" class="library-screen" :inert="showAuth">
      <UploadPanel :upload="upload" :user="currentUser" @login="openAuth" />
      <LibraryRail
        v-model:search="searchQuery"
        :user="currentUser" :items="visibleList" :total-count="list.length"
        :active-tasks="activeTasks" :deleting-id="deletingId"
        :list-loading="listLoading" :list-error="listError"
        @select="selectItem" @delete="deleteItem" @login="openAuth()"
        @reload="fetchList({ notify: true })"
      />
    </main>
    <main v-else :key="sidebar.mediaId" class="studio" :inert="showAuth">
      <TimelinePlayer
        ref="playerRef"
        v-model:time="time" v-model:duration="duration"
        :item="activeItem" :state="sidebar" :demo="DEMO_MODE" :clips="clips"
        :segments="segments" :caption="segments[activeSpeech]?.text"
        @notify="showMsg" @error="ws.handlePlaybackError()" @retry="ws.retryPlayback()"
      />
      <AgentThread
        ref="threadRef" :ws="ws" :item="activeItem"
        :clips="clips" :active-seconds="currentClip(clips, time)"
        :segments="segments" :active-speech="activeSpeech"
        @copy="copyResult" @back="returnToAnalysis" @seek="handleSeek"
      />
      <PlaybackTimeline
        :time="time" :duration="duration" :clips="clips" :segments="segments"
        :wave="playbackReport?.timeline?.waveform"
        :chapters="DEMO_MODE ? demoLesson(sidebar.mediaId).chapters : undefined"
        @seek="handleSeek"
      />
    </main>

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
import { computed, onMounted, onUnmounted, reactive, ref } from 'vue'
import { apiRequest, captureAuthSession, clearAuthToken, hasAuthToken, setAuthToken } from './api'
import { DEMO_ITEM, DEMO_LIBRARY, demoLesson } from './demoData'
import { createTaskStreams } from './taskEvents'
import { useAnalysisWorkspace } from './useAnalysisWorkspace'
import { useMediaUpload } from './useMediaUpload'
import TimelinePlayer from './components/TimelinePlayer.vue'
import PlaybackTimeline from './components/PlaybackTimeline.vue'
import { currentClip, timelineClips } from './timeline.js'
import { formatSubtitles, normalizeSegments } from './subtitles.js'
import { speechLookup } from './transcript.js'
import AgentThread from './components/AgentThread.vue'
import AuthDialog from './components/AuthDialog.vue'
import BrandMark from './components/BrandMark.vue'
import LibraryRail from './components/LibraryRail.vue'
import UploadPanel from './components/UploadPanel.vue'

const DEMO_MODE = new URLSearchParams(window.location.search).has('demo')
const MESSAGE_TIMEOUT_MS = 4000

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
const menu = ref(null)
const exportMenu = ref(null)
const playerRef = ref(null)
const time = ref(0)
const duration = ref(0)
const openedItem = ref(null)
const threadRef = ref(null)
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
const { sidebar, playbackReport } = workspace

const workspaceOpen = computed(() => sidebar.value.visible)
const activeItem = computed(() => list.value.find(item => item.id === sidebar.value.mediaId) || openedItem.value)
const title = computed(() => activeItem.value?.filename?.replace(/\.[a-z0-9]{2,5}$/i, '') || '视频')
const reportReady = computed(() => sidebar.value.type === 'ai' && sidebar.value.mode === 'result' && !sidebar.value.loading)
const clips = computed(() => timelineClips(
  playbackReport.value?.timeline?.evidence, playbackReport.value?.content
))
const readingText = computed(() => sidebar.value.type === 'text' && !sidebar.value.loading)
const segments = computed(() => readingText.value ? normalizeSegments(sidebar.value.transcript.segments, duration.value) : [])
const findSpeech = computed(() => speechLookup(segments.value))
const activeSpeech = computed(() => findSpeech.value(time.value))
const canExport = computed(() => (reportReady.value || readingText.value) && Boolean(sidebar.value.content))
const exportLabel = computed(() => sidebar.value.type === 'text' ? '导出文本' : '导出笔记')
const support = computed(() => {
  const ratio = sidebar.value.evaluation?.evidenceSupportRate
  return reportReady.value && Number.isFinite(ratio) ? Math.round(ratio * 100) : null
})

const closeMenu = (element, focus = false) => {
  if (!element) return
  element.open = false
  if (focus) element.querySelector('summary').focus()
}
const onMenuBlur = event => {
  if (event.relatedTarget && !event.currentTarget.contains(event.relatedTarget)) closeMenu(event.currentTarget)
}
const onOutsideClick = event => {
  for (const element of [menu.value, exportMenu.value]) {
    if (element?.open && !element.contains(event.target)) closeMenu(element)
  }
}

const syncUrl = mediaId => {
  const url = new URL(window.location.href)
  if (mediaId) url.searchParams.set('v', String(mediaId))
  else url.searchParams.delete('v')
  window.history.replaceState(null, '', url)
}

const openWorkspace = item => {
  openedItem.value = item
  duration.value = DEMO_MODE ? item.durationSeconds : 0
  time.value = DEMO_MODE ? 128 : 0
  workspace.openAgent(item)
  syncUrl(item.id)
}

const handleSeek = (seconds, autoplay = true) => playerRef.value?.seek(seconds, autoplay)

const transcribe = () => workspace.transcribe(activeItem.value.id)

const returnToAnalysis = () => workspace.returnToAnalysis(activeItem.value)

const selectItem = item => {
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
  if (workspaceOpen.value) workspace.closeSidebar()
  openedItem.value = null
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

const downloadResult = (format = sidebar.value.type === 'ai' ? 'md' : 'txt') => {
  const content = format === 'srt' || format === 'vtt'
    ? formatSubtitles(segments.value, format) : sidebar.value.content
  if (!content) {
    showMsg('还没有可导出的内容', true)
    return
  }
  const types = { md: 'text/markdown', txt: 'text/plain', srt: 'application/x-subrip', vtt: 'text/vtt' }
  const filename = `${resultFileBaseName()}.${format}`
  saveBlob(new Blob([content], { type: types[format] + ';charset=utf-8' }), filename)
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
  openedItem.value = null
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

onMounted(async () => {
  window.addEventListener('auth-expired', handleAuthExpired)
  window.addEventListener('keydown', handleKeydown)
  window.addEventListener('online', handleOnline)
  window.addEventListener('offline', handleOffline)
  window.addEventListener('beforeunload', handleBeforeUnload)
  document.addEventListener('pointerdown', onOutsideClick)
  if (DEMO_MODE) {
    currentUser.value = { id: 1, nickname: '林疏影' }
    list.value = [...DEMO_LIBRARY]
    const requested = new URLSearchParams(window.location.search).get('v')
    const target = list.value.find(item => String(item.id) === requested && item.status === 'COMPLETED')
    openWorkspace(target || DEMO_ITEM)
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
  document.removeEventListener('pointerdown', onOutsideClick)
  clearTimeout(messageTimer)
  taskStreams.stopAll()
})
</script>

<style scoped>
.editing { height: 100dvh; display: grid; grid-template-rows: auto minmax(0, 1fr); }
.bar, .brand, .library-link, .actions, .demo-link, .transcript-link, .support, summary { display: flex; align-items: center; }
.bar {
  height: 56px;
  position: relative;
  z-index: 5;
  gap: 16px;
  background: var(--surface);
  border-bottom: 1px solid var(--line);
  padding: 0 22px;
  color: var(--ink-3);
}
.bar svg:not(.brand-mark), .toast svg {
  width: 18px;
  height: 18px;
  flex: none;
  fill: none;
  stroke: currentColor;
  stroke-width: 1.8;
  stroke-linejoin: round;
  stroke-linecap: round;
}
.brand { gap: 6px; font: 700 24px/1.25 'Trebuchet MS', var(--font-sans); letter-spacing: -1px; color: var(--ink); }
.divider { height: 21px; width: 1px; background: var(--line-strong); }
.library-link, .demo-link, .transcript-link, .support { gap: 6px; white-space: nowrap; height: 38px; }
.library-link:disabled { opacity: 1; color: var(--brand); cursor: default; }
.back-icon { display: none; }
.bar h1 { font-size: 15px; color: var(--ink); font-weight: 500; white-space: nowrap; text-overflow: ellipsis; overflow: hidden; min-width: 0; }
.actions { margin-left: auto; flex: none; gap: 18px; }
.support, .demo-link { color: var(--ink-3); font-size: 13px; text-decoration: none; }
.transcript-link { color: var(--ink-2); font-size: 14px; }
.bar .export-arrow { width: 14px; }
summary.export { height: 36px; }
.support svg, .library-link:hover, .support:hover, .demo-link:hover, .transcript-link:hover { color: var(--brand); }
.status { color: var(--ink-3); font-size: 13px; }
.menu { position: relative; }
summary { cursor: pointer; list-style: none; gap: 4px; height: 40px; }
summary::-webkit-details-marker { display: none; }
.avatar { display: grid; place-items: center; background: #42454a; width: 31px; height: 31px; border-radius: 50%; font-size: 13px; color: white; }
.options {
  position: absolute;
  right: 0;
  top: calc(100% + 4px);
  padding: 6px;
  width: 180px;
  background: var(--surface-elevated);
  color: var(--ink-2);
  box-shadow: 0 12px 24px #0006;
  border: 1px solid var(--line-strong);
  border-radius: 9px;
}
.options p { padding: 7px 10px 10px; color: var(--ink-3); border-bottom: 1px solid var(--line-strong); overflow-wrap: anywhere; }
.options button, .options a { padding: 9px 10px; display: block; color: inherit; text-decoration: none; width: 100%; border-radius: 5px; text-align: left; }
.options button:hover, .options a:hover { background: var(--line); }
.library-screen { display: grid; gap: 36px; margin: 0 auto; width: min(1140px, 93%); padding: 34px 0 48px; }
.studio {
  display: grid;
  grid-template-columns: minmax(0,1fr) clamp(350px, 36vw, 510px);
  grid-template-rows: minmax(0, 1fr) auto;
  grid-template-areas: "player inspector" "timeline timeline";
  min-height: 0;
  min-width: 0;
}
.inspector { grid-area: inspector; }
.toast {
  position: fixed;
  z-index: 20;
  bottom: 22px;
  left: 50%;
  transform: translateX(-50%);
  max-width: calc(100% - 28px);
  width: max-content;
  padding: 11px 16px;
  border: 1px solid var(--line-strong);
  background: var(--surface-elevated);
  color: var(--ink);
  border-radius: 8px;
  box-shadow: 0 6px 22px #0005;
  overflow-wrap: anywhere;
  display: flex;
  align-items: center;
  gap: 12px;
}
.toast.error { color: var(--danger); }
.toast-close { display: grid; place-items: center; width: 28px; height: 28px; }
.toast-enter-active, .toast-leave-active { transition: opacity .16s; }
.toast-enter-from, .toast-leave-to { opacity: 0; }
@media (max-width: 1000px) {
  .support, .editing .status { display: none; }
  .actions, .bar { gap: 12px; }
}
@media (max-width: 780px) {
  .bar { padding: 0 14px; height: 52px; }
  .editing .brand, .editing .divider, .editing .library-link span, .editing .library-icon, .editing .chevron,
  .editing .export span, summary:not(.export) svg, .export-arrow { display: none; }
  .editing .back-icon { display: block; }
  .editing .library-link { width: 27px; flex: none; }
  .export { padding: 0; min-width: 36px; }
  .library-screen { gap: 26px; padding-top: 23px; width: calc(100% - 32px); }
  .studio {
    grid-template-columns: minmax(0, 1fr);
    grid-template-rows: auto auto minmax(220px, 1fr);
    grid-template-areas: "player" "timeline" "inspector";
  }
}
@media (max-width: 530px) {
  .bar .transcript-link svg { display: none; }
  .library-link:disabled, .divider, .status { display: none; }
  .brand { font-size: 22px; }
  .actions, .bar { gap: 9px; }
  .demo-link { font-size: 13px; }
}
</style>
