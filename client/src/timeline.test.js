import test from 'node:test'
import assert from 'node:assert/strict'
import { clock, cueRegions, currentClip, rulerTicks, sourceLabel, timelineClips, waveformPath } from './timeline.js'

test('timestamp display uses optional hours and whole seconds', () => {
  assert.equal(clock(-1), '00:00')
  assert.equal(clock(Infinity), '00:00')
  assert.equal(clock(128.99), '02:08')
  assert.equal(clock(3600), '01:00:00')
  assert.equal(clock(6001.99), '01:40:01')
})

test('preserves subsecond cues and simultaneous sources while ignoring invalid timestamps', () => {
  const clips = timelineClips([
    { timestampMs: 2120, source: 'OCR', content: '字幕，另有说明' },
    null, { timestampMs: -1 }, { timestampMs: '200' }, { timestampMs: 1.5 },
    { timestampMs: 2050, source: 'ASR', claim: '主题', content: '主题' },
    { timestampMs: 2050, source: 'ASR + OCR', content: '示例' }
  ])
  assert.deepEqual(clips.map(clip => clip.seconds), [2.05, 2.05, 2.12])
  assert.deepEqual(clips.map(clip => clip.source), ['语音', '语音 + 画面', '画面'])
  assert.equal(clips[0].text, '')
  assert.equal(clips[2].title, '字幕')
  assert.equal(sourceLabel(undefined), '原片')
  assert.equal(currentClip(clips, 2), null)
  assert.equal(currentClip(clips, 2.05), 2.05)
  assert.equal(currentClip(clips, 2.11), 2.05)
  assert.equal(currentClip(clips, 2.12), 2.12)
})

test('old reports use only the canonical evidence section, including 100+ minute timestamps', () => {
  const markdown = '## 核心结论\n- [00:01] ASR：不属于证据\n\n## 视频证据\n' +
    '- [100:01] OCR：长视频\n- [01:60] ASR：无效\n\n## 建议\n- [00:10] OCR：其他内容'
  assert.deepEqual(timelineClips([], markdown), [{ seconds: 6001, title: '长视频', text: '', source: '画面' }])
  assert.deepEqual(timelineClips(null, '## 无引用\n\n## 追问\n回答\n' + markdown), [])
  assert.equal(timelineClips([{ timestampMs: 40 }], markdown)[0].seconds, .04)
})

test('regions cover the full duration without empty or overlapping ranges', () => {
  const cues = [2, 2, 2.1, 4, 5].map(seconds => ({ seconds }))
  assert.deepEqual(cueRegions(cues, 4).map(cue => [cue.seconds, cue.end]), [[0, 2], [2, 2.1], [2.1, 4]])
  assert.deepEqual(cueRegions(cues, 0), [])
  assert.deepEqual(cueRegions(cues, 1), [])
  assert.deepEqual(cueRegions([], 24), [])
})

test('ruler uses round intervals and leaves space for the exact end time', () => {
  assert.deepEqual(rulerTicks(0, 0), [0, 0])
  assert.deepEqual(rulerTicks(1104, 1320), [0, 120, 240, 360, 480, 600, 720, 840, 960, 1104])
  assert.deepEqual(rulerTicks(1104, 350), [0, 300, 600, 1104])
  assert.deepEqual(rulerTicks(1.26, 350), [0, 1.26])
})

test('waveform scales to the track, retaining transients and the silence baseline', () => {
  assert.equal(waveformPath([], 0, 1, 100), '')
  assert.equal(waveformPath([100], 0, 1, 0), '')
  assert.equal(waveformPath([0, 0, 100, 0], 0, 1, 6), 'M1 19v2M4 2v36')
  assert.equal(waveformPath([0, 50], .5, 1, 6), 'M1 11v18M4 11v18')
})
