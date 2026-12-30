import test from 'node:test'
import assert from 'node:assert/strict'
import { groupSpeech, speechLookup, transcriptRows } from './transcript.js'

const segments = [
  { startMs: 120, endMs: 4000, text: '画面 A+B，a+b' },
  { startMs: 1001, endMs: 2015, text: '第二句 [a+b]' },
  { startMs: 4000, endMs: 4400, text: '第三句' },
  { startMs: 3599000, endMs: 3600000, text: '最后一段' }
]

test('speech lookup handles silence, shared boundaries, nested intervals and backwards seeks', () => {
  const lookup = speechLookup(segments)
  assert.deepEqual([0, 0.12, 1.001, 2.014, 2.015, 4, 4.4, 3599, 3600, 1.002, NaN].map(lookup),
    [-1, 0, 1, 1, 0, 2, -1, 3, -1, 1, -1])
  assert.equal(speechLookup([])(0), -1)
})

test('the timeline groups dense or overlapping phrases and keeps the original seek positions on zoom', () => {
  assert.deepEqual(groupSpeech(segments, 3600, 0), [])
  assert.deepEqual(groupSpeech(segments, 3600, 1024), [{ ...segments[0], endMs: 4400 }, segments[3]])
  assert.deepEqual(groupSpeech(segments.slice(0, 3), 5, 1024), [segments[0], segments[2]])
  assert.equal(segments[0].endMs, 4000)
})

test('search keeps original time and index, treats regex syntax literally and highlights all matches', () => {
  const hits = transcriptRows(segments, '', '  a+b  ')
  assert.equal(hits.length, 2)
  assert.deepEqual(hits[0].parts, ['画面 ', 'A+B', '，', 'a+b', ''])
  assert.deepEqual(transcriptRows(segments, '', '[a+b]'), [
    { index: 1, startMs: 1001, parts: ['第二句 ', '[a+b]', ''] }
  ])
  assert.deepEqual(transcriptRows(segments, '', '.*'), [])
  assert.equal(transcriptRows(segments, '', ' ').length, 4)
})

test('untimed transcripts can be searched without inventing timestamps or rendering HTML', () => {
  const text = '旧稿\r\n\r\n<script>你好</script>\n末尾'
  assert.deepEqual(transcriptRows([], text, '你好'), [
    { index: 1, startMs: undefined, parts: ['<script>', '你好', '</script>'] }
  ])
  assert.equal(transcriptRows([], text, '').length, 3)
})
