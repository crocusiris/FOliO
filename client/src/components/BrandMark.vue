<template>
  <svg class="brand-mark" :class="{ busy: spinning }" :width="size" :height="size" viewBox="0 0 64 64" aria-hidden="true">
    <path fill="currentColor" fill-rule="evenodd" d="M7 2h52L48 16H35v7h15v14H27v25h-4L7 46Z M18 17.6c0-.9 1-1.5 1.8-1l12 7.2c.8.5.8 1.5 0 2l-12 7.3c-.8.5-1.8-.1-1.8-1Z" />
    <path fill="#79b7be" d="M7 46h16v16Z" />
  </svg>
</template>

<script setup>
defineProps({
  size: { type: [Number, String], default: 22 },
  spinning: { type: Boolean, default: false }
})
</script>

<style scoped>
.brand-mark { color: var(--brand); display: block; flex: none; }
@media (prefers-reduced-motion: no-preference) {
  .busy { animation: breathe 1s ease-in-out infinite alternate; }
}
@keyframes breathe { to { opacity: .4; } }
</style>
