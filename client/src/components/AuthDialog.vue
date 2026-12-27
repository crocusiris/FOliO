<template>
  <transition name="dialog">
    <div v-if="open" class="backdrop" @click.self="close">
      <div
        ref="panel"
        class="dialog"
        role="dialog"
        aria-modal="true"
        aria-labelledby="auth-title"
        :aria-describedby="hint ? 'auth-hint' : undefined"
        @keydown.esc.stop="close"
        @keydown="trapFocus"
      >
        <div class="dialog-head">
          <div class="dialog-brand">
            <BrandMark :size="26" />
            <h2 id="auth-title">{{ mode === 'login' ? '登录 FOliO' : '创建 FOliO 账号' }}</h2>
          </div>
          <button class="btn btn-quiet close" type="button" aria-label="关闭登录窗口" @click="close">
            <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round"><path d="M6 6l12 12M18 6L6 18"/></svg>
          </button>
        </div>
        <p v-if="hint" id="auth-hint" class="dialog-hint">{{ hint }}</p>

        <form class="dialog-body" @submit.prevent="submit">
          <label class="group">
            <span>用户名</span>
            <input
              ref="firstInput"
              v-model="form.username"
              class="field"
              type="text"
              autocapitalize="none"
              autocomplete="username"
              spellcheck="false"
              placeholder="3–32 位字母、数字或下划线"
            />
          </label>

          <div class="group">
            <label for="auth-password">密码</label>
            <span class="password-field">
              <input
                id="auth-password"
                v-model="form.password"
                class="field"
                :type="passwordVisible ? 'text' : 'password'"
                :autocomplete="mode === 'login' ? 'current-password' : 'new-password'"
                placeholder="至少 8 位"
              />
              <button
                class="password-toggle"
                type="button"
                :aria-pressed="passwordVisible"
                :aria-label="passwordVisible ? '隐藏密码' : '显示密码'"
                @click="passwordVisible = !passwordVisible"
              >
                <svg v-if="passwordVisible" width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M3 3l18 18"/><path d="M10.6 10.6a2 2 0 0 0 2.8 2.8"/><path d="M9.9 5.2A10.8 10.8 0 0 1 12 5c5.2 0 9.3 3.4 10.5 7a11.6 11.6 0 0 1-3.2 4.4"/><path d="M6.1 6.1C4.2 7.4 2.7 9.2 1.5 12c1.2 3.6 5.3 7 10.5 7 1.6 0 3.1-.3 4.5-.9"/></svg>
                <svg v-else width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M2 12s3.5-7 10-7 10 7 10 7-3.5 7-10 7S2 12 2 12z"/><circle cx="12" cy="12" r="3"/></svg>
              </button>
            </span>
          </div>

          <label v-if="mode === 'register'" class="group">
            <span>昵称<small>选填</small></span>
            <input v-model="form.nickname" class="field" type="text" autocomplete="nickname" placeholder="在工作台里显示的名字" />
          </label>

          <p v-if="message" class="msg" :class="{ error: isError }" :role="isError ? 'alert' : 'status'">{{ message }}</p>

          <button class="btn btn-primary submit" type="submit" :disabled="loading">
            {{ loading ? '请稍候…' : mode === 'login' ? '登录' : '注册' }}
          </button>
          <p class="toggle">
            {{ mode === 'login' ? '还没有账号？' : '已经有账号？' }}
            <button type="button" :disabled="loading" @click="switchMode()">{{ mode === 'login' ? '创建账号' : '去登录' }}</button>
          </p>
        </form>
      </div>
    </div>
  </transition>
</template>

<script setup>
import { nextTick, ref, watch } from 'vue'
import { apiRequest } from '../api.js'
import BrandMark from './BrandMark.vue'

const props = defineProps({
  open: { type: Boolean, default: false },
  hint: { type: String, default: '' }
})
const emit = defineEmits(['close', 'authenticated'])

const panel = ref(null)
const firstInput = ref(null)
const mode = ref('login')
const loading = ref(false)
const message = ref('')
const isError = ref(false)
const form = ref({ username: '', password: '', nickname: '' })
const passwordVisible = ref(false)
let requestVersion = 0
let focusBefore = null

watch(() => props.open, async open => {
  if (open) {
    focusBefore = document.activeElement
    mode.value = 'login'
    message.value = ''
    passwordVisible.value = false
    form.value = { username: '', password: '', nickname: '' }
    await nextTick()
    firstInput.value?.focus()
    return
  }
  requestVersion += 1
  loading.value = false
  if (focusBefore?.isConnected && typeof focusBefore.focus === 'function') focusBefore.focus()
  focusBefore = null
}, { immediate: true })

const close = () => emit('close')

const switchMode = ({ keepMessage = false } = {}) => {
  mode.value = mode.value === 'login' ? 'register' : 'login'
  passwordVisible.value = false
  if (!keepMessage) message.value = ''
}

const submit = async () => {
  if (loading.value) return
  if (!form.value.username || !form.value.password) {
    message.value = '请输入用户名和密码'
    isError.value = true
    return
  }
  loading.value = true
  message.value = ''
  const version = ++requestVersion
  const currentMode = mode.value
  try {
    const res = await apiRequest(currentMode === 'login' ? '/user/login' : '/user/register', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(form.value)
    })
    if (version !== requestVersion) return
    if (!res.ok) {
      const text = await res.text()
      if (version !== requestVersion) return
      message.value = text || `请求失败（HTTP ${res.status}）`
      isError.value = true
      return
    }
    const data = await res.json().catch(() => null)
    if (version !== requestVersion) return
    if (!data?.userInfo) {
      message.value = '服务端返回异常，请稍后重试'
      isError.value = true
      return
    }
    if (currentMode === 'login') {
      emit('authenticated', data)
    } else {
      message.value = '注册成功。点击「登录」进入视频库。'
      isError.value = false
      switchMode({ keepMessage: true })
    }
  } catch (error) {
    if (version !== requestVersion) return
    console.error(error)
    message.value = error?.message || '网络连接错误，请检查后端是否启动'
    isError.value = true
  } finally {
    if (version === requestVersion) loading.value = false
  }
}

const trapFocus = event => {
  if (event.key !== 'Tab' || !panel.value) return
  const focusable = [...panel.value.querySelectorAll('button, input, [tabindex]:not([tabindex="-1"])')]
    .filter(element => !element.disabled && element.offsetParent !== null)
  if (!focusable.length) return
  const first = focusable[0]
  const last = focusable[focusable.length - 1]
  if (event.shiftKey && document.activeElement === first) {
    event.preventDefault()
    last.focus()
  } else if (!event.shiftKey && document.activeElement === last) {
    event.preventDefault()
    first.focus()
  }
}
</script>

<style scoped>
.backdrop {
  position: fixed;
  inset: 0;
  z-index: 100;
  display: grid;
  place-items: center;
  grid-template-columns: minmax(0, 1fr);
  grid-template-rows: minmax(0, 1fr);
  padding: 16px;
  background: rgb(3 5 7 / 74%);
  backdrop-filter: blur(5px);
}
.dialog {
  width: min(414px, 100%);
  max-height: 100%;
  overflow-y: auto;
  overscroll-behavior: contain;
  padding: 25px 28px 23px;
  border: 1px solid var(--line-strong);
  border-radius: 12px;
  background: var(--surface);
  box-shadow: 0 24px 75px rgb(0 0 0 / 46%);
}
.dialog p { margin: 0; }
.dialog-head, .dialog-brand { display: flex; align-items: center; gap: 10px; }
.dialog-head { justify-content: space-between; }
.dialog-head h2 { margin: 0; font-size: 21px; font-weight: 600; color: var(--ink); line-height: 1.4; }
.close { width: 34px; min-height: 34px; padding: 0; color: var(--ink-3); }
.dialog .dialog-hint { margin-top: 10px; color: var(--ink-3); font-size: 14px; line-height: 1.6; }
.dialog-body { display: grid; grid-template-columns: minmax(0, 1fr); gap: 16px; margin-top: 24px; }
.group { display: grid; grid-template-columns: minmax(0, 1fr); gap: 7px; }
.group > span, .group > label { font-size: 14px; font-weight: 500; color: var(--ink-2); }
.group small { margin-left: 7px; color: var(--ink-4); font-weight: 400; }
.group .field { width: 100%; min-width: 0; min-height: 44px; background: var(--bg); border-radius: 7px; }
.password-field { position: relative; display: block; }
.password-field .field { padding-right: 46px; }
.password-toggle {
  position: absolute;
  top: 50%;
  right: 3px;
  width: 38px;
  height: 38px;
  display: grid;
  place-items: center;
  border: 0;
  border-radius: 5px;
  background: transparent;
  color: var(--ink-3);
  transform: translateY(-50%);
}
.msg {
  padding: 10px 12px;
  border-radius: 6px;
  background: var(--brand-soft);
  color: var(--ok);
  font-size: 13px;
  line-height: 1.55;
  overflow-wrap: anywhere;
}
.msg.error { background: var(--surface-elevated); color: var(--danger); }
.submit { min-height: 44px; font-size: 15px; margin-top: 4px; }
.toggle { color: var(--ink-3); font-size: 14px; text-align: center; }
.toggle button { border: 0; background: none; color: var(--brand); font-weight: 500; padding: 4px 2px; }
@media (hover: hover) and (pointer: fine) {
  .password-toggle:hover { background: var(--surface-elevated); color: var(--ink); }
  .toggle button:hover { text-decoration: underline; text-underline-offset: 3px; }
}
@media (max-width: 480px) {
  .dialog { padding: 18px; }
  .dialog-head h2 { font-size: 19px; }
  .group .field { font-size: 16px; }
  .close { min-height: 40px; width: 40px; }
}
@media (prefers-reduced-motion: no-preference) {
  .dialog-enter-active, .dialog-leave-active { transition: opacity 150ms ease-out; }
  .dialog-enter-active .dialog, .dialog-leave-active .dialog { transition: transform 150ms ease-out; }
  .dialog-enter-from, .dialog-leave-to { opacity: 0; }
  .dialog-enter-from .dialog, .dialog-leave-to .dialog { transform: translateY(6px); }
}
</style>
