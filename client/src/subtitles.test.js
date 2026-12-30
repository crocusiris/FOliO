import test from 'node:test'
import assert from 'node:assert/strict'
import { formatSubtitles, normalizeSegments } from './subtitles.js'

const line = (startMs, endMs, text) => ({ startMs, endMs, text })

test('only nonempty speech with valid millisecond intervals survives normalization', () => {
  assert.deepEqual(normalizeSegments(null), [])
  assert.deepEqual(normalizeSegments({ segments: [] }), [])
  const raw = [
    null, {}, line(-1, 123, 'a'), line('10', 123, 'b'), line(1.2, 123, 'c'),
    line(0, Infinity, 'd'), line(0, 2 ** 53, 'e'), line(200, 200, 'f'), line(201, 200, 'g'),
    line(0, 500, '  \n\x00\t'), line(0, 500, {}), line(0, 500, '  开场  ')
  ]
  assert.deepEqual(normalizeSegments(raw), [line(0, 500, '开场')])
})

test('clips at the known video end and groups phrases in source order without mutating input', () => {
  const raw = [
    line(1020, 60000, '第一句'), line(2050, 60000, '越界'), line(80, 1020, '开场'),
    line(1020, 3400, '第二句'), line(1020, 60000, ' 第一句 ')
  ]
  const before = structuredClone(raw)
  assert.deepEqual(normalizeSegments(raw, 2.05), [line(80, 1020, '开场'), line(1020, 2050, '第一句\n第二句')])
  assert.deepEqual(raw, before)
  for (const unknown of [0, -1, NaN, Infinity]) {
    assert.deepEqual(normalizeSegments([raw[0]], unknown), [raw[0]])
  }
})

test('SRT and VTT keep exact milliseconds and unbounded hours across silence', () => {
  const segments = [line(0, 9, '开场'), line(360062003, 360062123, '结束')]
  assert.equal(formatSubtitles(segments, 'srt'),
    '1\n00:00:00,000 --> 00:00:00,009\n开场\n\n2\n100:01:02,003 --> 100:01:02,123\n结束\n')
  assert.equal(formatSubtitles(segments, 'vtt'),
    'WEBVTT\n\n00:00:00.000 --> 00:00:00.009\n开场\n\n100:01:02.003 --> 100:01:02.123\n结束\n')
  assert.equal(formatSubtitles([], 'srt'), '')
  assert.equal(formatSubtitles([], 'vtt'), 'WEBVTT\n\n')
  assert.throws(() => formatSubtitles(segments, 'txt'), RangeError)
})

test('overlapping speech remains visible through nested and adjacent intervals', () => {
  const segments = normalizeSegments([
    line(100, 400, '甲'), line(200, 300, '乙'), line(300, 500, '丙'), line(300, 400, '丁')
  ])
  assert.equal(formatSubtitles(segments, 'srt'), [
    '1\n00:00:00,100 --> 00:00:00,200\n甲\n',
    '2\n00:00:00,200 --> 00:00:00,300\n甲\n乙\n',
    '3\n00:00:00,300 --> 00:00:00,400\n甲\n丙\n丁\n',
    '4\n00:00:00,400 --> 00:00:00,500\n丙\n'
  ].join('\n'))
})

test('speech cannot insert subtitle blocks, timestamp lines or formatting tags', () => {
  const segments = normalizeSegments([
    line(0, 1000, '<b>R&D</b>\r\n\t\r\n2\n00:01:00,000 --> 00:02:00,000\n{\\i1}下一句')
  ])
  for (const format of ['srt', 'vtt']) {
    const text = formatSubtitles(segments, format)
    assert.equal(text.trim().split('\n\n').length, format === 'srt' ? 1 : 2)
    assert.equal(text.match(/-->/g).length, 1)
    assert.doesNotMatch(text, /<b>/)
    assert.match(text, /下一句/)
  }
  assert.match(formatSubtitles(segments, 'srt'), /＜b＞R&D＜\/b＞.*｛\\i1}/)
  assert.match(formatSubtitles(segments, 'vtt'), /&lt;b&gt;R&amp;D&lt;\/b&gt;/)
})
