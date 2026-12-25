<template>
  <section class="home" aria-labelledby="home-title">
    <div class="home-inner">
      <!-- Claude.ai 标志性居中沙龙问候：陶土星芒 + 衬线 500 字重标题 -->
      <header class="greeting">
        <BrandMark :size="36" :spinning="upload.uploading" />
        <h1 id="home-title">{{ greetingTitle }}</h1>
        <p class="subtitle">
          拖入一节课程视频或粘贴链接，整理知识点、自测题与追问。每条结论都附带原片时间戳，点一下回到那一帧。
        </p>
      </header>

      <!-- Claude 风格一体式大圆角 Composer 导入卡：同时承接链接粘贴与文件拖放 -->
      <div
        class="composer-card"
        :class="{ 'is-dragover': isDragOver, 'is-busy': upload.uploading }"
        @dragenter.prevent="handleDragEnter"
        @dragover.prevent
        @dragleave.prevent="handleDragLeave"
        @drop.prevent="handleDrop"
      >
        <input
          id="file-input"
          ref="fileInput"
          type="file"
          accept=".mp4,.mov,.mkv,.avi,.webm,.m4v"
          hidden
          @change="handleFileChange"
        />

        <div v-if="upload.uploading" class="busy-state" role="status" aria-live="polite">
          <div class="busy-top">
            <strong>{{ upload.progress.label }}</strong>
            <span v-if="upload.progress.percent !== null" class="busy-pct num">{{ upload.progress.percent }}%</span>
          </div>
          <p class="busy-file" :title="upload.progress.filename">{{ upload.progress.filename }}</p>
          <div
            class="busy-bar"
            :class="{ indeterminate: upload.progress.percent === null }"
            role="progressbar"
            aria-label="视频上传进度"
            aria-valuemin="0"
            aria-valuemax="100"
            :aria-valuenow="upload.progress.percent ?? undefined"
          >
            <i :style="upload.progress.percent === null ? null : { transform: `scaleX(${upload.progress.percent / 100})` }"></i>
          </div>
          <div class="busy-foot">
            <div class="busy-notes">
              <p v-if="upload.progress.detail" class="busy-detail num">{{ upload.progress.detail }}</p>
              <p v-if="upload.progress.warning" class="busy-warning">{{ upload.progress.warning }}</p>
            </div>
            <button v-if="upload.canCancel" class="btn btn-ghost small" type="button" @click="upload.cancelUpload()">
              取消上传
            </button>
          </div>
        </div>

        <form v-else class="composer-form" @submit.prevent="upload.submitUrl()">
          <div v-if="isDragOver" class="drag-veil" aria-live="polite">
            <svg width="24" height="24" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M12 15V4M7.5 8.5 12 4l4.5 4.5"/><path d="M4 14v4a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2v-4"/></svg>
            <strong>松开即可上传本地视频</strong>
            <span>支持 MP4、MOV、MKV、WebM 与断点续传</span>
          </div>

          <label for="video-url" class="sr-only">粘贴视频链接</label>
          <input
            id="video-url"
            v-model="upload.videoUrl"
            class="composer-input"
            type="text"
            @paste="handlePaste"
            inputmode="url"
            autocomplete="off"
            spellcheck="false"
            placeholder="粘贴 B 站 / YouTube / 抖音链接或分享文案…"
          />

          <div class="composer-bar">
            <div class="bar-left">
              <button class="attach-btn" type="button" @click="pickFile">
                <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M12 15V4M7.5 8.5 12 4l4.5 4.5"/><path d="M4 14v4a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2v-4"/></svg>
                <span>选择本地视频</span>
              </button>
              <span class="format-note">MP4 / MOV / MKV / WebM · 支持断点续传</span>
            </div>

            <button
              class="send-btn"
              type="submit"
              :disabled="!upload.videoUrl.trim()"
              aria-label="导入视频链接"
              title="导入视频链接"
            >
              <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M12 19V5M6 11l6-6 6 6"/></svg>
            </button>
          </div>
        </form>
      </div>

      <!-- 断点续传恢复条 -->
      <div v-if="upload.resumableFile && !upload.uploading" class="resume" role="status">
        <span>{{ upload.resumeHint }}</span>
        <div class="resume-actions">
          <button class="btn btn-quiet small" type="button" @click="upload.discardResumableUpload()">重新开始</button>
          <button class="btn btn-ghost small" type="button" @click="upload.resumeUpload()">继续上传</button>
        </div>
      </div>

      <!-- Claude 式轻巧快捷胶囊（不与输入框内「选择本地视频」重复） -->
      <div class="quick-pills" aria-label="快捷入口">
        <a class="pill" href="?demo">
          <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><polygon points="6 4 20 12 6 20 6 4"/></svg>
          <span>看一份演示笔记</span>
        </a>
        <button v-if="!user" class="pill" type="button" @click="emit('login')">
          <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M15 3h4a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2h-4"/><polyline points="10 17 15 12 10 7"/><line x1="15" y1="12" x2="3" y2="12"/></svg>
          <span>登录同步视频库</span>
        </button>
      </div>
    </div>
  </section>
</template>

<script setup>
import { computed, ref } from 'vue'
import BrandMark from './BrandMark.vue'

const props = defineProps({
  upload: { type: Object, required: true },
  user: { type: Object, default: null }
})
const emit = defineEmits(['login'])

const fileInput = ref(null)
const isDragOver = ref(false)
let dragDepth = 0

const greetingTitle = computed(() => {
  const hour = new Date().getHours()
  const salutation = hour < 11 ? '上午好' : hour < 14 ? '中午好' : hour < 18 ? '下午好' : '晚上好'
  if (props.user?.nickname) return `${salutation}，${props.user.nickname}`
  return `${salutation}，把视频变成能回放的笔记`
})

const pickFile = () => fileInput.value?.click()

// 单行输入框会直接删除换行符，可能把下一行文案拼到 URL 末尾。
const handlePaste = event => {
  const text = event.clipboardData?.getData('text/plain')
  if (!text || !/[\r\n]/.test(text)) return
  event.preventDefault()
  props.upload.videoUrl = text.replace(/[\r\n]+/g, ' ').trim()
}

const handleDragEnter = () => {
  dragDepth += 1
  isDragOver.value = true
}
const handleDragLeave = () => {
  dragDepth = Math.max(0, dragDepth - 1)
  if (!dragDepth) isDragOver.value = false
}

const handleDrop = async event => {
  dragDepth = 0
  isDragOver.value = false
  const dropped = event.dataTransfer?.files
  if (!dropped?.length) return
  await props.upload.startUpload(dropped[0], dropped.length - 1)
}

const handleFileChange = async event => {
  const selected = event.target.files
  await props.upload.startUpload(selected?.[0], Math.max(0, (selected?.length || 0) - 1))
  event.target.value = ''
}
</script>

<style scoped>
.home {
  min-height: 100dvh;
  display: grid;
  place-items: center;
  padding: clamp(24px, 7vh, 72px) clamp(18px, 4vw, 40px) clamp(56px, 12vh, 120px);
}

.home-inner {
  width: min(680px, 100%);
  display: grid;
  gap: 24px;
}

.greeting {
  display: grid;
  justify-items: center;
  text-align: center;
  gap: 12px;
}
.greeting h1 {
  font-family: var(--font-serif);
  font-size: clamp(28px, 3.6vw, 38px);
  font-weight: 500;
  line-height: 1.24;
  letter-spacing: 0.01em;
  color: var(--ink);
  max-width: 22em;
}
.subtitle {
  max-width: 48ch;
  color: var(--ink-3);
  font-size: 14.5px;
  line-height: 1.7;
}

/* Claude.ai 风格一体式大圆角 Composer 卡片 */
.composer-card {
  position: relative;
  border-radius: var(--radius-xl);
  background: var(--surface-elevated);
  box-shadow: var(--shadow-composer);
  padding: 16px 16px 12px;
  transition: box-shadow 160ms var(--ease-out), background-color 160ms var(--ease-out);
}
.composer-card:focus-within {
  box-shadow: 0 0 0 1px var(--brand), 0 0 0 4px rgb(201 100 66 / 11%), 0 10px 28px rgb(20 20 19 / 5%);
}
.composer-card.is-dragover {
  background: #FCF6F2;
  box-shadow: 0 0 0 1.5px var(--brand), 0 12px 32px rgb(201 100 66 / 10%);
}

.composer-form {
  position: relative;
  display: grid;
  gap: 14px;
}

.composer-input {
  width: 100%;
  min-width: 0;
  min-height: 44px;
  padding: 4px 4px 6px;
  border: 0;
  outline: 0;
  background: transparent;
  font-size: 15.5px;
  line-height: 1.6;
  color: var(--ink);
}
.composer-input::placeholder { color: var(--ink-4); }

.composer-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding-top: 4px;
}
.bar-left {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
  min-width: 0;
}

.attach-btn {
  display: inline-flex;
  align-items: center;
  gap: 7px;
  min-height: 34px;
  padding: 0 12px;
  border: 0;
  border-radius: 9px;
  background: var(--surface);
  box-shadow: var(--ring-strong);
  color: var(--ink-2);
  font-size: 13px;
  font-weight: 500;
  transition: background-color 140ms var(--ease-out), box-shadow 140ms var(--ease-out), transform 140ms var(--ease-out);
}
.attach-btn:active { transform: scale(0.97); }
@media (hover: hover) and (pointer: fine) {
  .attach-btn:hover {
    background: var(--sand);
    box-shadow: 0 0 0 1px var(--ring-warm);
    color: var(--ink);
  }
}

.format-note {
  color: var(--ink-4);
  font-size: 12px;
}

.send-btn {
  width: 36px;
  height: 36px;
  flex: none;
  display: grid;
  place-items: center;
  border: 0;
  border-radius: 10px;
  background: var(--brand);
  color: var(--surface);
  transition: background-color 140ms var(--ease-out), transform 140ms var(--ease-out), opacity 140ms var(--ease-out);
}
.send-btn:active:not(:disabled) { transform: scale(0.95); }
.send-btn:disabled {
  background: var(--sand);
  color: var(--ink-4);
  opacity: 1;
}
@media (hover: hover) and (pointer: fine) {
  .send-btn:hover:not(:disabled) { background: var(--brand-hover); }
}

.drag-veil {
  position: absolute;
  inset: -4px;
  z-index: 2;
  display: grid;
  place-content: center;
  justify-items: center;
  gap: 4px;
  border-radius: 14px;
  background: rgb(252 246 242 / 96%);
  border: 1.5px dashed var(--brand);
  color: var(--brand-ink);
  text-align: center;
  pointer-events: none;
}
.drag-veil strong { font-size: 15px; font-weight: 500; }
.drag-veil span { font-size: 12.5px; color: var(--ink-3); }

/* 上传进度态 */
.busy-state { display: grid; gap: 10px; padding: 6px 4px; }
.busy-top { display: flex; justify-content: space-between; align-items: baseline; gap: 12px; }
.busy-top strong { font-size: 15px; font-weight: 500; color: var(--ink); }
.busy-pct { color: var(--brand); font-family: var(--font-mono); font-size: 19px; font-weight: 500; }
.busy-file { color: var(--ink-3); font-size: 13px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.busy-bar { height: 6px; border-radius: 999px; background: var(--sand); overflow: hidden; }
.busy-bar i {
  display: block;
  height: 100%;
  border-radius: 999px;
  background: var(--brand);
  transform-origin: left;
  transition: transform 240ms var(--ease-out);
}
.busy-bar.indeterminate i { width: 35%; animation: slide 1.4s var(--ease-out) infinite; }
.busy-foot { display: flex; align-items: center; justify-content: space-between; gap: 12px; flex-wrap: wrap; }
.busy-notes { display: grid; gap: 2px; }
.busy-detail { color: var(--ink-3); font-size: 12.5px; }
.busy-warning { color: var(--warn); font-size: 12.5px; }

.btn.small { min-height: 32px; padding: 0 12px; font-size: 12.5px; }

.resume {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding: 11px 14px;
  border-radius: var(--radius-m);
  background: var(--warn-soft);
  box-shadow: 0 0 0 1px rgb(160 94 20 / 15%);
  color: #6E4310;
  font-size: 13px;
}
.resume-actions { display: flex; gap: 6px; }

/* 快捷胶囊（与 Claude.ai 输入框下方一致） */
.quick-pills {
  display: flex;
  flex-wrap: wrap;
  justify-content: center;
  gap: 8px;
}
.pill {
  display: inline-flex;
  align-items: center;
  gap: 7px;
  min-height: 34px;
  padding: 0 14px;
  border: 0;
  border-radius: 999px;
  background: var(--surface);
  box-shadow: var(--ring-strong);
  color: var(--ink-2);
  font-size: 13px;
  font-weight: 500;
  text-decoration: none;
  transition: background-color 140ms var(--ease-out), box-shadow 140ms var(--ease-out), color 140ms var(--ease-out), transform 140ms var(--ease-out);
}
.pill:active { transform: scale(0.97); }
.pill svg { color: var(--ink-3); }
@media (hover: hover) and (pointer: fine) {
  .pill:hover {
    background: var(--surface-elevated);
    box-shadow: 0 0 0 1px var(--ring-warm);
    color: var(--ink);
  }
  .pill:hover svg { color: var(--brand); }
}

@keyframes slide { from { transform: translateX(-100%); } to { transform: translateX(300%); } }

@media (max-width: 1279px) {
  .home { min-height: calc(100dvh - 54px); }
}
@media (max-width: 680px) {
  .greeting { justify-items: start; text-align: left; }
  .quick-pills { justify-content: flex-start; }
  .composer-input { font-size: 14.5px; }
  .format-note { display: none; }
}
</style>
