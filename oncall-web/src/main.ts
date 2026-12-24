import { createApp } from 'vue'
import { createPinia } from 'pinia'
import ElementPlus from 'element-plus'
import zhCn from 'element-plus/es/locale/lang/zh-cn'
import 'element-plus/dist/index.css'
import App from '@/App.vue'
import { router } from '@/router'
import elementIcons from '@/plugins/elementIcons'
import { installPermission } from '@/plugins/permission'
import '@/assets/styles/index.css'

const app = createApp(App).use(createPinia())
installPermission(app)
app.use(router)
  .use(ElementPlus, { locale: zhCn })
  .use(elementIcons)
  .mount('#app')
