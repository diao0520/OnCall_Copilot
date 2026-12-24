import { fileURLToPath, URL } from 'node:url'
import { defineConfig, loadEnv } from 'vite'
import vue from '@vitejs/plugin-vue'

export default defineConfig(({ mode }) => {
  const environment = loadEnv(mode, '.', 'ONCALL_')
  const backend = environment.ONCALL_BACKEND_URL ?? 'http://127.0.0.1:8080'
  return {
    plugins: [vue()],
    resolve: { alias: { '@': fileURLToPath(new URL('./src', import.meta.url)) } },
    server: { proxy: { '/api': backend, '/actuator': backend } },
    preview: { host: '127.0.0.1', proxy: { '/api': backend, '/actuator': backend } },
    build: {
      rolldownOptions: {
        output: {
          codeSplitting: {
            groups: [
              // Element Plus 和图标依赖自动分包，避免登录控件带入整个工作区控件集。
              // 图表库按需引入后仍有数百 KB，只在运营页用到。
              // zrender 是 ECharts 的渲染引擎，单独成组避免单块超过 500 kB 告警阈值。
              { name: 'vendor-zrender', test: /node_modules[\\/]zrender/ },
              { name: 'vendor-echarts', test: /node_modules[\\/]echarts/ },
              // Vue 运行时、路由、状态管理与工具库。
              {
                name: 'vendor-vue',
                test: /node_modules[\\/](vue|@vue|vue-router|pinia|@vueuse)[\\/]/,
              },
            ],
          },
        },
      },
    },
  }
})
