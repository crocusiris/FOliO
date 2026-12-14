import { defineConfig, loadEnv } from 'vite'
import vue from '@vitejs/plugin-vue'

export default defineConfig(({ mode }) => {
  const env = loadEnv(mode, '..', '')
  const backend = env.VITE_DEV_PROXY_TARGET || 'http://localhost:9090'
  return {
    envDir: '..',
    plugins: [vue()],
    server: {
      // 后端 CORS 白名单只放行 5173；端口被占用时直接报错，避免悄悄换端口后出现 Invalid CORS request。
      port: 5173,
      strictPort: true,
      proxy: Object.fromEntries(
        ['/user', '/media', '/analysis', '/admin', '/health'].map(path => [
          path,
          { target: backend, changeOrigin: true }
        ])
      )
    }
  }
})
