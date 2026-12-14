<template>
  <svg
    class="brand-mark"
    :class="{ 'is-spinning': spinning }"
    :width="size"
    :height="size"
    viewBox="0 0 32 32"
    fill="none"
    aria-hidden="true"
  >
    <!-- FOliO 星芒印记：致敬 Claude 暖陶土星芒，中心融入回溯帧眼 -->
    <g stroke="currentColor" stroke-width="2.4" stroke-linecap="round">
      <line x1="16" y1="3.2" x2="16" y2="10.2" />
      <line x1="16" y1="21.8" x2="16" y2="28.8" />
      <line x1="3.2" y1="16" x2="10.2" y2="16" />
      <line x1="21.8" y1="16" x2="28.8" y2="16" />
      <line x1="6.9" y1="6.9" x2="11.8" y2="11.8" />
      <line x1="20.2" y1="20.2" x2="25.1" y2="25.1" />
      <line x1="25.1" y1="6.9" x2="20.2" y2="11.8" />
      <line x1="11.8" y1="20.2" x2="6.9" y2="25.1" />
    </g>
    <circle cx="16" cy="16" r="3.1" fill="currentColor" />
  </svg>
</template>

<script setup>
defineProps({
  size: { type: [Number, String], default: 22 },
  spinning: { type: Boolean, default: false }
})
</script>

<style scoped>
.brand-mark {
  display: block;
  flex: none;
  color: var(--brand);
}
.brand-mark.is-spinning {
  animation: mark-spin 6s linear infinite;
}
@keyframes mark-spin {
  to { transform: rotate(360deg); }
}
@media (prefers-reduced-motion: reduce) {
  .brand-mark.is-spinning { animation: none; }
}
</style>
