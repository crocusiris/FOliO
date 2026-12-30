<template>
  <section class="timeline" aria-label="视频时间线">
    <header>
      <svg viewBox="0 0 24 24" aria-hidden="true"><path d="M3 4h12v5H3ZM9 15h12v5H9ZM4 12v6h2"/></svg>
      <strong>时间线</strong>
      <span class="count">{{ segments.length ? segments.length + ' 段语音' : clips.length + ' 条引用' }}</span>
      <div class="zoom">
        <button type="button" aria-label="缩小时间线" :disabled="!duration || !zoom" @click="zoom--">−</button>
        <input v-model.number="zoom" aria-label="时间线缩放" type="range" min="0" max="4" :disabled="!duration" :aria-valuetext="scale + ' 倍'" />
        <button type="button" aria-label="放大时间线" :disabled="!duration || zoom === 4" @click="zoom++">+</button>
      </div>
    </header>

    <div class="tracks">
      <div class="labels">
        <span><svg viewBox="0 0 24 24"><path d="M3 4h7v6H3zm11 0h7v6h-7zM3 14h7v6H3zm11 0h7v6h-7z"/></svg>{{ chapters.length ? '章节' : showSpeech ? '语音' : '片段' }}</span>
        <span><svg viewBox="0 0 24 24"><path d="M3 10v4m4-8v12m5-15v18m5-14v10m4-7v4"/></svg>{{ wave.length ? '音轨' : '进度' }}</span>
      </div>
      <div ref="viewport" class="viewport">
        <div ref="track" class="track" :style="{ width: scale * 100 + '%' }">
          <div class="ruler" aria-hidden="true">
            <span v-for="(tick, i) in ticks" :key="i" :style="{ left: (duration ? tick / duration : i) * 100 + '%' }">{{ duration ? clock(tick) : '--:--' }}</span>
          </div>
          <div v-if="showSpeech" class="regions speech">
            <button
              v-for="region in speechRegions" :key="region.startMs" type="button"
              :title="clock(region.startMs / 1000) + ' ' + region.text"
              :aria-label="clock(region.startMs / 1000) + ' ' + region.text"
              :aria-current="time * 1000 >= region.startMs && time * 1000 < region.endMs ? 'time' : undefined"
              :style="{ left: speechPercent(region.startMs), width: speechPercent(region.endMs - region.startMs) }"
              @click="emit('seek', region.startMs / 1000)"
            ><span>{{ region.text }}</span></button>
          </div>
          <div v-else class="regions">
            <button
              v-for="(region, index) in regions" :key="region.seconds"
              type="button" :title="clock(region.seconds) + ' ' + region.title"
              :aria-label="clock(region.seconds) + ' ' + region.title"
              :aria-current="time >= region.seconds && time < region.end ? 'true' : undefined"
              :style="{ width: (region.end - region.seconds) / duration * 100 + '%' }"
              @click="emit('seek', region.seconds)"
            >
              <span>{{ String(index + 1).padStart(2, '0') }}　{{ region.title }}</span>
            </button>
            <span v-if="!regions.length" class="hint">{{ duration ? '分析后将在这里标出引用位置' : '等待原片时长' }}</span>
          </div>
          <div
            class="scrubber" role="slider" :tabindex="duration ? 0 : -1" aria-label="播放进度"
            :aria-valuemin="0" :aria-valuemax="duration" :aria-valuenow="time"
            :aria-valuetext="clock(time) + ' / ' + clock(duration)" :aria-disabled="!duration"
            @keydown="keyboardSeek" @pointerdown="startDrag" @pointermove="drag"
            @pointerup="endDrag" @lostpointercapture="dragging = false"
          >
            <div class="wave" :class="{ flat: !wave.length }">
              <svg v-if="path" :viewBox="'0 0 ' + width + ' 40'" preserveAspectRatio="none" aria-hidden="true">
                <path :d="path" />
              </svg>
              <div class="elapsed" :style="{ width: percent }"></div>
            </div>
            <div v-if="duration" class="needle" :style="{ left: percent }"></div>
          </div>
        </div>
      </div>
    </div>
  </section>
</template>

<script setup>
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { clock, cueRegions, rulerTicks, waveformPath } from '../timeline.js'
import { groupSpeech } from '../transcript.js'

const props = defineProps({
  time: { type: Number, required: true },
  duration: { type: Number, required: true },
  clips: { type: Array, required: true },
  segments: { type: Array, default: () => [] },
  wave: { type: Array, default: () => [] },
  chapters: { type: Array, default: () => [] }
})
const emit = defineEmits(['seek'])
const track = ref(null)
const viewport = ref(null)
const zoom = ref(0)
const dragging = ref(false)
const scale = computed(() => 2 ** zoom.value)
const width = ref(0)
const regions = computed(() => cueRegions(props.chapters.length ? props.chapters : props.clips, props.duration))
const showSpeech = computed(() => props.duration > 0 && !regions.value.length && props.segments.length > 0)
const speechRegions = computed(() => groupSpeech(props.segments, props.duration, width.value))
const speechPercent = ms => (ms / 1000 / props.duration * 100) + '%'
const percent = computed(() => (props.duration ? Math.min(100, props.time / props.duration * 100) : 0) + '%')
const path = computed(() => waveformPath(props.wave, 0, 1, width.value))
const ticks = computed(() => rulerTicks(props.duration, width.value))

function seekPointer(event) {
  const rect = track.value.getBoundingClientRect()
  const ratio = Math.max(0, Math.min(1, (event.clientX - rect.left) / rect.width))
  emit('seek', ratio * props.duration, false)
}
function startDrag(event) {
  if (!props.duration || event.button !== 0 || !event.isPrimary) return
  dragging.value = true
  event.currentTarget.setPointerCapture(event.pointerId)
  seekPointer(event)
}
function drag(event) {
  if (dragging.value && event.isPrimary) seekPointer(event)
}
function endDrag(event) {
  if (dragging.value && event.isPrimary) {
    seekPointer(event)
    dragging.value = false
  }
}
function keyboardSeek(event) {
  const step = event.shiftKey ? 10 : 1
  const targets = {
    ArrowRight: props.time + step, ArrowUp: props.time + step,
    ArrowLeft: props.time - step, ArrowDown: props.time - step,
    Home: 0, End: props.duration
  }
  if (!Number.isFinite(targets[event.key])) return
  event.preventDefault()
  emit('seek', targets[event.key], false)
}

const observer = new ResizeObserver(([entry]) => { width.value = Math.round(entry.contentRect.width) })
onMounted(() => observer.observe(track.value))
onUnmounted(() => observer.disconnect())
watch([width, () => props.time], ([w, t], [oldWidth]) => {
  const el = viewport.value
  if (!el || dragging.value || !props.duration || scale.value === 1) return
  const position = w * t / props.duration
  if (oldWidth !== w || position < el.scrollLeft || position > el.scrollLeft + el.clientWidth) {
    el.scrollLeft = position - el.clientWidth / 2
  }
}, { flush: 'post' })
</script>

<style scoped>
.timeline {
  grid-area: timeline;
  --wave-height: 40px;
  padding: 0 22px 10px;
  background: #17191c;
  border-top: 1px solid var(--line);
  color: var(--ink-3);
  min-width: 0;
}
header, .labels span, .zoom { display: flex; align-items: center; gap: 9px; }
header { height: 44px; }
header strong { font-size: 14px; font-weight: 500; color: var(--ink); }
header svg, .labels svg { width: 17px; height: 17px; stroke-width: 1.65; fill: none; stroke: currentColor; stroke-linejoin: round; stroke-linecap: round; }
.count { padding-left: 14px; margin-left: 6px; border-left: 1px solid var(--line-strong); font-size: 13px; }
.zoom { margin-left: auto; gap: 3px; }
.zoom button { font-size: 20px; width: 30px; height: 30px; }
.zoom button:not(:disabled):hover { color: var(--brand); }
.zoom input { width: 96px; height: 4px; accent-color: var(--ink-3); cursor: pointer; }
.tracks { display: grid; grid-template-columns: 76px minmax(0, 1fr); }
.labels, .track { display: grid; grid-template-rows: 28px 32px var(--wave-height); gap: 6px; }
.labels span:first-child { grid-row: 2; }
.labels span:last-child { grid-row: 3; }
.track { position: relative; overflow: clip; }
.viewport { min-width: 0; overflow-x: auto; overflow-y: hidden; padding-bottom: 5px; }
.ruler {
  position: relative;
  font: 12px/1.25 var(--font-mono);
  background: repeating-linear-gradient(to right,#54575b 0 1px, transparent 1px 11px) left bottom / 100% 5px no-repeat;
}
.ruler span { position: absolute; transform: translateX(-50%); }
.ruler span:first-child { transform: none; }
.ruler span:last-child { transform: translateX(-100%); }
.regions { display: flex; background: var(--surface-elevated); border-radius: 4px; overflow: hidden; }
.speech { position: relative; }
.speech button { position: absolute; inset-block: 0; overflow: hidden; }
.regions button { min-width: 0; border-radius: 4px; background: #38414c; box-shadow: inset -2px 0 #17191c; text-align: left; color: var(--ink); }
.regions span { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; font-size: 13px; display: block; padding: 0 10px; line-height: 32px; }
.regions [aria-current] { background: #434f30; color: #e0f8b3; }
.regions button:hover { background: #505e6d; }
.regions button:focus-visible, .scrubber:focus-visible { outline-offset: -2px; }
.scrubber { position: absolute; inset: 0; pointer-events: none; touch-action: none; }
.scrubber::before, .wave { content: ""; position: absolute; width: 100%; height: 28px; cursor: pointer; pointer-events: auto; }
.wave { bottom: 0; height: var(--wave-height); background: #253b3e; border-radius: 4px; overflow: hidden; }
.wave.flat { background: var(--line); }
.wave svg { width: 100%; height: 100%; stroke: var(--wave); stroke-width: 1.75; }
.elapsed { position: absolute; inset: 0 auto 0 0; background: #b1f3df1f; }
.flat .elapsed { background: #456461; }
.needle { position: absolute; top: 16px; bottom: 0; width: 2px; background: var(--brand); transform: translateX(-1px); }
.needle::before { content: ""; position: absolute; top: -3px; left: -5px; width: 12px; height: 13px; background: var(--brand); clip-path: polygon(0 0,100% 0,100% 56%,50% 100%,0 56%); }
@media(max-width: 780px), (max-height: 600px) {
  .timeline { --wave-height: 34px; padding: 5px 16px 7px; background: var(--surface); border-top: 0; }
  header, .labels, .regions { display: none; }
  .tracks { display: block; }
  .track { grid-template-rows: 23px var(--wave-height); gap: 3px; }
  .ruler { font-size: 11px; }
}
</style>
