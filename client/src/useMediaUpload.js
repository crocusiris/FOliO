import { computed, ref } from 'vue'
import { parseVideoLink } from './videoLink.js'
import { apiRequest, captureAuthSession } from './api.js'
import {
  forgetUploadProgress,
  formatBytes,
  formatDurationText,
  hasUploadProgress,
  uploadVideoInChunks,
  validateVideoFile
} from './chunkUpload.js'

export function useMediaUpload({
  demoMode,
  currentUser,
  showMessage,
  requireLogin,
  refreshMediaList,
  onUploaded
}) {
  const file = ref(null)
  const videoUrl = ref('')
  const uploading = ref(false)
  const progress = ref({ label: '准备上传', filename: '', percent: null, detail: '', warning: '' })
  const uploadAbort = ref(null)
  const resumableFile = ref(null)
  const resumableChunks = ref({ done: 0, total: 0 })
  let importAbort = null
  let uploadRequestVersion = 0
  let lastUploadProgress = {}

  const resumeHint = computed(() => {
    const target = resumableFile.value
    if (!target) return ''
    const { done, total } = resumableChunks.value
    const percent = total ? `已完成 ${Math.round((done / total) * 100)}%` : '已保留上传进度'
    return `${target.name} ${percent}，可以接着上传`
  })

  /** 统一入口：登录、格式、体积三道校验全部在进入上传态之前完成。 */
  const startUpload = async (selectedFile, extraFileCount = 0) => {
    if (uploading.value) {
      showMessage('已有上传任务在进行，请等当前任务结束', true)
      return
    }
    if (!currentUser.value) {
      requireLogin('请先登录，再上传视频')
      return
    }
    if (!selectedFile) return
    const invalid = validateVideoFile(selectedFile)
    if (invalid) {
      showMessage(invalid, true)
      return
    }
    if (extraFileCount > 0) {
      showMessage(`一次只处理一个视频，已选择 ${selectedFile.name}，其余 ${extraFileCount} 个已忽略`)
    }
    file.value = selectedFile
    videoUrl.value = ''
    await uploadFile()
  }

  const buildUploadWarning = state => {
    if (state.retryingCount) {
      return `网络不稳定，正在重试 ${state.retryingCount} 个分片（第 ${state.retryAttempt}/${state.retryMaxAttempts} 次）`
    }
    if (state.resumedChunks) {
      return `已续传：跳过 ${state.resumedChunks} 个此前完成的分片`
    }
    return ''
  }

  const applyUploadProgress = state => {
    lastUploadProgress = state
    const merging = state.phase === 'merging'
    const detail = [`${formatBytes(state.uploadedBytes)} / ${formatBytes(state.totalBytes)}`]
    detail.push(`分片 ${state.completedChunks}/${state.totalChunks}`)
    if (!merging && state.bytesPerSecond) {
      detail.push(`${formatBytes(state.bytesPerSecond)}/s`)
      const eta = formatDurationText(state.etaSeconds)
      if (eta) detail.push(`剩余约 ${eta}`)
    }
    progress.value = {
      label: merging ? '正在合并并检查播放兼容性，部分视频需要转码' : '正在上传',
      filename: file.value?.name || progress.value.filename,
      percent: state.percent,
      detail: detail.join(' · '),
      warning: buildUploadWarning(state)
    }
  }

  const rememberResumableUpload = target => {
    if (!target || !hasUploadProgress(target, currentUser.value?.id)) {
      resumableFile.value = null
      return
    }
    resumableFile.value = target
    resumableChunks.value = {
      done: lastUploadProgress.completedChunks || 0,
      total: lastUploadProgress.totalChunks || 0
    }
  }

  const uploadFile = async () => {
    const target = file.value
    if (!target) return
    if (demoMode) {
      showMessage('演示模式：已模拟完成分片上传')
      return
    }

    const controller = new AbortController()
    const requestVersion = ++uploadRequestVersion
    const isCurrentSession = captureAuthSession()
    const isCurrentUpload = () => requestVersion === uploadRequestVersion && isCurrentSession()
    uploadAbort.value = controller
    uploading.value = true
    resumableFile.value = null
    lastUploadProgress = {}
    const uploadUserId = currentUser.value?.id
    progress.value = {
      label: hasUploadProgress(target, uploadUserId) ? '正在核对已上传分片' : '准备分片上传',
      filename: target.name,
      percent: 0,
      detail: `0 B / ${formatBytes(target.size)}`,
      warning: ''
    }

    try {
      const uploadedMedia = await uploadVideoInChunks(target, state => {
        if (isCurrentUpload()) applyUploadProgress(state)
      }, controller.signal, uploadUserId)
      if (!isCurrentUpload()) return
      resumableFile.value = null
      showMessage(`${target.name} 上传完成`)
      await refreshMediaList({ notify: true })
      if (!isCurrentUpload()) return
      onUploaded(uploadedMedia)
    } catch (error) {
      if (!isCurrentUpload()) return
      rememberResumableUpload(target)
      if (error?.aborted) {
        showMessage('上传已取消，进度已保留，可以点“继续上传”')
        return
      }
      console.error(error)
      showMessage(
        resumableFile.value
          ? `上传中断：${error.message}（进度已保留，可以继续上传）`
          : `上传失败：${error.message}`,
        true
      )
    } finally {
      if (isCurrentUpload()) {
        uploading.value = false
        uploadAbort.value = null
        file.value = null
      }
    }
  }

  const cancelUpload = () => {
    if (!uploadAbort.value) return
    progress.value = { ...progress.value, label: '正在取消上传', warning: '' }
    uploadAbort.value.abort()
  }

  const resumeUpload = async () => {
    const target = resumableFile.value
    if (!target || uploading.value) return
    file.value = target
    await uploadFile()
  }

  const discardResumableUpload = () => {
    forgetUploadProgress(resumableFile.value, currentUser.value?.id)
    resumableFile.value = null
    resumableChunks.value = { done: 0, total: 0 }
    showMessage('已清除保留的上传进度，下次将从头开始')
  }

  const submitUrl = async () => {
    const normalizedUrl = videoUrl.value.trim()
    if (!normalizedUrl) return
    if (uploading.value) {
      showMessage('已有上传任务在进行，请等当前任务结束', true)
      return
    }
    if (demoMode) {
      videoUrl.value = ''
      showMessage('演示模式：已模拟完成链接解析')
      return
    }
    if (!currentUser.value) {
      requireLogin('请先登录，再导入视频链接')
      return
    }

    const parsedUrl = parseVideoLink(normalizedUrl)
    if (!parsedUrl) {
      showMessage('请粘贴一个有效的视频链接或 B 站 BV / av 号', true)
      return
    }

    const controller = new AbortController()
    importAbort = controller
    uploading.value = true
    const requestVersion = ++uploadRequestVersion
    const isCurrentSession = captureAuthSession()
    const isCurrentUpload = () => requestVersion === uploadRequestVersion && isCurrentSession()
    progress.value = {
      label: '正在解析视频链接',
      filename: parsedUrl.hostname,
      percent: null,
      detail: '服务端正在拉取源视频，耗时取决于源站速度',
      warning: ''
    }

    const formData = new FormData()
    formData.append('url', parsedUrl.href)

    try {
      const res = await apiRequest('/media/upload-url', {
        method: 'POST',
        body: formData,
        signal: controller.signal
      })
      if (!res.ok) {
        const detail = res.headers.get('content-type')?.includes('application/json') ? await res.text() : ''
        throw new Error(detail || (res.status === 504 ? '请求超时，请检查视频库后重试' : '服务暂时不可用，请稍后重试'))
      }
      const uploadedMedia = await res.json()
      if (!uploadedMedia?.id) throw new Error('服务端没有返回视频 ID')
      if (!isCurrentUpload()) return

      showMessage('链接视频已导入')
      videoUrl.value = ''
      await refreshMediaList({ notify: true })
      if (!isCurrentUpload()) return
      onUploaded(uploadedMedia)
    } catch (error) {
      if (!isCurrentUpload()) return
      showMessage('链接解析失败：' + error.message, true)
    } finally {
      if (requestVersion === uploadRequestVersion) {
        importAbort = null
        uploading.value = false
      }
    }
  }

  /** 退出登录或会话失效时调用：中止进行中的上传，丢弃所有异步回写。 */
  const reset = () => {
    uploadRequestVersion += 1
    importAbort?.abort()
    importAbort = null
    uploadAbort.value?.abort()
    uploadAbort.value = null
    uploading.value = false
    file.value = null
    videoUrl.value = ''
    resumableFile.value = null
    resumableChunks.value = { done: 0, total: 0 }
  }

  return {
    videoUrl,
    uploading,
    progress,
    resumableFile,
    resumeHint,
    canCancel: computed(() => Boolean(uploadAbort.value)),
    startUpload,
    cancelUpload,
    resumeUpload,
    discardResumableUpload,
    submitUrl,
    reset
  }
}
