import type { App } from 'vue'
import { Lock, User } from '@element-plus/icons-vue'

/**
 * Element Plus 图标注册。
 *
 * 原先用 `import * as ElementPlusIcons from '@element-plus/icons-vue'` 把 293 个图标
 * 全部注册到全局，构建产物里图标包占 238 KB。模板里实际只用到 User / Lock 两个
 * （登录页账号、密码输入框前缀图标），这里改为显式列举。
 *
 * 新增图标时：在这里 import 并加进 `icons`，同时在 `src/types/icons.d.ts` 补一行
 * `ElIcon<Name>` 类型声明，否则模板里写 `<ElIconFoo />` 过不了 vue-tsc。
 *
 * 保留 `ElIcon` 前缀而不是裸注册，是为了避开图标名与业务组件撞车：图标里有一批
 * `Document`、`Filter`、`Setting`、`Search`、`User`、`Menu`、`Message`、`Ticket`
 * 这类通用名，裸注册后一旦业务侧出现同名组件，Vue 只会静默用错，不会报错。
 */
const prefix = 'ElIcon'

const icons = { Lock, User }

export default {
  install(app: App): void {
    for (const [name, component] of Object.entries(icons)) {
      app.component(prefix + name, component)
    }
  },
}

export { prefix as iconPrefix }
