<template>
  <transition name="dialog">
    <div v-if="open" class="backdrop" @click.self="close">
      <div
        ref="panel"
        class="dialog"
        role="dialog"
        aria-modal="true"
        aria-labelledby="auth-title"
        @keydown="trapFocus"
      >
        <div class="dialog-head">
          <div class="dialog-brand">
            <BrandMark :size="22" />
            <h2 id="auth-title">{{ mode === 'login' ? '登录 FOliO' : '创建 FOliO 账号' }}</h2>
          </div>
          <button class="btn btn-quiet close" type="button" aria-label="关闭登录窗口" @click="close">
            <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round"><path d="M6 6l12 12M18 6L6 18"/></svg>
          </button>
        </div>
        <p v-if="hint" class="dialog-hint">{{ hint }}</p>

        <form class="dialog-body" @submit.prevent="submit">
          <label class="group">
            <span>用户名</span>
            <input
              ref="firstInput"
              v-model="form.username"
              class="field"
              type="text"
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
            <button type="button" :disabled="loading" @click="switchMode()">{{ mode === 'login' ? '注册一个' : '去登录' }}</button>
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
})

const close = () => emit('close')

const switchMode = ({ keepMessage = false } = {}) => {
  mode.value = mode.value === 'login' ? 'register' : 'login'
  passwordVisible.value = false
  if (!keepMessage) message.value = ''
}

const submit = async () => {
  if (loading.value) return
  if (!form.value.username || !form.value.password) {
    message.value = '请输入完整的账号和密码'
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
      message.value = '注册成功，账号密码已保留，直接点「登录」即可'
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
  z-index: 50;
  display: grid;
  place-items: center;
  padding: 16px;
  background: rgb(20 20 19 / 34%);
  backdrop-filter: blur(4px);
}
.dialog {
  width: min(410px, 100%);
  padding: 24px 26px 22px;
  border-radius: var(--radius-xl);
  background: var(--surface);
  box-shadow: var(--shadow-pop);
  overscroll-behavior: contain;
}
.dialog-head { display: flex; align-items: center; justify-content: space-between; gap: 10px; }
.dialog-brand { display: flex; align-items: center; gap: 10px; }
.dialog-head h2 {
  font-family: var(--font-serif);
  font-size: 21px;
  font-weight: 500;
  color: var(--ink);
}
.close { width: 32px; min-height: 32px; padding: 0; border-radius: 8px; }
.dialog-hint { margin-top: 8px; color: var(--ink-3); font-size: 13px; line-height: 1.6; }
.dialog-body { display: grid; gap: 14px; margin-top: 20px; }
.group { display: grid; gap: 6px; }
.group > span,
.group > label { font-size: 13px; font-weight: 500; color: var(--ink-2); }
.group small { margin-left: 6px; color: var(--ink-4); font-weight: 400; }
.group .field { min-height: 42px; }

.password-field { position: relative; display: block; }
.password-field .field { width: 100%; padding-right: 42px; }
.password-toggle {
  position: absolute;
  top: 50%;
  right: 6px;
  width: 32px;
  height: 32px;
  display: grid;
  place-items: center;
  border: 0;
  border-radius: 8px;
  background: transparent;
  color: var(--ink-3);
  transform: translateY(-50%);
}
@media (hover: hover) and (pointer: fine) {
  .password-toggle:hover { background: var(--sand); color: var(--ink); }
}

.msg {
  padding: 10px 12px;
  border-radius: 10px;
  background: var(--ok-soft);
  color: var(--ok);
  font-size: 13px;
  line-height: 1.55;
}
.msg.error { background: var(--danger-soft); color: var(--danger); }

.submit { min-height: 42px; font-size: 14px; margin-top: 2px; }
.toggle { color: var(--ink-3); font-size: 13px; text-align: center; }
.toggle button {
  border: 0;
  background: none;
  color: var(--brand);
  font-weight: 500;
  padding: 0 2px;
}
@media (hover: hover) and (pointer: fine) {
  .toggle button:hover { text-decoration: underline; text-underline-offset: 3px; }
}

.dialog-enter-active { transition: opacity 200ms var(--ease-out); }
.dialog-leave-active { transition: opacity 140ms var(--ease-out); }
.dialog-enter-active .dialog { transition: transform 200ms var(--ease-out), opacity 200ms var(--ease-out); }
.dialog-leave-active .dialog { transition: transform 140ms var(--ease-out), opacity 140ms var(--ease-out); }
.dialog-enter-from, .dialog-leave-to { opacity: 0; }
.dialog-enter-from .dialog, .dialog-leave-to .dialog { opacity: 0; transform: translateY(6px) scale(0.96); }
</style>
