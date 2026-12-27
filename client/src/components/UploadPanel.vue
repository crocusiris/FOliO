<template>
  <section class="import" aria-labelledby="import-title">
    <h1 id="import-title">导入视频</h1>
    <input
      id="file-input"
      ref="fileInput"
      type="file"
      accept=".mp4,.mov,.mkv,.avi,.webm,.m4v"
      hidden
      @change="handleFileChange"
    />

    <div v-if="upload.uploading" class="busy" role="status" aria-live="polite">
      <div class="busy-head">
        <strong>{{ upload.progress.label }}</strong>
        <span v-if="upload.progress.percent !== null" class="num percent">{{ upload.progress.percent }}%</span>
      </div>
      <p class="filename" :title="upload.progress.filename">{{ upload.progress.filename }}</p>
      <div
        class="progress"
        :class="{ indeterminate: upload.progress.percent === null }"
        role="progressbar"
        aria-label="视频导入进度"
        aria-valuemin="0"
        aria-valuemax="100"
        :aria-valuenow="upload.progress.percent ?? undefined"
      >
        <i :style="upload.progress.percent === null ? null : { transform: `scaleX(${upload.progress.percent / 100})` }"></i>
      </div>
      <div class="busy-foot">
        <div>
          <p v-if="upload.progress.detail" class="num">{{ upload.progress.detail }}</p>
          <p v-if="upload.progress.warning" class="warning">{{ upload.progress.warning }}</p>
        </div>
        <button v-if="upload.canCancel" class="btn btn-ghost" type="button" @click="upload.cancelUpload()">
          取消上传
        </button>
      </div>
    </div>

    <div v-else class="sources">
      <button
        class="dropzone"
        :class="{ 'is-dragging': isDragOver }"
        type="button"
        aria-label="选择本地文件"
        aria-describedby="supported-formats"
        @click="pickFile"
        @dragenter.prevent="handleDragEnter"
        @dragover.prevent
        @dragleave.prevent="handleDragLeave"
        @drop.prevent="handleDrop"
      >
        <svg class="file-art" viewBox="0 0 80 80" fill="none" stroke-linejoin="round" aria-hidden="true">
          <path d="M5 19l52-8 6 39-52 8z" fill="#37412b" stroke="#899964" stroke-width="2" />
          <rect x="18" y="27" width="54" height="39" rx="5" fill="currentColor" stroke="#212717" stroke-width="2" />
          <path d="M45 56V37M36 46l9-9 9 9" stroke="#253018" stroke-width="3" stroke-linecap="round" />
        </svg>
        <span>
          <strong v-if="isDragOver" class="highlight">松开即可上传</strong>
          <strong v-else><span class="drag-copy">拖入视频或</span><span class="highlight">选择本地文件</span></strong>
          <span id="supported-formats" class="hint">MP4 / MOV / MKV / WebM 等<span class="resumable">支持断点续传</span></span>
        </span>
      </button>

      <form class="url-source" @submit.prevent="upload.submitUrl()">
        <div>
          <label for="video-url"><strong>从链接导入</strong></label>
          <p class="hint" id="url-sources">支持 B 站、YouTube、抖音和视频直链</p>
        </div>
        <div class="url-bar">
          <svg class="link-icon" width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
            <path d="M9 15l6-6M6 11L4 13a5 5 0 007 7l2-2M18 13l2-2a5 5 0 00-7-7l-2 2" />
          </svg>
          <input
            id="video-url"
            v-model="upload.videoUrl"
            type="text"
            inputmode="url"
            autocomplete="off"
            spellcheck="false"
            aria-describedby="url-sources"
            placeholder="粘贴视频链接或分享文案"
            @paste="handlePaste"
          />
          <button class="btn btn-primary" type="submit" aria-label="导入视频链接" :disabled="!upload.videoUrl.trim()">
            导入
            <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
              <path d="M4 12h16M13 5l7 7-7 7" />
            </svg>
          </button>
        </div>
      </form>
    </div>

    <div v-if="upload.resumableFile && !upload.uploading" class="resume" role="status">
      <span>{{ upload.resumeHint }}</span>
      <div class="resume-actions">
        <button class="btn btn-quiet" type="button" @click="upload.discardResumableUpload()">重新开始</button>
        <button class="btn btn-primary" type="button" @click="upload.resumeUpload()">继续上传</button>
      </div>
    </div>
  </section>
</template>

<script setup>
import { ref } from 'vue'

const props = defineProps({
  upload: { type: Object, required: true },
  user: { type: Object, default: null }
})
const emit = defineEmits(['login'])

const fileInput = ref(null)
const isDragOver = ref(false)

const pickFile = () => {
  if (!props.user) return emit('login', '请先登录，再选择本地视频')
  fileInput.value?.click()
}

// 单行输入框会直接删除换行符，可能把下一行文案拼到 URL 末尾。
const handlePaste = event => {
  const text = event.clipboardData?.getData('text/plain')
  if (!text || !/[\r\n]/.test(text)) return
  event.preventDefault()
  props.upload.videoUrl = text.replace(/[\r\n]+/g, ' ').trim()
}

const handleDragEnter = event => {
  if (event.dataTransfer?.types.includes('Files')) isDragOver.value = true
}
const handleDragLeave = event => {
  if (!event.currentTarget.contains(event.relatedTarget)) isDragOver.value = false
}
const handleDrop = event => {
  isDragOver.value = false
  const dropped = event.dataTransfer?.files
  if (dropped?.length) props.upload.startUpload(dropped[0], dropped.length - 1)
}

const handleFileChange = event => {
  const file = event.target.files?.[0]
  event.target.value = ''
  if (file) props.upload.startUpload(file)
}
</script>

<style scoped>
.import { min-width: 0; }
.import h1 { font-size: 24px; font-weight: 600; line-height: 1.4; margin: 0 0 18px; }
.import p { margin: 0; }
.import strong { color: var(--ink); font-size: 18px; font-weight: 600; line-height: 1.45; }
.sources { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 18px; }
.dropzone, .url-source, .busy {
  display: flex;
  justify-content: center;
  min-height: 155px;
  min-width: 0;
  padding: 18px clamp(16px, 2.2vw, 26px);
  border: 1px solid var(--line-strong);
  border-radius: 9px;
  background: var(--surface);
}
.dropzone {
  color: var(--ink);
  font: inherit;
  text-align: left;
  align-items: center;
  gap: clamp(12px, 1.8vw, 24px);
  border: 1px dashed #76865b;
  background: repeating-linear-gradient(-45deg, #c8e99005 0 1px, transparent 1px 7px), #20251e;
  transition: background-color 150ms, border-color 150ms;
}
.dropzone > * { pointer-events: none; }
.file-art { flex: none; width: clamp(58px, 7vw, 80px); color: #bfe770; }
.dropzone .highlight { color: var(--brand); }
.dropzone:is(:focus-visible, .is-dragging) { background-color: #2a3522; border-color: var(--brand); }
@media (hover: hover) {
  .dropzone:hover { background-color: #2a3522; border-color: var(--brand); }
}
.import .hint { display: block; color: var(--ink-3); font-size: 14px; margin-top: 6px; line-height: 1.55; }
.resumable { white-space: nowrap; }
.resumable::before { content: ' · '; }
.url-source { flex-direction: column; gap: 17px; background: #1d2023; }
.url-bar {
  display: flex;
  align-items: center;
  gap: 9px;
  min-height: 46px;
  padding: 5px 5px 5px 13px;
  background: #151719;
  color: var(--ink-3);
  border: 1px solid var(--line-strong);
  border-radius: 7px;
}
.url-bar:focus-within { border-color: var(--brand); }
.link-icon { flex: none; }
.url-bar input {
  flex: 1 1 0;
  width: 0;
  min-width: 0;
  min-height: 34px;
  background: none;
  color: var(--ink);
  border: 0;
  outline: none;
  padding: 0;
  font-size: 14px;
}
.url-bar input::placeholder { color: var(--ink-3); }
.url-bar .btn { flex: none; min-height: 34px; padding: 0 14px; }
.url-bar .btn:disabled { opacity: .74; }
.busy { flex-direction: column; gap: 8px; }
.busy-head, .busy-foot, .resume, .resume-actions {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}
.busy-head .percent { color: var(--brand); font-family: var(--font-mono); font-size: 17px; }
.filename { white-space: nowrap; overflow: hidden; text-overflow: ellipsis; color: var(--ink-2); }
.progress { height: 5px; border-radius: 3px; overflow: hidden; background: var(--line); margin: 4px 0; }
.progress i { display: block; height: 100%; background: var(--brand); transform-origin: left; transition: transform 160ms; }
.progress.indeterminate i { width: 36%; animation: progress 1.5s ease-in-out infinite alternate; }
@keyframes progress { to { transform: translateX(178%); } }
.busy-foot { color: var(--ink-3); font-size: 13px; }
.busy-foot .btn, .resume-actions { flex: none; }
.busy-foot .warning { color: var(--warn); }
.resume { margin-top: 14px; padding: 12px 16px; color: var(--ink-2); border-radius: 8px; background: var(--surface-elevated); }
.resume span { overflow-wrap: anywhere; }
.resume-actions { gap: 8px; }

@media (max-width: 960px) {
  .import .hint { font-size: 13px; }
  .import strong { font-size: 16px; }
  .dropzone, .url-source { padding: 16px; }
  .url-bar .btn { padding: 0 10px; }
}
@media (max-width: 790px) {
  .sources { grid-template-columns: minmax(0, 1fr); gap: 14px; }
  .dropzone { min-height: 116px; }
  .url-source { min-height: auto; gap: 12px; }
  .import h1 { font-size: 21px; margin-bottom: 14px; }
  .url-bar .btn { min-height: 40px; }
  .resume, .busy-foot { flex-wrap: wrap; gap: 8px; }
  .resume-actions { margin-left: auto; }
}
@media (pointer: coarse) {
  .drag-copy { display: none; }
  .url-bar input { font-size: 16px; }
}
@media (max-width: 460px) {
  .dropzone { justify-content: flex-start; }
  .resumable { display: block; }
  .resumable::before { content: none; }
  .url-bar { gap: 6px; padding-left: 10px; }
  .link-icon { display: none; }
}
@media (max-width: 375px) {
  .file-art { width: 44px; }
  .url-bar .btn svg { display: none; }
}
</style>
