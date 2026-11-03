import { defineConfig, loadEnv } from 'vite'
import vue from '@vitejs/plugin-vue'
export default defineConfig(({ mode }) => {
  const environment = loadEnv(mode, '.', 'ONCALL_')
  const backend = environment.ONCALL_BACKEND_URL ?? 'http://127.0.0.1:8080'
  return {
    plugins: [vue()],
    server: { proxy: { '/api': backend, '/actuator': backend } },
  }
})
