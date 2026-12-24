import { createApp } from 'vue'
import { createPinia } from 'pinia'
import { provideGlobalConfig } from 'element-plus'
import zhCn from 'element-plus/es/locale/lang/zh-cn'
import 'element-plus/dist/index.css'
import 'element-plus/theme-chalk/dark/css-vars.css'
import App from '@/App.vue'
import { initTheme } from '@/composables/useTheme'
import { router } from '@/router'
import elementIcons from '@/plugins/elementIcons'
import { installPermission } from '@/plugins/permission'
import '@/assets/styles/index.css'

initTheme()
const app = createApp(App).use(createPinia()).use(elementIcons)
provideGlobalConfig({ locale: zhCn }, app, true)

// 在工作区首次渲染前注册其组件，登录页不下载工作区专用控件。
let workspaceUiReady = false
router.beforeResolve(async (to) => {
  if (to.meta.workspace && !workspaceUiReady) {
    const { default: element } = await import('@/plugins/element')
    app.use(element)
    workspaceUiReady = true
  }
})

installPermission(app)
app.use(router).mount('#app')
