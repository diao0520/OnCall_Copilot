import { defineConfig } from '@playwright/test'

// 本地 Windows 开发默认用系统 Edge；CI（Linux runner）没有 Edge，
// 通过 PLAYWRIGHT_CHANNEL 切到已安装的 Chromium。
const channel = process.env.PLAYWRIGHT_CHANNEL ?? 'msedge'

export default defineConfig({
  testDir: './e2e',
  fullyParallel: false,
  use: { baseURL: 'http://127.0.0.1:4173', headless: true, launchOptions: { channel } },
  webServer: {
    command: 'npm run dev -- --port 4173 --strictPort',
    url: 'http://127.0.0.1:4173',
    reuseExistingServer: !process.env.CI,
  },
  reporter: 'list',
})
