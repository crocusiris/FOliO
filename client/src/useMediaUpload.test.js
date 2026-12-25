import assert from 'node:assert/strict'
import test from 'node:test'
import { useMediaUpload } from './useMediaUpload.js'
import { parseVideoLink } from './videoLink.js'

function setup() {
  globalThis.localStorage = { getItem: () => 'token' }
  const messages = [], opened = []
  const upload = useMediaUpload({
    demoMode: false,
    currentUser: { value: { id: 4 } },
    showMessage: (...args) => messages.push(args),
    requireLogin: () => assert.fail('already logged in'),
    refreshMediaList: async () => {},
    onUploaded: item => opened.push(item)
  })
  return { ...upload, messages, opened }
}

test('accepts share text, bare IDs and signed URLs without changing query values', () => {
  assert.equal(parseVideoLink('BV1xx411c7mD').href, 'https://www.bilibili.com/video/BV1xx411c7mD')
  assert.equal(parseVideoLink('av123').href, 'https://www.bilibili.com/video/av123')
  assert.equal(parseVideoLink('  youtu.be/dQw4w9WgXcQ  ').href, 'https://youtu.be/dQw4w9WgXcQ')
  const signed = 'https://video.example/v.mp4?token=a%2Fb+c%3D&flag=1!'
  assert.equal(parseVideoLink(signed).href, signed)
  assert.equal(parseVideoLink('观看\nhttps://v.douyin.com/Ab-cD/。快来看看').href, 'https://v.douyin.com/Ab-cD/')
})

test('invalid and ambiguous links never reach the API', async () => {
  const state = setup()
  let calls = 0
  globalThis.fetch = async () => { calls++ }
  for (const input of ['ftp://cdn.test/vid', '不是链接', 'https://user:key@video.example/v',
    'https://a.test/v https://b.test/v', 'https://example.com/' + 'a'.repeat(8192)]) {
    state.videoUrl.value = input
    await state.submitUrl()
    assert.equal(state.uploading.value, false)
    assert.equal(state.messages.at(-1)[1], true)
  }
  assert.equal(calls, 0)
})

test('submits exactly one extracted URL, blocks double clicks and opens uploaded media', async () => {
  const state = setup()
  const item = { id: 3, filename: '课程.mp4', status: 'COMPLETED' }
  const requests = []
  let respond
  globalThis.fetch = (path, options) => {
    requests.push({ path, options })
    return new Promise(resolve => { respond = resolve })
  }
  state.videoUrl.value = '【分享】https://m.bilibili.com/video/BV1xx411c7mD?p=3。'
  const done = state.submitUrl()
  await state.submitUrl()
  assert.equal(requests.length, 1)
  assert.equal(requests[0].path, '/media/upload-url')
  assert.equal(requests[0].options.headers.get('Authorization'), 'Bearer token')
  assert.equal(requests[0].options.body.get('url'), 'https://m.bilibili.com/video/BV1xx411c7mD?p=3')
  assert.equal(state.progress.value.filename, 'm.bilibili.com')
  respond(Response.json({ code: 0, message: 'success', data: item }))
  await done
  assert.deepEqual(state.opened, [item])
  assert.equal(state.videoUrl.value, '')
  assert.equal(state.uploading.value, false)
})

test('reset aborts the pending request and ignores late responses', async () => {
  const state = setup()
  let signal, respond
  globalThis.fetch = (_, options) => {
    signal = options.signal
    return new Promise(resolve => { respond = resolve })
  }
  state.videoUrl.value = 'b23.tv/abc'
  const done = state.submitUrl()
  state.reset()
  assert.equal(signal.aborted, true)
  respond(Response.json({ code: 0, message: 'success', data: { id: 7 } }))
  await done
  assert.deepEqual(state.messages, [])
  assert.deepEqual(state.opened, [])
  assert.equal(state.uploading.value, false)
})

test('failed imports keep the input for retry and do not show raw gateway HTML', async () => {
  const state = setup()
  state.videoUrl.value = 'b23.tv/abc'
  for (const [response, expected] of [
    [Response.json({ code: 42200, message: '源站限制访问' }, { status: 422 }), /源站限制访问/],
    [new Response('<html>timeout</html>', { status: 504 }), /请求超时/],
    [Response.json({ code: 0, message: 'success', data: null }), /视频 ID/]
  ]) {
    globalThis.fetch = async () => response
    await state.submitUrl()
    assert.match(state.messages.at(-1)[0], expected)
    assert.equal(state.videoUrl.value, 'b23.tv/abc')
    assert.equal(state.uploading.value, false)
    assert.deepEqual(state.opened, [])
  }
})
