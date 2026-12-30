<template>
  <section ref="player" class="player" aria-label="原片播放器" @keydown="onKey">
    <div class="screen">
      <video
        v-if="state.playbackUrl"
        ref="video"
        :key="state.playbackUrl"
        :src="state.playbackUrl"
        playsinline
        preload="metadata"
        @loadedmetadata="loaded"
        @durationchange="readDuration"
        @timeupdate="time = $event.target.currentTime"
        @play="playing = true"
        @pause="playing = false"
        @ended="playing = false"
        @error="playbackError"
      ></video>
      <template v-else-if="demo">
        <img v-if="item.coverUrl" :src="item.coverUrl" alt="演示课件 · 建筑摄影的光影与构图" :class="frameClass" />
        <div v-else class="slide">
          <h2>前序遍历</h2>
          <p>根节点 → 左子树 → 右子树</p>
          <svg width="220" viewBox="0 0 160 106" aria-hidden="true">
            <path fill="none" stroke="currentColor" stroke-width="2" d="M80 16 42 52 20 90M42 52l22 38M80 16l38 36 22 38" />
            <g fill="var(--wave)"><circle cx="42" cy="52" r="11"/><circle cx="118" cy="52" r="11"/><circle cx="20" cy="90" r="11"/><circle cx="64" cy="90" r="11"/><circle cx="140" cy="90" r="11"/></g>
            <circle cx="80" cy="16" r="13" fill="var(--brand)" />
          </svg>
        </div>
      </template>
      <div v-else-if="state.playbackError" class="error" role="alert">
        <p>{{ state.playbackError }}</p>
        <button class="btn btn-ghost" type="button" @click="emit('retry')">重新加载</button>
      </div>
      <p v-else role="status">{{ state.playbackLoading ? '正在载入原片…' : '暂无可播放的原片' }}</p>
      <span class="badge">{{ demo ? '演示画面' : '原片' }}</span>
      <button
        v-if="available"
        class="screen-toggle"
        type="button"
        tabindex="-1"
        aria-hidden="true"
        @click="togglePlayback"
      ></button>
      <button v-if="available && segments.length" type="button" class="captions-toggle"
        :aria-pressed="showCaptions" aria-label="显示字幕" :title="showCaptions ? '隐藏字幕' : '显示字幕'"
        @click="showCaptions = !showCaptions">
        <svg viewBox="0 0 24 24" aria-hidden="true"><rect x="2" y="4" width="20" height="16" rx="3"/><path d="M10 9H6v6h4m8-6h-4v6h4"/></svg>
        字幕
      </button>
      <div v-if="available && showCaptions && caption" class="caption" aria-hidden="true">
        <span>{{ caption }}</span>
      </div>
    </div>
    <div class="controls">
      <div class="time num"><strong>{{ clock(time) }}</strong> / {{ duration ? clock(duration) : '--:--' }}</div>
      <div class="transport">
        <button :disabled="!available || !previous" type="button" :title="previousLabel" :aria-label="previousLabel" @click="seek(previous.seconds)">
          <svg viewBox="0 0 24 24"><path d="m19 5-11 7 11 7zM5 5v14"/></svg>
        </button>
        <button class="play" :disabled="!available" type="button" :title="playing ? '暂停' : '播放'" :aria-label="playing ? '暂停' : '播放'" @click="togglePlayback">
          <svg viewBox="0 0 24 24"><path :d="playing ? 'M5 4h5v16H5zm9 0h5v16h-5z' : 'M6 3l15 9-15 9z'" fill="currentColor" stroke="none"/></svg>
        </button>
        <button :disabled="!available || !next" type="button" :title="nextLabel" :aria-label="nextLabel" @click="seek(next.seconds)">
          <svg viewBox="0 0 24 24"><path d="m5 5 11 7-11 7zM19 5v14"/></svg>
        </button>
      </div>
      <div class="extras">
        <label class="speed">
          <span class="sr-only">播放速度</span>
          <select v-model.number="rate" :disabled="!available" class="num" title="播放速度" @change="applyRate">
            <option v-for="speed in [0.5, 0.75, 1, 1.25, 1.5, 2]" :key="speed" :value="speed">{{ speed === 1 ? '1.0' : speed }}×</option>
          </select>
        </label>
        <div v-if="!demo" class="volume">
          <button type="button" :disabled="!available" :title="muted ? '取消静音' : '静音'" :aria-label="muted ? '取消静音' : '静音'" @click="toggleMute">
            <svg viewBox="0 0 24 24"><path d="M3 9h4l5-4v14l-5-4H3Z"/><path :d="muted ? 'm16 9 6 6m-6 0 6-6' : 'M16 8q4 4 0 8m3-11q7 7 0 14'"/></svg>
          </button>
          <label v-if="available" class="volume-slider">
            <span class="sr-only">音量</span>
            <input type="range" :value="muted ? 0 : volume" min="0" max="1" step=".05" @input="setVolume" />
          </label>
        </div>
        <button type="button" :disabled="!available" title="切换全屏" aria-label="切换全屏" @click="fullscreen">
          <svg viewBox="0 0 24 24"><path d="M3 9V3h6m6 0h6v6M3 15v6h6m6 0h6v-6"/></svg>
        </button>
      </div>
    </div>
    <input class="full-seek" aria-label="全屏播放进度" type="range" min="0" :max="duration" step=".1" :value="time" @input="seek(+$event.target.value, false)" />
  </section>
</template>

<script setup>
import { computed, onUnmounted, ref, watch } from 'vue'
import { clock } from '../timeline.js'

const props = defineProps({
  item: { type: Object, required: true },
  state: { type: Object, required: true },
  demo: Boolean,
  segments: { type: Array, default: () => [] },
  caption: { type: String, default: '' },
  clips: { type: Array, required: true }
})
const time = defineModel('time', { type: Number, required: true })
const duration = defineModel('duration', { type: Number, required: true })
const emit = defineEmits(['retry', 'error', 'notify'])
const player = ref(null)
const video = ref(null)
const playing = ref(false)
const showCaptions = ref(true)
const rate = ref(1)
const muted = ref(false)
const volume = ref(1)
const available = computed(() => props.demo || Boolean(props.state.playbackUrl))
const previousLabel = computed(() => props.segments.length ? '上一段语音' : '上一处引用')
const nextLabel = computed(() => props.segments.length ? '下一段语音' : '下一处引用')
const playableClips = computed(() => props.segments.length
  ? props.segments.map(({ startMs }) => ({ seconds: startMs / 1000 }))
  : props.clips.filter(clip => clip.seconds < duration.value))
const previous = computed(() => {
  const current = playableClips.value.findLast(clip => clip.seconds <= time.value)
  if (!current || time.value - current.seconds >= 1) return current
  // Allow consecutive back clicks even if playback has advanced a few frames.
  return playableClips.value.findLast(clip => clip.seconds < current.seconds)
})
const next = computed(() => playableClips.value.find(clip => clip.seconds > time.value))
const frameClass = computed(() => {
  if (time.value >= 522 && time.value < 842) return 'steps'
  if (time.value >= 125 && time.value < 128) return 'light'
  return ''
})
let pendingSeek = null
let timer

watch(() => props.state.playbackUrl, () => {
  playing.value = false
  if (!props.demo) duration.value = 0
})

function playbackError() {
  playing.value = false
  emit('error')
}

function readDuration() {
  if (Number.isFinite(video.value?.duration)) duration.value = video.value.duration
}

function loaded() {
  readDuration()
  applyRate()
  video.value.volume = volume.value
  video.value.muted = muted.value
  if (pendingSeek) {
    const { seconds, autoplay } = pendingSeek
    pendingSeek = null
    seek(seconds, autoplay)
  } else if (time.value) seek(time.value, false)
}

function applyRate() {
  if (video.value) video.value.playbackRate = rate.value
}

function toggleMute() {
  muted.value = !muted.value
  if (!muted.value && !volume.value) volume.value = 1
  video.value.volume = volume.value
  video.value.muted = muted.value
}

function setVolume(event) {
  volume.value = Number(event.target.value)
  muted.value = volume.value === 0
  video.value.muted = muted.value
  video.value.volume = volume.value
}

function play() {
  if (!props.demo) {
    video.value?.play().catch(error => {
      if (error.name !== 'AbortError') emit('notify', '无法自动播放，请按播放键继续')
    })
    return
  }
  if (playing.value) return
  if (time.value >= duration.value) time.value = 0
  playing.value = true
  let last = performance.now()
  timer = setInterval(() => {
    const now = performance.now()
    time.value = Math.min(duration.value, time.value + (now - last) * rate.value / 1000)
    last = now
    if (time.value >= duration.value) pause()
  }, 100)
}

function pause() {
  video.value?.pause()
  clearInterval(timer)
  playing.value = false
}

function togglePlayback() {
  if (playing.value) pause()
  else play()
}

function seek(seconds, autoplay = true) {
  if (!Number.isFinite(seconds)) return
  if (!props.demo && !video.value?.readyState) {
    if (available.value || props.state.playbackLoading) pendingSeek = { seconds, autoplay }
    else emit('notify', '原片暂时不可用，请重新加载', true)
    return
  }
  const end = Number.isFinite(video.value?.duration) ? video.value.duration : duration.value
  const target = Math.max(0, Math.min(seconds, end))
  time.value = target
  if (video.value) video.value.currentTime = target
  if (autoplay && target < end) play()
}

async function fullscreen() {
  try {
    if (document.fullscreenElement) await document.exitFullscreen()
    else if (player.value.requestFullscreen) await player.value.requestFullscreen()
    else if (video.value?.webkitEnterFullscreen) video.value.webkitEnterFullscreen()
    else emit('notify', '当前浏览器不支持全屏')
  } catch {
    emit('notify', '当前浏览器无法切换全屏')
  }
}

function onKey(event) {
  if (event.target.closest('input,select')) return
  if (event.key === 'ArrowLeft' || event.key === 'ArrowRight') {
    event.preventDefault()
    seek(time.value + (event.key === 'ArrowLeft' ? -5 : 5), false)
  }
}

onUnmounted(() => clearInterval(timer))
defineExpose({ seek, pause })
</script>

<style scoped>
.player { grid-area: player; min-width: 0; min-height: 0; display: flex; flex-direction: column; background: var(--surface); }
.screen { display: grid; place-items: center; flex: 1; min-height: 0; background: #090a0b; position: relative; overflow: hidden; }
.screen img, video { position: absolute; width: 100%; height: 100%; object-fit: contain; }
.screen img { object-fit: cover; }
.screen img.light { transform: scale(1.45); transform-origin: 90% 55%; }
.screen img.steps { transform: scale(1.6); transform-origin: 10% 88%; }
.screen-toggle { position: absolute; inset: 0; width: 100%; height: 100%; }
.badge { position: absolute; left: 16px; top: 16px; background: #101214dc; color: white; font-size: 12px; padding: 4px 9px; border-radius: 4px; }
.captions-toggle {
  position: absolute;
  top: 12px;
  right: 12px;
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 7px 10px;
  background: #101214dc;
  border-radius: 5px;
  font-size: 13px;
}
.captions-toggle svg { width: 20px; height: 20px; stroke: currentColor; stroke-width: 1.8; fill: none; }
.captions-toggle[aria-pressed="true"] { color: var(--brand); }
.caption {
  position: absolute;
  bottom: 6%;
  max-width: 91%;
  pointer-events: none;
  color: white;
  font-size: clamp(15px, 1.45vw, 26px);
  text-align: center;
  line-height: 1.5;
  overflow-wrap: anywhere;
  background: #090a0bda;
  border-radius: 5px;
  padding: 4px 10px;
}
.caption span { display: -webkit-box; -webkit-line-clamp: 3; -webkit-box-orient: vertical; overflow: hidden; }
.player:fullscreen .caption { font-size: clamp(16px, 2vw, 34px); }
.error, .slide { text-align: center; max-width: 460px; padding: 14px; color: var(--ink-3); }
.error .btn, .slide svg { margin-top: 14px; }
.slide svg { height: min(14dvh, 145px); }
.controls { flex: none; display: grid; grid-template-columns: 1fr auto 1fr; align-items: center; padding: 0 16px; height: 54px; gap: 4px; }
.time { font-size: 14px; color: var(--ink-3); white-space: nowrap; }
.time strong { font-size: 16px; color: var(--brand); }
.transport, .extras { display: flex; align-items: center; gap: 5px; }
.extras { justify-content: flex-end; }
.controls button, select { display: grid; place-items: center; border-radius: 5px; min-width: 34px; height: 36px; }
.controls button:not(:disabled):hover, select:hover { background: var(--line); }
.controls svg { width: 19px; height: 19px; stroke: currentColor; stroke-width: 1.65; stroke-linecap: round; stroke-linejoin: round; fill: none; }
.play svg { width: 25px; height: 25px; }
select { appearance: none; background: var(--surface); border: none; cursor: pointer; text-align: center; font-size: 13px; color: var(--ink-2); }
.volume { position: relative; }
.volume-slider { position: absolute; bottom: 100%; right: 0; background: var(--surface-elevated); border-radius: 6px; padding: 10px; visibility: hidden; }
.volume:hover .volume-slider, .volume:focus-within .volume-slider { visibility: visible; }
.full-seek { display: none; }
.player:fullscreen .full-seek { display: block; margin: 0 18px 15px; }
.player:fullscreen .screen img { object-fit: contain; }
@media(max-width: 970px) {
  .controls { padding: 0 9px; }
  .transport, .extras { gap: 0; }
  .time, .time strong { font-size: 13px; }
}
@media(max-width: 780px) {
  .screen { flex: none; height: min(56.25vw, 34dvh); }
  .player:fullscreen .screen { flex: 1; height: auto; }
  .transport { grid-row: 1; grid-column: 1; }
  .time { grid-column: 2; grid-row: 1; }
  .controls { height: 46px; grid-template-columns: auto 1fr auto; }
  .time { text-align: center; }
  .controls button { min-width: 32px; height: 40px; }
  .badge { left: 12px; top: 10px; }
  .captions-toggle { top: 7px; right: 8px; }
}
@media(max-width: 425px) {
  .controls { padding: 0 4px; gap: 1px; }
  .time { font-size: 11px; }
  .time strong { font-size: 12px; }
  .speed select { font-size: 12px; }
}
@media(max-width: 370px) {
  .controls button { min-width: 27px; }
  .speed select { min-width: 30px; }
}
</style>
