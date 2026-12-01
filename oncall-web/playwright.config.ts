import { defineConfig } from '@playwright/test'

// 浏览器通道：
//   - 本地 Windows 默认用系统 Edge（channel: 'msedge'）
//   - 本机装了 Chrome 时可 PLAYWRIGHT_CHANNEL=chrome 复用系统 Chrome
//   - CI（Linux）没有 Edge/Chrome，设 PLAYWRIGHT_CHANNEL=default 使用 Playwright 自带的 Chromium
const channel = process.env.PLAYWRIGHT_CHANNEL ?? 'msedge'
const launchOptions = channel === 'default' ? {} : { channel }

export default defineConfig({
  testDir: './e2e',
  fullyParallel: false,
  use: { baseURL: 'http://127.0.0.1:4173', headless: true, launchOptions },
  webServer: {
    command: 'npm run dev -- --port 4173 --strictPort',
    url: 'http://127.0.0.1:4173',
    reuseExistingServer: !process.env.CI,
  },
  reporter: 'list',
})
